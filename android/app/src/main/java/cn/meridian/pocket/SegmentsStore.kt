package cn.meridian.pocket

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.ProtocolException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

data class TileRelaySource(
    val host: String,
    val port: Int,
    val authToken: String,
    val certSha256: String
)

class LowStorageException(message: String) : IOException(message)

/** Requires usable disk space >= 1.5x the bytes to be downloaded. */
internal fun hasEnoughFreeSpace(usableBytes: Long, requiredBytes: Long): Boolean =
    requiredBytes <= 0L || usableBytes >= (requiredBytes * 1.5).toLong()

private const val BASE = "https://brouter.de/brouter/segments4/"
private const val CACHE_INDEX_FILE = "rd5-cache.json"
private const val MIB = 1024L * 1024L
internal const val DEFAULT_TILE_LIMIT_MIB = 1024
internal val SUPPORTED_TILE_LIMITS_MIB = listOf(512, 1024, 2048)
private val range = Regex("""bytes (\d+)-(\d+)/(\d+)""")
private val strongTag = Regex("\"[!#-~]*\"")
private val modifiedDate = Regex("""[A-Za-z]{3}, \d{2} [A-Za-z]{3} \d{4} \d{2}:\d{2}:\d{2} GMT""")

private fun String.usableValidator() = length in 1..512 && (strongTag.matches(this) || modifiedDate.matches(this))

internal fun tileLimitLabel(limitMiB: Int): String = when (limitMiB) {
    1024 -> "1 GB"
    2048 -> "2 GB"
    else -> "$limitMiB MB"
}

private data class TileMeta(val downloadedAt: Long, val lastUsedAt: Long)

class SegmentStore(
    private val root: File,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        // The read timeout bounds stalled transfers. A healthy large download can take minutes.
        .build(),
    private val relayClientBuilder: (String) -> OkHttpClient = { sha ->
        SyncTls.buildPinnedClient(sha, timeoutSec = 15)
    }
) {
    private val dir = File(root, "segments4")
    private val indexFile = File(root, CACHE_INDEX_FILE)
    private val gson = Gson()
    private val roads = ReentrantReadWriteLock(true)
    private val epoch = AtomicLong()
    private val tileLocks = ConcurrentHashMap<String, Any>()
    private val activeCalls = ConcurrentHashMap<Call, Long>()
    @Volatile private var sizes = emptyMap<String, Long>()
    @Volatile private var modified = emptyMap<String, Long>()
    @Volatile private var cachedLimitMiB = DEFAULT_TILE_LIMIT_MIB
    @Volatile private var limitBytesOverride: Long? = null
    private val meta = linkedMapOf<String, TileMeta>()

    init {
        loadIndex()
    }

    fun installed(): Map<String, Long> = sizes
    fun has(name: String): Boolean {
        val verifiedLength = sizes[name] ?: return false
        val file = File(dir, name)
        return file.length() == verifiedLength && file.lastModified() == modified[name]
    }
    fun covers(points: List<Place>): Boolean = points.isNotEmpty() && requiredTiles(points).all(::has)
    fun <T> withRoads(solve: () -> T): T = roads.read { solve() }
    fun limitMiB(): Int = cachedLimitMiB
    fun usageBytes(): Long = sizes.values.sum()
    @Synchronized fun lastUsedMap(): Map<String, Long> = meta.mapValues { it.value.lastUsedAt }

    private fun effectiveLimitBytes(): Long = limitBytesOverride ?: (cachedLimitMiB.toLong() * MIB)

    @Synchronized internal fun setLimitBytesForTest(bytes: Long?) {
        limitBytesOverride = bytes
    }

    @Synchronized internal fun setLastUsedForTest(name: String, timestampMs: Long) {
        val prev = meta[name] ?: return
        meta[name] = prev.copy(lastUsedAt = timestampMs)
    }

    private fun loadIndex() {
        runCatching {
            if (!indexFile.isFile) return
            val obj = JsonParser.parseString(indexFile.readText()).asJsonObject
            val lim = obj.get("limitMiB")?.asInt
            if (lim != null && lim in SUPPORTED_TILE_LIMITS_MIB) cachedLimitMiB = lim
            val entries = obj.getAsJsonObject("entries") ?: return
            meta.clear()
            for ((k, v) in entries.entrySet()) {
                if (!validTileName(k) || !v.isJsonObject) continue
                val e = v.asJsonObject
                val dl = e.get("downloadedAt")?.asLong ?: 0L
                val lu = e.get("lastUsedAt")?.asLong ?: dl
                meta[k] = TileMeta(dl, lu)
            }
        }
    }

    private fun saveIndex() {
        runCatching {
            if (!root.isDirectory) root.mkdirs()
            val entries = JsonObject()
            for ((k, v) in meta) {
                entries.add(k, JsonObject().apply {
                    addProperty("downloadedAt", v.downloadedAt)
                    addProperty("lastUsedAt", v.lastUsedAt)
                })
            }
            val payload = JsonObject().apply {
                addProperty("limitMiB", cachedLimitMiB)
                add("entries", entries)
            }
            val tmp = File(root, "$CACHE_INDEX_FILE.tmp")
            tmp.writeText(gson.toJson(payload))
            Files.move(tmp.toPath(), indexFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }
    }

    @Synchronized fun setLimitMiB(limitMiB: Int, protectedTiles: Set<String> = emptySet()): Int {
        val next = if (limitMiB in SUPPORTED_TILE_LIMITS_MIB) limitMiB else DEFAULT_TILE_LIMIT_MIB
        cachedLimitMiB = next
        saveIndex()
        return trimToLimit(protectedTiles, targetRatio = 1.0)
    }

    @Synchronized fun touch(names: Collection<String>, nowMs: Long = System.currentTimeMillis()) {
        var changed = false
        for (name in names) {
            if (!sizes.containsKey(name)) continue
            val prev = meta[name]
            val dl = prev?.downloadedAt ?: nowMs
            val next = if (prev != null && nowMs <= prev.lastUsedAt) prev else TileMeta(dl, nowMs)
            if (prev != next) {
                meta[name] = next
                changed = true
            }
        }
        if (changed) saveIndex()
    }

    @Synchronized fun trimToLimit(protectedTiles: Set<String> = emptySet(), targetRatio: Double = 0.85): Int {
        val limit = effectiveLimitBytes()
        var total = sizes.values.sum()
        if (total <= limit) return 0
        val target = (limit * targetRatio.coerceIn(0.5, 1.0)).toLong()
        val evictable = sizes.keys
            .filterNot { it in protectedTiles }
            .sortedBy { meta[it]?.lastUsedAt ?: 0L }
        var removed = 0
        for (name in evictable) {
            if (total <= target) break
            val file = File(dir, name)
            val sz = sizes[name] ?: continue
            val deleted = roads.write {
                if (!file.exists() || file.delete()) {
                    sizes = sizes - name
                    modified = modified - name
                    true
                } else false
            }
            if (deleted) {
                discardPartial(file)
                meta.remove(name)
                total -= sz
                removed++
            }
        }
        if (removed > 0) saveIndex()
        return removed
    }

    @Synchronized fun clearAll(protectedTiles: Set<String> = emptySet()): Int {
        var removed = 0
        for (name in sizes.keys.toList()) {
            if (name in protectedTiles) continue
            if (remove(name)) removed++
        }
        return removed
    }

    private fun target(name: String): File {
        require(validTileName(name)) { "请选择有效的离线路网文件" }
        check(dir.isDirectory || dir.mkdirs() || dir.isDirectory) { "无法访问本地路网目录" }
        return File(dir, name)
    }

    @Synchronized fun scan(): Map<String, Long> {
        val found = mutableMapOf<String, Long>()
        for (file in dir.listFiles().orEmpty()) {
            if (!file.isFile || !validTileName(file.name)) continue
            try {
                verifyRd5(file)
                found[file.name] = file.length()
            } catch (_: Exception) {
                // A detour can read an adjacent tile without consulting the initial coverage test.
                roads.write { file.renameTo(File(dir, file.name + ".invalid")) }
            }
        }
        modified = found.keys.associateWith { File(dir, it).lastModified() }
        sizes = found.toMap()
        val now = System.currentTimeMillis()
        var dirty = meta.keys.removeAll { it !in found }
        for (name in found.keys) {
            if (!meta.containsKey(name)) {
                val mtime = File(dir, name).lastModified().takeIf { it > 0L } ?: now
                meta[name] = TileMeta(mtime, mtime)
                dirty = true
            }
        }
        if (dirty) saveIndex()
        trimToLimit()
        return sizes
    }

    @Synchronized fun remove(name: String): Boolean {
        val file = target(name)
        discardPartial(file)
        return roads.write {
            if (file.exists() && !file.delete()) false else {
                sizes = sizes - name
                modified = modified - name
                if (meta.remove(name) != null) saveIndex()
                true
            }
        }
    }

    fun cancel() {
        val next = epoch.incrementAndGet()
        activeCalls.forEach { (call, id) -> if (id < next) call.cancel() }
    }

    private fun checkLimit(name: String, length: Long, protectedTiles: Set<String>) {
        val reserved = sizes.entries.sumOf { (key, size) -> if (key != name && key in protectedTiles) size else 0L }
        if (length + reserved > effectiveLimitBytes()) throw LowStorageException("离线空间不足")
    }

    @Synchronized private fun publish(stage: File, dest: File, checkActive: () -> Unit, protectedTiles: Set<String> = emptySet()): Long {
        val length = stage.length()
        val now = System.currentTimeMillis()
        checkLimit(dest.name, length, protectedTiles)
        roads.write {
            checkActive()
            Files.move(stage.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            modified = modified + (dest.name to dest.lastModified())
            sizes = sizes + (dest.name to length)
        }
        val prev = meta[dest.name]
        meta[dest.name] = TileMeta(prev?.downloadedAt ?: now, now)
        saveIndex()
        trimToLimit(protectedTiles + dest.name)
        return length
    }

    fun importTile(name: String, input: InputStream, allow: () -> Boolean = { true }): Long = input.use { data ->
        val dest = target(name)
        val id = epoch.get()
        fun guard() {
            if (id != epoch.get() || Thread.currentThread().isInterrupted || !allow()) throw CancellationException()
        }
        synchronized(tileLocks.computeIfAbsent(name) { Any() }) {
            guard()
            val stage = File.createTempFile("rd5-", ".tmp", dir)
            try {
                copy(data, stage, 0, -1, ::guard) { _, _ -> }
                verifyRd5(stage, guard = ::guard)
                publish(stage, dest, ::guard).also { discardPartial(dest) }
            } finally {
                stage.delete()
            }
        }
    }

    private fun discardPartial(dest: File) {
        File(dir, dest.name + ".part").delete()
        File(dir, dest.name + ".validator").delete()
    }

    private fun copy(
        input: InputStream, file: File, offset: Long, expected: Long,
        guard: () -> Unit, downloading: Boolean = false, progress: (Long, Long) -> Unit
    ) {
        var seen = offset
        val buffer = ByteArray(65536)
        var lastUpdate = System.nanoTime()
        var nextSpaceCheck = offset
        progress(seen, expected)
        FileOutputStream(file, offset > 0).use { out ->
            while (true) {
                guard()
                val n = try {
                    input.read(buffer)
                } catch (e: IOException) {
                    if (!downloading) throw e
                    progress(seen, expected)
                    // OkHttp reports a prematurely closed fixed-length response as a protocol error.
                    if (e is ProtocolException && seen < expected) throw RoadNetworkFailure(EOFException())
                    throw RoadNetworkFailure(e)
                }
                if (n < 0) break
                guard()
                seen += n
                require(seen <= MAX_RD5_BYTES && (expected < 0 || seen <= expected)) { "离线路网文件过大" }
                if (seen >= nextSpaceCheck) {
                    if (seen > effectiveLimitBytes() || !hasEnoughFreeSpace(dir.usableSpace, maxOf(n.toLong(), expected - seen + n))) {
                        throw LowStorageException("离线空间不足")
                    }
                    nextSpaceCheck = seen + MIB
                }
                out.write(buffer, 0, n)
                if (System.nanoTime() - lastUpdate > 150_000_000L) {
                    lastUpdate = System.nanoTime()
                    progress(seen, expected)
                }
            }
            if (expected >= 0 && expected != seen) {
                progress(seen, expected)
                throw RoadNetworkFailure(EOFException())
            }
            out.fd.sync()
        }
        progress(seen, expected)
    }

    private fun Response.validator() = header("ETag")?.takeIf { it.usableValidator() && strongTag.matches(it) }
        ?: header("Last-Modified")?.takeIf { modifiedDate.matches(it) }

    private fun Response.total(offset: Long): Long {
        require(header("Content-Encoding")?.equals("identity", ignoreCase = true) != false) { "离线数据编码异常" }
        val length = requireNotNull(body).contentLength()
        if (code == 200) return length
        val (start, end, total) = range.matchEntire(header("Content-Range").orEmpty())?.destructured
            ?: throw IllegalArgumentException("离线数据续传位置不一致")
        val size = total.toLong()
        require(start.toLong() == offset && end.toLong() == size - 1 && size > offset &&
            (length == -1L || length == size - offset)) { "离线数据续传位置不一致" }
        return size
    }

    private fun downloadFromEndpoint(
        name: String,
        url: String,
        http: OkHttpClient,
        bearerToken: String?,
        validatorScope: String,
        allow: () -> Boolean,
        protectedTiles: Set<String>,
        id: Long,
        progress: (Long, Long) -> Unit
    ): Long {
        fun active() = id == epoch.get() && !Thread.currentThread().isInterrupted && allow()
        fun guard() { if (!active()) throw CancellationException("下载已暂停") }
        guard()
        val dest = target(name)
        val part = File(dir, "$name.part")
        val memo = File(dir, "$name.validator")
        var resetRange = false
        var retries = 0
        while (true) {
            guard()
            val offset = part.length()
            // Keep validators tied to the original source. Older public downloads used a bare ETag.
            val saved = if (offset in 1..MAX_RD5_BYTES && memo.length() in 1..600) memo.readText() else ""
            val stamp = saved.substringBefore('\n')
            val resume = stamp.usableValidator() && saved.substringAfter('\n', "") == validatorScope
            val request = Request.Builder().url(url)
                .header("User-Agent", "Meridian-Android/0.4 (offline)")
                .header("Accept-Encoding", "identity")
                .apply {
                    if (!bearerToken.isNullOrBlank()) header("Authorization", "Bearer $bearerToken")
                    if (resume) header("Range", "bytes=$offset-").header("If-Range", stamp)
                }
                .build()
            val call = http.newCall(request)
            activeCalls[call] = id
            val waitMs = try {
                guard()
                val response = try { call.execute() } catch (e: IOException) { throw RoadNetworkFailure(e) }
                val written = response.use { r ->
                    guard()
                    if (resume && !resetRange && (r.code == 416 || (r.code == 206 && r.validator() != stamp))) {
                        // Cancellation may have interrupted verification after the final byte was written.
                        if (r.code == 416 && r.validator() == stamp && r.header("Content-Range") == "bytes */$offset") {
                            progress(offset, offset)
                            return@use true
                        }
                        resetRange = true
                        discardPartial(dest)
                        return@use false
                    }
                    if (r.code != 200 && !(r.code == 206 && resume && r.validator() == stamp)) {
                        throw RoadResponseFailure(r.code, r.header("Retry-After"))
                    }
                    val start = if (r.code == 206) offset else 0L
                    val total = try { r.total(start) } catch (e: IllegalArgumentException) {
                        if (start > 0) discardPartial(dest)
                        throw e
                    }
                    require(total == -1L || total in 313..MAX_RD5_BYTES) { "离线数据大小异常" }
                    checkLimit(name, total.coerceAtLeast(start), protectedTiles)
                    val remaining = if (total > start) total - start else 0L
                    if (!hasEnoughFreeSpace(dir.usableSpace, remaining)) {
                        throw LowStorageException("离线空间不足，请清理后重试")
                    }
                    if (start == 0L) {
                        discardPartial(dest)
                        check(!part.exists() && !memo.exists()) { "无法重置离线数据下载" }
                        r.validator()?.let { memo.writeText(if (validatorScope.isEmpty()) it else "$it\n$validatorScope") }
                    }
                    copy(requireNotNull(r.body).byteStream(), part, start, total, ::guard, true, progress)
                    true
                }
                if (!written) continue
                guard()
                try {
                    verifyRd5(part, downloaded = true, guard = ::guard)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    discardPartial(dest)
                    if (e is IOException) throw IllegalArgumentException("离线数据校验未通过", e)
                    throw e
                }
                return publish(part, dest, ::guard, protectedTiles).also { memo.delete() }
            } catch (e: IOException) {
                guard()
                roadRetryDelayMs(e, retries++, relay = bearerToken != null) ?: throw e
            } finally {
                activeCalls.remove(call)
            }
            var left = waitMs
            while (left > 0) {
                guard()
                val sleep = minOf(left, 100L)
                try { Thread.sleep(sleep) } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw CancellationException()
                }
                left -= sleep
            }
        }
    }

    /** A request may arrive before startup scanning finishes. Never trust an unverified file. */
    @Synchronized private fun cachedLength(name: String, active: () -> Boolean): Long? {
        val file = File(dir, name)
        if (!file.isFile) return null
        if (has(name)) return sizes[name]
        try {
            verifyRd5(file) { if (!active()) throw CancellationException() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            roads.write { file.renameTo(File(dir, "$name.invalid")) }
            sizes = sizes - name
            modified = modified - name
            return null
        }
        val length = file.length()
        modified = modified + (name to file.lastModified())
        sizes = sizes + (name to length)
        touch(listOf(name))
        return length
    }

    /**
     * Per-tile locked download preferring paired desktop LAN relay (pinned HTTPS + Range)
     * and falling back automatically to official brouter.de.
     */
    fun download(
        name: String,
        allow: () -> Boolean,
        protectedTiles: Set<String> = emptySet(),
        relay: (() -> TileRelaySource?)? = null,
        relayOnly: Boolean = false,
        refresh: Boolean = false,
        progress: (Long, Long) -> Unit = { _, _ -> }
    ): Long {
        require(validTileName(name)) { "请选择有效的离线路网文件" }
        val id = epoch.get()
        val lock = tileLocks.computeIfAbsent(name) { Any() }
        synchronized(lock) {
            fun active() = id == epoch.get() && !Thread.currentThread().isInterrupted && allow()
            if (!active()) throw CancellationException("下载已暂停")

            // Another worker can finish while this request waits for the same tile.
            if (!refresh) cachedLength(name, ::active)?.let { length ->
                if (!active()) throw CancellationException()
                progress(length, length)
                return length
            }

            val relaySrc = runCatching { relay?.invoke() }.getOrNull()
            if (relaySrc != null && relaySrc.authToken.isNotBlank() && relaySrc.port in 1..65535 &&
                SyncTls.isAllowedSyncHost(relaySrc.host)) {
                fun relayActive() = active() && relay?.invoke() == relaySrc
                try {
                    val url = HttpUrl.Builder().scheme("https").host(relaySrc.host).port(relaySrc.port)
                        .addPathSegments("api/v1/tiles/$name").build()
                    val pinned = relayClientBuilder(relaySrc.certSha256).newBuilder()
                        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
                        .addInterceptor { chain ->
                            if (!relayActive()) throw IOException("下载已暂停")
                            chain.proceed(chain.request())
                        }.build()
                    return downloadFromEndpoint(
                        name = name,
                        url = url.toString(),
                        http = pinned,
                        bearerToken = relaySrc.authToken,
                        validatorScope = "lan-" + SyncProtocol.normalizeCertFingerprint(relaySrc.certSha256),
                        allow = ::relayActive,
                        protectedTiles = protectedTiles,
                        id = id,
                        progress = progress
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: LowStorageException) {
                    throw e
                } catch (e: Exception) {
                    if (relayOnly) throw RoadRelayFailure(e)
                    // Only a queue permitted to use the network may fall back to the public source.
                }
            }

            if (relayOnly) throw RoadRelayFailure()
            val remote = client.newBuilder().followRedirects(false).followSslRedirects(false)
                .retryOnConnectionFailure(false).addInterceptor { chain ->
                    if (!active()) throw IOException("下载已暂停")
                    chain.proceed(chain.request())
                }.build()
            return downloadFromEndpoint(
                name = name,
                url = BASE + name,
                http = remote,
                bearerToken = null,
                validatorScope = "",
                allow = allow,
                protectedTiles = protectedTiles,
                id = id,
                progress = progress
            )
        }
    }
}
