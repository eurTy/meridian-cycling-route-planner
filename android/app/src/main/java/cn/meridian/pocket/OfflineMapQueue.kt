package cn.meridian.pocket

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.coroutines.resume
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.maplibre.android.offline.OfflineGeometryRegionDefinition
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.offline.OfflineRegion
import org.maplibre.android.offline.OfflineRegionError
import org.maplibre.android.offline.OfflineRegionStatus
import org.maplibre.geojson.MultiPoint
import org.maplibre.geojson.Point

/** Owns exactly one native download. All access to SDK objects is on the main dispatcher. */
internal class OfflineMapQueue(context: Context, private val loadBaseStyleText: (String) -> String) {
    private val app = context.applicationContext
    private val manager by lazy { OfflineManager.getInstance(app) }
    private val budgets = app.getSharedPreferences("offline-map-batches", Context.MODE_PRIVATE)
    private var activeBatch: OfflineMapBudget.Batch? = null
    private var verifiedKey = ""
    private var verifiedMap = OfflinePart("底图")
    fun lastVerified(key: String) = verifiedMap.takeIf { verifiedKey == key } ?: OfflinePart("底图")

    fun newBatch(key: String) {
        budgets.edit().remove("$key.bytes").remove("$key.tiles").apply()
    }

    private fun openBatch(key: String): OfflineMapBudget.Batch {
        val batch = OfflineMapBudget.Batch(budgets.getLong("$key.bytes", 0L), budgets.getInt("$key.tiles", 0)) { bytes, tiles ->
            budgets.edit().putLong("$key.bytes", bytes).putInt("$key.tiles", tiles).apply()
        }
        activeBatch = batch
        OfflineMapBudget.current = batch
        return batch
    }

    private fun closeBatch() {
        val batch = activeBatch ?: return
        activeBatch = null
        if (OfflineMapBudget.current === batch) OfflineMapBudget.current = null
        batch.finish()
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val serial = Mutex()
    private val styleFile = File(app.filesDir, "offline-osm-v2.json")
    private val tileStyleFile = File(app.filesDir, "offline-osm-v2-tiles.json")
    private val legacyStyleFile = File(app.filesDir, "offline-osm-style.json")
    @Volatile private var legacyView = false
    private var task: Job? = null
    @Volatile private var ready = emptySet<String>()
    @Volatile var cachedMapBytes = 0L
        private set

    val localOfflineStyleUri: String? get() = when {
        legacyView && legacyStyleFile.isFile -> Uri.fromFile(legacyStyleFile).toString()
        hasCachedOfflineStyle() -> Uri.fromFile(styleFile).toString()
        legacyStyleFile.isFile -> Uri.fromFile(legacyStyleFile).toString()
        else -> null
    }
    fun hasCachedOfflineStyle() = styleFile.isFile && styleFile.length() > 0
    fun hasMap(key: String) = key in ready && hasCachedOfflineStyle()

    init {
        // A cold launch can restore the status of saved routes without starting a download.
        maintenance {
            val entries = scan()
            legacyView = entries.any { it.plan.isEmpty() && it.complete } && entries.none { it.plan.isNotEmpty() && it.bytes > 0 }
        }
    }

    @Synchronized fun writeCanonicalOsmStyleFile(): String? = runCatching {
        val source = loadBaseStyleText("liberty")
        for (file in listOf(styleFile, tileStyleFile, legacyStyleFile)) {
            if (file == legacyStyleFile && !legacyView) continue
            val text = offlineMapStyle(source, file != tileStyleFile, legacy = file == legacyStyleFile)
            if (file.isFile && file.readText() == text) continue
            val temp = File.createTempFile("osm", ".json", app.filesDir)
            try {
                temp.writeText(text)
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally {
                temp.delete()
            }
        }
        localOfflineStyleUri
    }.onFailure { Log.w(TAG, "offline style: ${it.javaClass.simpleName}") }.getOrNull()

    fun cancel() {
        task?.cancel()
        task = null
        closeBatch()
    }

    fun start(
        key: String, nodes: List<Place>, protectedKeys: Set<String>, allowNetwork: Boolean,
        progress: (Long, Long, Long, String) -> Unit, done: (Boolean, String) -> Unit
    ) {
        cancel()
        val next = scope.launch(start = CoroutineStart.LAZY) {
            val error = try {
                serial.withLock {
                    try {
                        prepare(key, nodes, protectedKeys + key, allowNetwork, progress)
                    } finally {
                        closeBatch()
                    }
                }
                ""
            } catch (e: MapFailure) {
                e.message.orEmpty()
            } catch (e: Exception) {
                ensureActive()
                Log.w(TAG, "map preparation: ${e.javaClass.simpleName}")
                "地图准备中断，请稍后重试"
            }
            ensureActive()
            task = null
            if (error.isEmpty()) newBatch(key)
            done(error.isEmpty(), error)
        }
        task = next
        next.start()
    }

    private class MapFailure(reason: String) : Exception(reason)

    private data class Entry(
        val region: OfflineRegion, val key: String, val plan: String, val part: Int, val count: Int,
        val used: Long, var status: OfflineRegionStatus? = null
    ) {
        val bytes: Long get() = status?.completedResourceSize ?: 0L
        val resources: Long get() = status?.completedResourceCount ?: 0L
        val complete: Boolean get() = status?.let {
            hasCompleteMapResources(it.isRequiredResourceCountPrecise, it.completedResourceCount,
                it.requiredResourceCount, it.completedTileCount, it.completedTileSize)
        } == true
    }

    private fun readEntry(region: OfflineRegion): Entry? = runCatching {
        val meta = JsonParser.parseString(region.metadata.decodeToString()).asJsonObject
        val key = meta["routeKey"].asString.takeIf { it.isNotBlank() } ?: return null
        val count = meta["partCount"]?.asInt ?: 1
        val part = meta["part"]?.asInt ?: 0
        if (part !in 0 until count) return null
        Entry(region, key, meta["plan"]?.asString.orEmpty(), part, count, meta["lastUsedMs"]?.asLong ?: 0L)
    }.getOrNull()

    private fun metadata(key: String, plan: String, part: Int, count: Int) = JsonObject().apply {
        addProperty("routeKey", key)
        addProperty("lastUsedMs", System.currentTimeMillis())
        addProperty("plan", plan)
        addProperty("part", part)
        addProperty("partCount", count)
    }.toString().encodeToByteArray()

    private fun publish(entries: List<Entry>) {
        cachedMapBytes = entries.sumOf { it.bytes }
        ready = entries.filter { it.complete }.groupBy { Triple(it.key, it.plan, it.count) }
            .filter { (id, group) -> group.distinctBy { it.part }.size == id.third }
            .keys.mapTo(mutableSetOf()) { it.first }
    }

    // Administrative callbacks must not pin the queue indefinitely. Late callbacks
    // only own their own continuation and cannot activate a region or update UI.
    private suspend fun <T> await(register: ((T) -> Unit) -> Unit): T = withTimeout(20_000L) {
        suspendCancellableCoroutine { waiter ->
            register { value -> if (waiter.isActive) waiter.resume(value) }
        }
    }

    private suspend fun status(region: OfflineRegion): OfflineRegionStatus? = await { reply ->
        region.getStatus(object : OfflineRegion.OfflineRegionStatusCallback {
            override fun onStatus(status: OfflineRegionStatus?) = reply(status)
            override fun onError(error: String?) = reply(null)
        })
    }

    private suspend fun scan(): MutableList<Entry> {
        val regions = await<Array<OfflineRegion>?> { reply ->
            manager.listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
                override fun onList(offlineRegions: Array<OfflineRegion>?) = reply(offlineRegions ?: emptyArray())
                override fun onError(error: String) = reply(null)
            })
        } ?: throw MapFailure("无法读取地图缓存")
        val entries = regions.mapNotNullTo(mutableListOf(), ::readEntry)
        // SDK callbacks stay on Main. Bound outstanding database lookups for older fragmented routes.
        for (group in entries.chunked(4)) coroutineScope {
            group.map { entry -> async { entry.status = status(entry.region) } }.awaitAll()
        }
        publish(entries)
        return entries
    }

    private suspend fun prepare(
        key: String, nodes: List<Place>, protected: Set<String>, allowNetwork: Boolean,
        progress: (Long, Long, Long, String) -> Unit
    ) {
        val entries = scan()
        val route = entries.filter { it.key == key }
        val legacy = route.firstOrNull { it.plan.isEmpty() && it.count == 1 && it.complete }
        legacyView = legacy != null
        if(!hasCachedOfflineStyle() || !tileStyleFile.isFile || legacy!=null && !legacyStyleFile.isFile){
            if(withContext(Dispatchers.IO){writeCanonicalOsmStyleFile()}==null)throw MapFailure("无法保存离线地图样式")
        }
        if (legacy != null) {
            touch(legacy)
            verifiedKey = key
            verifiedMap = OfflinePart("底图", legacy.bytes, count = legacy.resources, expected = legacy.resources, complete = true)
            progress(legacy.bytes, legacy.resources, legacy.resources, "地图已缓存")
            return
        }
        // A complete v2 corridor already covers the same cells. Do not redownload after upgrade.
        val cached=route.filter { it.complete }.groupBy { it.plan to it.count }.values.firstOrNull {
            it.distinctBy { entry -> entry.part }.size==it.first().count
        }?.distinctBy { it.part }
        if(cached!=null){
            touch(cached.first())
            val bytes=cached.sumOf { it.bytes }
            val resources=cached.sumOf { it.resources }
            verifiedKey=key
            verifiedMap=OfflinePart("底图",bytes,count=resources,expected=resources,complete=true)
            progress(bytes,resources,resources,"地图已缓存")
            return
        }
        val (parts, plan) = withContext(Dispatchers.Default) {
            val all = offlineMapPlan(nodes) { ensureActive() }
            all to "v3-${all.hashCode()}"
        }
        val selected = route.filter { it.plan == plan && it.count == parts.size }
            .sortedWith(compareBy<Entry> { it.complete }.thenBy { it.bytes }).associateBy { it.part }.toMutableMap()
        if (selected.values.any { it.status == null }) throw MapFailure("无法核对本机地图，请稍后重试")
        selected.values.firstOrNull()?.let(::touch)
        fun report(title: String, persisted: Boolean = false) {
            val values = selected.values
            val precise = values.size == parts.size && values.all { it.status?.isRequiredResourceCountPrecise == true }
            val bytes = values.sumOf { it.bytes }
            val count = values.sumOf { it.resources }
            val total = if (precise) values.sumOf { it.status!!.requiredResourceCount } else -1L
            if (persisted) {
                verifiedKey = key
                verifiedMap = OfflinePart("底图", bytes, count = count, expected = total,
                    complete = precise && values.all { it.complete })
            }
            progress(bytes, count, total, title)
        }
        if (selected.size == parts.size && selected.values.all { it.complete }) {
            report("地图已缓存", persisted = true)
            return
        }
        ready = ready - key
        report("检查地图缓存", persisted = true)
        if (!allowNetwork) throw MapFailure("地图尚未下载完成")
        currentCoroutineContext().ensureActive()
        // OfflineDownload looks in the resource DB, then goes directly to its
        // HTTP source. A file:/// URI alone does not seed the offline database.
        val styles=withContext(Dispatchers.IO) {
            parts.map { if(it.labels)styleFile else tileStyleFile }.distinct().associateWith { it.readBytes() }
        }
        for ((file, data) in styles) {
            manager.putResourceWithUrl(Uri.fromFile(file).toString(), data, 0L, 0L, null, false)
        }
        trim(entries, protected)
        val batch = openBatch(key)
        for ((index, part) in parts.withIndex()) {
            currentCoroutineContext().ensureActive()
            if (selected[index]?.complete == true) continue
            if (!batch.canStart(part)) throw MapFailure(OFFLINE_MORE)
            if (withContext(Dispatchers.IO) { app.filesDir.usableSpace < 16L * 1024 * 1024 }) {
                throw MapFailure("设备空间不足，地图下载已暂停")
            }
            val entry = selected[index] ?: run {
                val uri = Uri.fromFile(if (part.labels) styleFile else tileStyleFile).toString()
                val geometry = MultiPoint.fromLngLats(part.centres.map { Point.fromLngLat(it.lon, it.lat) })
                val definition = OfflineGeometryRegionDefinition(uri, geometry, part.minZoom, part.maxZoom,
                    app.resources.displayMetrics.density.coerceAtLeast(1f), false)
                val meta = metadata(key, plan, index, parts.size)
                val region = await<OfflineRegion?> { reply ->
                    manager.createOfflineRegion(definition, meta, object : OfflineManager.CreateOfflineRegionCallback {
                        override fun onCreate(offlineRegion: OfflineRegion) = reply(offlineRegion)
                        override fun onError(error: String) = reply(null)
                    })
                } ?: throw MapFailure("无法创建离线地图")
                Entry(region, key, plan, index, parts.size, System.currentTimeMillis()).also {
                    selected[index] = it
                    entries.add(it)
                }
            }
            report(part.title)
            download(entry, batch) { report(part.title) }
            // Read the inactive status to verify the persisted count. MapLibre
            // can transiently lower its live target after a missing resource.
            entry.status = status(entry.region) ?: throw MapFailure("无法核对本机地图，请稍后重试")
            report(part.title, persisted = true)
            if (!entry.complete) throw MapFailure("地图资源不完整，请稍后重试")
            cachedMapBytes = entries.sumOf { it.bytes }
            trim(entries, protected)
        }
        publish(entries)
    }

    private suspend fun download(entry: Entry, batch: OfflineMapBudget.Batch, report: () -> Unit) {
        currentCoroutineContext().ensureActive()
        val region = entry.region
        val events = Channel<OfflineRegionStatus>(Channel.CONFLATED)
        val started = SystemClock.elapsedRealtime()
        val watch = MapDownloadWatchdog(started)
        watch.observe(started, entry.bytes, entry.resources)
        watch.observeTransfer(started, batch.received)
        val baseline = cachedMapBytes - entry.bytes
        var lastReport = 0L
        val observer = object : OfflineRegion.OfflineRegionObserver {
            override fun onStatusChanged(status: OfflineRegionStatus) {
                events.trySend(status)
            }
            override fun onError(error: OfflineRegionError) {
                // Transient connection and server errors are retried by MapLibre.
                if (batch.exhausted) events.close(MapFailure(OFFLINE_MORE))
                else if (error.reason == OfflineRegionError.REASON_OTHER) events.close(MapFailure("地图下载失败，请稍后重试"))
            }
            override fun mapboxTileCountLimitExceeded(limit: Long) {
                events.close(MapFailure("地图缓存已达上限"))
            }
        }
        try {
            region.setObserver(observer)
            region.setDownloadState(OfflineRegion.STATE_ACTIVE)
            while (true) {
                val state = withTimeoutOrNull(5_000L) { events.receive() }
                if (batch.exhausted) throw MapFailure(OFFLINE_MORE)
                val now = SystemClock.elapsedRealtime()
                // Native writes in batches of 64. A slow successful transfer is
                // progress even before the next committed database count arrives.
                watch.observeTransfer(now, batch.received)
                if (state != null) {
                    watch.observe(now, state.completedResourceSize, state.completedResourceCount)
                    // A resumed native region enumerates its cache again from zero.
                    if (state.completedResourceCount >= entry.resources) {
                        entry.status = state
                        cachedMapBytes = baseline + entry.bytes
                        if (entry.complete || now - lastReport >= 200L) {
                            lastReport = now
                            report()
                        }
                        if (entry.complete) return
                    }
                }
                if (watch.stalled(now)) throw MapFailure("地图下载长时间没有进展，请检查网络")
            }
        } finally {
            events.cancel()
            runCatching { region.setObserver(null) }
            runCatching { region.setDownloadState(OfflineRegion.STATE_INACTIVE) }
        }
    }

    private fun touch(entry: Entry) {
        // The LRU age is the newest use of any part of a route.
        entry.region.updateMetadata(metadata(entry.key, entry.plan, entry.part, entry.count),
            object : OfflineRegion.OfflineRegionUpdateMetadataCallback {
                override fun onUpdate(metadata: ByteArray) {}
                override fun onError(error: String) { Log.w(TAG, "map usage update failed") }
            })
    }

    private fun maintenance(block: suspend () -> Unit) {
        scope.launch {
            try {
                serial.withLock { block() }
            } catch (e: Exception) {
                Log.w(TAG, "map cache: ${e.javaClass.simpleName}")
            }
        }
    }

    fun clearAllRegions(protectedKeys: Set<String>) {
        cancel()
        maintenance { trim(scan(), protectedKeys, clear = true) }
    }

    fun trimRegionsIfNeeded(protectedKeys: Set<String>) {
        maintenance { trim(scan(), protectedKeys) }
    }

    private suspend fun trim(entries: MutableList<Entry>, protected: Set<String>, clear: Boolean = false) {
        if (!clear && cachedMapBytes <= OFFLINE_MAP_LIMIT_BYTES) return
        val groups = entries.groupBy { it.key }
        val evict = if (clear) groups.keys - protected else selectOfflineRegionsToEvict(
            groups.map { (key, parts) -> OfflineRegionMeta(key, parts.sumOf { it.bytes }, parts.maxOf { it.used }) },
            OFFLINE_MAP_LIMIT_BYTES, protected
        ).toSet()
        for (entry in entries.filter { it.key in evict }) {
            val deleted = await<Boolean> { reply ->
                entry.region.delete(object : OfflineRegion.OfflineRegionDeleteCallback {
                    override fun onDelete() = reply(true)
                    override fun onError(error: String) = reply(false)
                })
            }
            if (deleted) {
                entries.remove(entry)
                ready = ready - entry.key
                cachedMapBytes -= entry.bytes
            }
        }
    }
}
