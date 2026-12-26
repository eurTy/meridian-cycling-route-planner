package cn.meridian.pocket

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import org.maplibre.android.offline.OfflineGeometryRegionDefinition
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.offline.OfflineRegion
import org.maplibre.android.offline.OfflineRegionStatus
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import kotlin.math.cos

// ── Pure Kotlin Offline State, Copy & Geometry Helpers (zero android.*) ────

enum class OfflineStateKind {
    IDLE,
    PREPARING,
    READY,
    NEEDS_WIFI,
    DEGRADED,
    LOW_SPACE
}

data class OfflineRouteState(
    val kind: OfflineStateKind = OfflineStateKind.IDLE,
    val progressPct: Int = 0,
    val routeKey: String = ""
)

data class OfflineRegionMeta(
    val routeKey: String,
    val sizeBytes: Long,
    val lastUsedMs: Long
)

object OfflineCopy {
    const val READY = "✓ 离线可用"
    const val NEEDS_WIFI = "连上 Wi-Fi 后自动准备离线"
    const val DEGRADED = "离线准备未完成，在线时仍可正常使用"
    const val LOW_SPACE = "离线空间已满，已清理最久未用的路线"
    const val SWITCHED_OFFLINE_MAP = "已切换至离线地图"

    fun label(state: OfflineRouteState): String = when (state.kind) {
        OfflineStateKind.IDLE -> ""
        OfflineStateKind.PREPARING -> {
            val pct = state.progressPct.coerceIn(0, 99)
            if (pct > 0) "正在准备离线… $pct%" else "正在准备离线…"
        }
        OfflineStateKind.READY -> READY
        OfflineStateKind.NEEDS_WIFI -> NEEDS_WIFI
        OfflineStateKind.DEGRADED -> DEGRADED
        OfflineStateKind.LOW_SPACE -> LOW_SPACE
    }
}

const val OFFLINE_MAP_LIMIT_BYTES: Long = 300L * 1024L * 1024L
const val OFFLINE_MAP_MIN_ZOOM: Double = 10.0
const val OFFLINE_MAP_MAX_ZOOM: Double = 15.0
const val OFFLINE_MAP_BUFFER_KM: Double = 1.5

/** Pure helper computing a closed WGS-84 buffered polygon ring around a route for offline map caching. */
fun buildOfflinePolygonCoords(
    nodes: List<Place>,
    bufferKm: Double = OFFLINE_MAP_BUFFER_KM,
    maxSamples: Int = 24
): List<Pair<Double, Double>> {
    if (nodes.isEmpty()) return emptyList()
    val safeBuf = bufferKm.coerceIn(0.3, 5.0)
    val sampled = if (nodes.size <= maxSamples) {
        nodes
    } else {
        (0 until maxSamples).map { i ->
            val idx = ((i.toLong() * (nodes.lastIndex)) / (maxSamples - 1)).toInt()
            nodes[idx]
        }
    }
    var minLon = Double.POSITIVE_INFINITY
    var maxLon = Double.NEGATIVE_INFINITY
    var minLat = Double.POSITIVE_INFINITY
    var maxLat = Double.NEGATIVE_INFINITY
    for (p in sampled) {
        if (p.lon < minLon) minLon = p.lon
        if (p.lon > maxLon) maxLon = p.lon
        if (p.lat < minLat) minLat = p.lat
        if (p.lat > maxLat) maxLat = p.lat
    }
    val midLat = ((minLat + maxLat) / 2.0).coerceIn(-85.0, 85.0)
    val dLat = safeBuf / 111.0
    val dLon = safeBuf / (111.0 * cos(Math.toRadians(midLat)).coerceAtLeast(0.1))

    val south = (minLat - dLat).coerceIn(-85.0, 85.0)
    val north = (maxLat + dLat).coerceIn(-85.0, 85.0)
    val west = (minLon - dLon).coerceIn(-180.0, 180.0)
    val east = (maxLon + dLon).coerceIn(-180.0, 180.0)

    // For compact routes use a clean buffered envelope; for longer routes build a tighter directional strip.
    if (sampled.size < 3) {
        return listOf(
            west to south,
            east to south,
            east to north,
            west to north,
            west to south
        )
    }

    val left = ArrayList<Pair<Double, Double>>(sampled.size)
    val right = ArrayList<Pair<Double, Double>>(sampled.size)
    for (i in sampled.indices) {
        val prev = sampled[(i - 1).coerceAtLeast(0)]
        val next = sampled[(i + 1).coerceAtMost(sampled.lastIndex)]
        val cur = sampled[i]
        val dx = (next.lon - prev.lon) * cos(Math.toRadians(cur.lat.coerceIn(-85.0, 85.0))).coerceAtLeast(0.1)
        val dy = next.lat - prev.lat
        val len = kotlin.math.hypot(dx, dy)
        val (nx, ny) = if (len > 1e-9) (-dy / len) to (dx / len) else 0.0 to 1.0
        val latOff = ny * dLat
        val lonOff = nx * dLon
        left.add((cur.lon + lonOff).coerceIn(-180.0, 180.0) to (cur.lat + latOff).coerceIn(-85.0, 85.0))
        right.add((cur.lon - lonOff).coerceIn(-180.0, 180.0) to (cur.lat - latOff).coerceIn(-85.0, 85.0))
    }
    return buildList(left.size + right.size + 1) {
        addAll(left)
        addAll(right.asReversed())
        add(left.first())
    }
}

/** Pure LRU eviction selector honoring a 300 MB budget and protected route keys. */
fun selectOfflineRegionsToEvict(
    regions: List<OfflineRegionMeta>,
    limitBytes: Long = OFFLINE_MAP_LIMIT_BYTES,
    protectedKeys: Set<String> = emptySet()
): List<String> {
    var total = regions.sumOf { it.sizeBytes.coerceAtLeast(0L) }
    if (total <= limitBytes) return emptyList()
    val candidates = regions
        .filter { it.routeKey !in protectedKeys }
        .sortedBy { it.lastUsedMs }
    val evicted = mutableListOf<String>()
    for (r in candidates) {
        if (total <= limitBytes) break
        evicted.add(r.routeKey)
        total -= r.sizeBytes.coerceAtLeast(0L)
    }
    return evicted
}

/** Resolves the single user-facing offline state from both routing data and map region states. */
fun resolveUnifiedOfflineState(
    routeKey: String,
    hasRoute: Boolean,
    tilesReady: Boolean,
    mapComplete: Boolean,
    preparing: Boolean,
    tilePct: Int,
    mapPct: Int,
    unmeteredWifi: Boolean,
    lowSpace: Boolean = false
): OfflineRouteState {
    if (!hasRoute) return OfflineRouteState(OfflineStateKind.IDLE, 0, "")
    if (lowSpace) return OfflineRouteState(OfflineStateKind.LOW_SPACE, 0, routeKey)
    if (tilesReady && mapComplete) return OfflineRouteState(OfflineStateKind.READY, 100, routeKey)
    if (preparing) {
        val merged = when {
            tilesReady -> (55 + (mapPct * 0.45f).toInt()).coerceIn(55, 99)
            else -> ((tilePct * 0.55f) + (mapPct * 0.45f)).toInt().coerceIn(0, 99)
        }
        return OfflineRouteState(OfflineStateKind.PREPARING, merged, routeKey)
    }
    if (!tilesReady && !unmeteredWifi) return OfflineRouteState(OfflineStateKind.NEEDS_WIFI, 0, routeKey)
    if (tilesReady && !mapComplete) return OfflineRouteState(OfflineStateKind.DEGRADED, 0, routeKey)
    return OfflineRouteState(OfflineStateKind.NEEDS_WIFI, 0, routeKey)
}

/** Computes a deterministic key for a route so repeated downloads reuse the cached offline region. */
fun computeOfflineRouteKey(nodes: List<Place>): String {
    if (nodes.isEmpty()) return ""
    val digest = MessageDigest.getInstance("SHA-256")
    val step = (nodes.size / 16).coerceAtLeast(1)
    for (i in nodes.indices step step) {
        val p = nodes[i]
        val s = "%.3f,%.3f;".format(java.util.Locale.US, p.lon, p.lat)
        digest.update(s.toByteArray(StandardCharsets.UTF_8))
    }
    val last = nodes.last()
    digest.update("%.3f,%.3f".format(java.util.Locale.US, last.lon, last.lat).toByteArray(StandardCharsets.UTF_8))
    return "rt_" + digest.digest().joinToString("") { "%02x".format(it) }.take(16)
}

// ── Android Orchestrator (MapLibre OfflineManager + RoadLibrary) ───────────

class OfflinePreparer(
    private val context: Context,
    private val library: RoadLibrary,
    private val loadBaseStyleText: (String) -> String,
    private val onStateChanged: (OfflineRouteState) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val gson = Gson()
    private val offlineStyleFile = File(context.filesDir, "offline-osm-style.json")
    private val offlineManager by lazy { OfflineManager.getInstance(context) }

    @Volatile private var currentKey = ""
    @Volatile private var activeRegion: OfflineRegion? = null
    @Volatile private var preparing = false
    @Volatile private var mapCompleteKeys = mutableSetOf<String>()
    @Volatile private var regionUsageBytes = 0L
    @Volatile private var lastProgressEmitMs = 0L
    @Volatile private var lastMapProgressAtMs = 0L
    @Volatile private var lastMapPctSeen = -1
    @Volatile private var mapStartedAtMs = 0L
    @Volatile private var tilePct = 0
    @Volatile private var mapPct = 0
    @Volatile private var mapWatchdogRunnable: Runnable? = null

    private fun clearMapWatchdog() {
        mapWatchdogRunnable?.let(mainHandler::removeCallbacks)
        mapWatchdogRunnable = null
    }

    private fun armMapWatchdog(routeKey: String) {
        clearMapWatchdog()
        val r = object : Runnable {
            override fun run() {
                if (!preparing || currentKey != routeKey) return
                val now = SystemClock.elapsedRealtime()
                val stalledMs = now - lastMapProgressAtMs
                val totalMs = now - mapStartedAtMs
                if (stalledMs >= 25_000L || totalMs >= 90_000L) {
                    Log.w(TAG, "offline map watchdog timeout stalledMs=$stalledMs totalMs=$totalMs")
                    runCatching { activeRegion?.setDownloadState(OfflineRegion.STATE_INACTIVE) }
                    activeRegion = null
                    preparing = false
                    clearMapWatchdog()
                    onStateChanged(
                        resolveUnifiedOfflineState(
                            routeKey = routeKey,
                            hasRoute = true,
                            tilesReady = tilePct >= 100,
                            mapComplete = false,
                            preparing = false,
                            tilePct = tilePct,
                            mapPct = mapPct,
                            unmeteredWifi = true
                        )
                    )
                    return
                }
                mainHandler.postDelayed(this, 5_000L)
            }
        }
        mapWatchdogRunnable = r
        mainHandler.postDelayed(r, 5_000L)
    }

    private fun isOversizedForOfflineMap(nodes: List<Place>): Boolean {
        if (nodes.size < 2) return false
        var minLon = Double.POSITIVE_INFINITY; var maxLon = Double.NEGATIVE_INFINITY
        var minLat = Double.POSITIVE_INFINITY; var maxLat = Double.NEGATIVE_INFINITY
        for (p in nodes) {
            if (p.lon < minLon) minLon = p.lon
            if (p.lon > maxLon) maxLon = p.lon
            if (p.lat < minLat) minLat = p.lat
            if (p.lat > maxLat) maxLat = p.lat
        }
        return (maxLon - minLon) > 2.0 || (maxLat - minLat) > 2.0
    }

    val cachedMapBytes: Long get() = regionUsageBytes
    val localOfflineStyleUri: String? get() = if (offlineStyleFile.isFile) offlineStyleFile.toURI().toString() else null

    fun hasCachedOfflineStyle(): Boolean = offlineStyleFile.isFile

    fun hasOfflineMapFor(nodes: List<Place>): Boolean {
        val key = computeOfflineRouteKey(nodes)
        return key.isNotEmpty() && key in mapCompleteKeys && offlineStyleFile.isFile
    }

    fun writeCanonicalOsmStyleFile(): String? = runCatching {
        val json = MapStyles.buildStyleJson(
            MapStyleOptions(
                basemap = BasemapId.OSM,
                dark = false,
                useWithinExpression = false,
                inChinaRegion = true
            ),
            loadBaseStyleText
        )
        offlineStyleFile.writeText(json, StandardCharsets.UTF_8)
        offlineStyleFile.toURI().toString()
    }.onFailure {
        Log.w(TAG, "offline osm style write failed: ${it.javaClass.simpleName}")
    }.getOrNull()

    fun refreshSnapshot(
        nodes: List<Place>,
        unmeteredWifi: Boolean
    ): OfflineRouteState {
        if (nodes.isEmpty()) return OfflineRouteState(OfflineStateKind.IDLE)
        val key = computeOfflineRouteKey(nodes)
        val tilesReady = runCatching { library.store.covers(nodes) }.getOrDefault(false)
        val mapReady = key in mapCompleteKeys
        val state = resolveUnifiedOfflineState(
            routeKey = key,
            hasRoute = true,
            tilesReady = tilesReady,
            mapComplete = mapReady,
            preparing = preparing && currentKey == key,
            tilePct = tilePct,
            mapPct = mapPct,
            unmeteredWifi = unmeteredWifi
        )
        mainHandler.post { onStateChanged(state) }
        return state
    }

    fun prepareRoute(
        nodes: List<Place>,
        protectedTiles: Set<String>,
        protectedRouteKeys: Set<String>,
        unmeteredWifi: Boolean,
        allowDownload: Boolean
    ) {
        if (nodes.size < 2) {
            onStateChanged(OfflineRouteState(OfflineStateKind.IDLE))
            return
        }
        val key = computeOfflineRouteKey(nodes)
        val tilesNeeded = runCatching { requiredTiles(nodes) }.getOrDefault(emptyList())
        val tilesReady = tilesNeeded.all { library.store.has(it) }
        val mapReady = key in mapCompleteKeys

        if (tilesReady && mapReady) {
            preparing = false
            onStateChanged(OfflineRouteState(OfflineStateKind.READY, 100, key))
            return
        }
        if (!unmeteredWifi || !allowDownload) {
            preparing = false
            onStateChanged(
                resolveUnifiedOfflineState(
                    routeKey = key,
                    hasRoute = true,
                    tilesReady = tilesReady,
                    mapComplete = mapReady,
                    preparing = false,
                    tilePct = if (tilesReady) 100 else 0,
                    mapPct = if (mapReady) 100 else 0,
                    unmeteredWifi = unmeteredWifi
                )
            )
            return
        }

        if (preparing && currentKey == key) return
        if (currentKey.isNotEmpty() && currentKey != key) {
            pause()
        }
        currentKey = key
        preparing = true
        tilePct = if (tilesReady) 100 else 0
        mapPct = if (mapReady) 100 else 0
        emitThrottled(key, tilesReady = tilesReady, mapComplete = false, unmetered = true, force = true)

        // Skip bulky vector tile region downloads for huge cross-province spans to avoid long stalls.
        val skipMapRegion = mapReady || isOversizedForOfflineMap(nodes)
        if (!skipMapRegion) {
            startMapRegion(key, nodes, protectedRouteKeys + key)
        } else if (!mapReady) {
            Log.i(TAG, "skip oversized offline map region for key=$key")
        }

        if (tilesReady) {
            tilePct = 100
            if (skipMapRegion) preparing = false
            emitThrottled(key, tilesReady = true, mapComplete = mapReady, unmetered = true, force = true)
            return
        }

        library.ensureMissing(
            tiles = tilesNeeded,
            protectedTiles = protectedTiles,
            silent = true,
            onProgressPct = { pct ->
                if (currentKey == key) {
                    tilePct = pct
                    emitThrottled(key, tilesReady = false, mapComplete = key in mapCompleteKeys, unmetered = true)
                }
            },
            onAllReady = {
                if (currentKey == key) {
                    tilePct = 100
                    val doneMap = key in mapCompleteKeys
                    if (doneMap) preparing = false
                    emitThrottled(key, tilesReady = true, mapComplete = doneMap, unmetered = true, force = true)
                }
            },
            onFailed = { err ->
                if (currentKey == key) {
                    clearMapWatchdog()
                    preparing = false
                    runCatching { activeRegion?.setDownloadState(OfflineRegion.STATE_INACTIVE) }
                    activeRegion = null
                    val lowSpace = err.contains("空间不足")
                    onStateChanged(
                        resolveUnifiedOfflineState(
                            routeKey = key,
                            hasRoute = true,
                            tilesReady = false,
                            mapComplete = key in mapCompleteKeys,
                            preparing = false,
                            tilePct = tilePct,
                            mapPct = mapPct,
                            unmeteredWifi = unmeteredWifi,
                            lowSpace = lowSpace
                        )
                    )
                }
            }
        )
    }

    private fun startMapRegion(routeKey: String, nodes: List<Place>, protectedKeys: Set<String>) {
        val nowStart = SystemClock.elapsedRealtime()
        mapStartedAtMs = nowStart
        lastMapProgressAtMs = nowStart
        lastMapPctSeen = -1
        armMapWatchdog(routeKey)
        val styleUri = writeCanonicalOsmStyleFile() ?: run {
            finishMapRegion(routeKey, success = false)
            return
        }
        val ring = buildOfflinePolygonCoords(nodes, OFFLINE_MAP_BUFFER_KM)
        if (ring.size < 4) {
            finishMapRegion(routeKey, success = false)
            return
        }
        val polygon = Polygon.fromLngLats(listOf(ring.map { (lon, lat) -> Point.fromLngLat(lon, lat) }))
        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val definition = OfflineGeometryRegionDefinition(
            styleUri,
            polygon,
            OFFLINE_MAP_MIN_ZOOM,
            OFFLINE_MAP_MAX_ZOOM,
            density
        )
        val metaObj = JsonObject().apply {
            addProperty("routeKey", routeKey)
            addProperty("lastUsedMs", System.currentTimeMillis())
        }
        val metadata = gson.toJson(metaObj).toByteArray(StandardCharsets.UTF_8)

        runCatching {
            offlineManager.listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
                override fun onList(offlineRegions: Array<OfflineRegion>?) {
                    val existing = offlineRegions?.firstOrNull { readRegionKey(it) == routeKey }
                    if (existing != null) {
                        existing.getStatus(object : OfflineRegion.OfflineRegionStatusCallback {
                            override fun onStatus(status: OfflineRegionStatus?) {
                                if (status?.isComplete == true) {
                                    mapCompleteKeys.add(routeKey)
                                    finishMapRegion(routeKey, success = true)
                                } else {
                                    observeAndActivate(existing, routeKey, protectedKeys)
                                }
                            }
                            override fun onError(error: String?) {
                                observeAndActivate(existing, routeKey, protectedKeys)
                            }
                        })
                    } else {
                        offlineManager.createOfflineRegion(definition, metadata, object : OfflineManager.CreateOfflineRegionCallback {
                            override fun onCreate(offlineRegion: OfflineRegion) {
                                observeAndActivate(offlineRegion, routeKey, protectedKeys)
                            }
                            override fun onError(error: String) {
                                Log.w(TAG, "offline map create failed")
                                finishMapRegion(routeKey, success = false)
                            }
                        })
                    }
                }

                override fun onError(error: String) {
                    Log.w(TAG, "offline map list failed")
                    finishMapRegion(routeKey, success = false)
                }
            })
        }.onFailure {
            Log.w(TAG, "offline manager unavailable: ${it.javaClass.simpleName}")
            finishMapRegion(routeKey, success = false)
        }
    }

    private fun observeAndActivate(region: OfflineRegion, routeKey: String, protectedKeys: Set<String>) {
        activeRegion = region
        region.setObserver(object : OfflineRegion.OfflineRegionObserver {
            override fun onStatusChanged(status: OfflineRegionStatus) {
                val pct = if (status.requiredResourceCount > 0L) {
                    ((status.completedResourceCount * 100L) / status.requiredResourceCount).toInt().coerceIn(0, 100)
                } else 0
                if (currentKey == routeKey) {
                    val now = SystemClock.elapsedRealtime()
                    if (pct > lastMapPctSeen) {
                        lastMapPctSeen = pct
                        lastMapProgressAtMs = now
                    }
                    mapPct = pct
                    val tilesOk = tilePct >= 100
                    emitThrottled(routeKey, tilesReady = tilesOk, mapComplete = status.isComplete, unmetered = true)
                }
                if (status.isComplete) {
                    mapCompleteKeys.add(routeKey)
                    clearMapWatchdog()
                    region.setDownloadState(OfflineRegion.STATE_INACTIVE)
                    finishMapRegion(routeKey, success = true)
                    trimRegionsIfNeeded(protectedKeys)
                }
            }

            override fun onError(error: org.maplibre.android.offline.OfflineRegionError) {
                Log.w(TAG, "offline map region error reason=${error.reason}")
                clearMapWatchdog()
                region.setDownloadState(OfflineRegion.STATE_INACTIVE)
                finishMapRegion(routeKey, success = false)
            }

            override fun mapboxTileCountLimitExceeded(limit: Long) {
                Log.w(TAG, "offline map limit reached limit=$limit")
                clearMapWatchdog()
                region.setDownloadState(OfflineRegion.STATE_INACTIVE)
                finishMapRegion(routeKey, success = false)
            }
        })
        val now = SystemClock.elapsedRealtime()
        mapStartedAtMs = now
        lastMapProgressAtMs = now
        lastMapPctSeen = -1
        armMapWatchdog(routeKey)
        region.setDownloadState(OfflineRegion.STATE_ACTIVE)
    }

    private fun finishMapRegion(routeKey: String, success: Boolean) {
        clearMapWatchdog()
        if (activeRegion != null && readRegionKey(activeRegion!!) == routeKey) {
            activeRegion = null
        }
        if (success) {
            mapPct = 100
            mapCompleteKeys.add(routeKey)
        }
        if (currentKey == routeKey) {
            val tilesOk = tilePct >= 100
            if (tilesOk || !success) preparing = false
            emitThrottled(routeKey, tilesReady = tilesOk, mapComplete = success, unmetered = true, force = true)
        }
    }

    fun trimRegionsIfNeeded(protectedKeys: Set<String> = emptySet()) {
        runCatching {
            offlineManager.listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
                override fun onList(offlineRegions: Array<OfflineRegion>?) {
                    val regions = offlineRegions ?: return
                    val metas = mutableListOf<Pair<OfflineRegion, OfflineRegionMeta>>()
                    var pending = regions.size
                    if (pending == 0) {
                        regionUsageBytes = 0L
                        return
                    }
                    for (r in regions) {
                        val key = readRegionKey(r) ?: continue
                        val ts = readRegionLastUsed(r)
                        r.getStatus(object : OfflineRegion.OfflineRegionStatusCallback {
                            override fun onStatus(status: OfflineRegionStatus?) {
                                val bytes = status?.completedResourceSize ?: 0L
                                if (status?.isComplete == true) mapCompleteKeys.add(key)
                                synchronized(metas) {
                                    metas.add(r to OfflineRegionMeta(key, bytes, ts))
                                    pending--
                                    if (pending == 0) {
                                        regionUsageBytes = metas.sumOf { it.second.sizeBytes }
                                        val toEvict = selectOfflineRegionsToEvict(metas.map { it.second }, OFFLINE_MAP_LIMIT_BYTES, protectedKeys).toSet()
                                        for ((reg, meta) in metas) {
                                            if (meta.routeKey in toEvict) {
                                                mapCompleteKeys.remove(meta.routeKey)
                                                reg.delete(object : OfflineRegion.OfflineRegionDeleteCallback {
                                                    override fun onDelete() {}
                                                    override fun onError(error: String) {}
                                                })
                                            }
                                        }
                                    }
                                }
                            }
                            override fun onError(error: String?) {
                                synchronized(metas) { pending-- }
                            }
                        })
                    }
                }
                override fun onError(error: String) {}
            })
        }
    }

    fun clearAllRegions(protectedKeys: Set<String> = emptySet()) {
        runCatching {
            offlineManager.listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
                override fun onList(offlineRegions: Array<OfflineRegion>?) {
                    offlineRegions?.forEach { r ->
                        val key = readRegionKey(r)
                        if (key == null || key !in protectedKeys) {
                            if (key != null) mapCompleteKeys.remove(key)
                            r.delete(object : OfflineRegion.OfflineRegionDeleteCallback {
                                override fun onDelete() {}
                                override fun onError(error: String) {}
                            })
                        }
                    }
                    regionUsageBytes = 0L
                }
                override fun onError(error: String) {}
            })
        }
    }

    fun pause() {
        preparing = false
        clearMapWatchdog()
        runCatching { activeRegion?.setDownloadState(OfflineRegion.STATE_INACTIVE) }
        activeRegion = null
    }

    private fun emitThrottled(routeKey: String, tilesReady: Boolean, mapComplete: Boolean, unmetered: Boolean, force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastProgressEmitMs < 200L) return
        lastProgressEmitMs = now
        val st = resolveUnifiedOfflineState(
            routeKey = routeKey,
            hasRoute = true,
            tilesReady = tilesReady,
            mapComplete = mapComplete,
            preparing = preparing,
            tilePct = tilePct,
            mapPct = mapPct,
            unmeteredWifi = unmetered
        )
        mainHandler.post { onStateChanged(st) }
    }

    private fun readRegionKey(region: OfflineRegion): String? = runCatching {
        val obj = com.google.gson.JsonParser.parseString(String(region.metadata, StandardCharsets.UTF_8)).asJsonObject
        obj.get("routeKey")?.asString
    }.getOrNull()

    private fun readRegionLastUsed(region: OfflineRegion): Long = runCatching {
        val obj = com.google.gson.JsonParser.parseString(String(region.metadata, StandardCharsets.UTF_8)).asJsonObject
        obj.get("lastUsedMs")?.asLong ?: 0L
    }.getOrDefault(0L)
}
