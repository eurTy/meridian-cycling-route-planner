package cn.meridian.pocket

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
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
        .callTimeout(90, TimeUnit.SECONDS)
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
    private val activeCalls = ConcurrentHashMap.newKeySet<Call>()
    @Volatile private var transfer: Call? = null
    @Volatile private var sizes = emptyMap<String, Long>()
    @Volatile private var cachedLimitMiB = DEFAULT_TILE_LIMIT_MIB
    @Volatile private var limitBytesOverride: Long? = null
    private val meta = linkedMapOf<String, TileMeta>()

    init {
        loadIndex()
    }

    fun installed(): Map<String, Long> = sizes
    fun has(name: String): Boolean = sizes.containsKey(name)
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
        require(validTileName(name)) { "请选择标准命名的 5° × 5° 路网，例如 E115_N25.rd5" }
        check(dir.isDirectory || dir.mkdirs()) { "无法访问本地路网目录" }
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
                if (meta.remove(name) != null) saveIndex()
                true
            }
        }
    }

    fun cancel() {
        epoch.incrementAndGet()
        transfer?.cancel()
        activeCalls.forEach { runCatching { it.cancel() } }
    }

    private fun publish(stage: File, dest: File, checkActive: () -> Unit, protectedTiles: Set<String> = emptySet()): Long {
        val length = stage.length()
        val now = System.currentTimeMillis()
        roads.write {
            checkActive()
            Files.move(stage.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            sizes = sizes + (dest.name to length)
        }
        val prev = meta[dest.name]
        meta[dest.name] = TileMeta(prev?.downloadedAt ?: now, now)
        saveIndex()
        trimToLimit(protectedTiles + dest.name)
        return length
    }

    @Synchronized fun importTile(name: String, input: InputStream): Long = input.use { data ->
        val dest = target(name)
        val stage = File.createTempFile("rd5-", ".tmp", dir)
        val id = epoch.get()
        fun guard() {
            if (id != epoch.get() || Thread.currentThread().isInterrupted) throw CancellationException()
        }
        try {
            copy(data, stage, 0, -1, ::guard) { _, _ -> }
            verifyRd5(stage, guard = ::guard)
            publish(stage, dest, ::guard).also { discardPartial(dest) }
        } finally {
            stage.delete()
        }
    }

    private fun discardPartial(dest: File) {
        File(dir, dest.name + ".part").delete()
        File(dir, dest.name + ".validator").delete()
    }

    private fun copy(
        input: InputStream, file: File, offset: Long, expected: Long,
        guard: () -> Unit, progress: (Long, Long) -> Unit
    ) {
        var seen = offset
        val buffer = ByteArray(65536)
        var lastUpdate = System.nanoTime()
        progress(seen, expected)
        FileOutputStream(file, offset > 0).use { out ->
            while (true) {
                guard()
                val n = input.read(buffer)
                if (n < 0) break
                seen += n
                require(seen <= MAX_RD5_BYTES && (expected < 0 || seen <= expected)) { "RD5 超出允许大小" }
                out.write(buffer, 0, n)
                if (System.nanoTime() - lastUpdate > 150_000_000L) {
                    lastUpdate = System.nanoTime()
                    progress(seen, expected)
                }
            }
            if (expected >= 0 && expected != seen) throw IOException("下载中断，重试可继续")
            out.fd.sync()
        }
        progress(seen, expected)
    }

    private fun Response.validator() = header("ETag")?.takeIf { it.startsWith('"') && it.endsWith('"') }
        ?: header("Last-Modified")

    private fun Response.total(offset: Long): Long {
        val length = body?.contentLength() ?: throw IOException("路网下载无响应")
        if (code == 200) return length
        val (start, end, total) = range.matchEntire(header("Content-Range").orEmpty())?.destructured
            ?: throw IOException("瓦片续传位置未知")
        val size = total.toLong()
        require(start.toLong() == offset && end.toLong() == size - 1 && size > offset &&
            (length == -1L || length == size - offset)) { "瓦片续传位置不一致" }
        return size
    }

    private fun downloadFromEndpoint(
        name: String,
        url: String,
        http: OkHttpClient,
        bearerToken: String?,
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
        repeat(2) { attempt ->
            guard()
            val offset = part.length()
            val stamp = if (offset in 1..MAX_RD5_BYTES && memo.length() in 1..512) memo.readText() else ""
            val resume = stamp.isNotBlank() && stamp.all { it.code in 32..126 }
            val request = Request.Builder().url(url)
                .header("User-Agent", "Meridian-Android/0.4 (offline)")
                .header("Accept-Encoding", "identity")
                .apply {
                    if (!bearerToken.isNullOrBlank()) header("Authorization", "Bearer $bearerToken")
                    if (resume) header("Range", "bytes=$offset-").header("If-Range", stamp)
                }
                .build()
            val call = http.newCall(request)
            transfer = call
            activeCalls.add(call)
            try {
                guard()
                call.execute().use { r ->
                    guard()
                    if (resume && attempt == 0 && (r.code == 416 || (r.code == 206 && r.validator() != stamp))) {
                        discardPartial(dest)
                        return@repeat
                    }
                    if (r.code != 200 && !(r.code == 206 && resume && r.validator() == stamp)) {
                        throw IOException("离线数据获取失败（${r.code}）")
                    }
                    val start = if (r.code == 206) offset else 0L
                    val total = r.total(start)
                    require(total == -1L || total in 313..MAX_RD5_BYTES) { "离线数据大小异常" }
                    val remaining = if (total > start) total - start else 0L
                    if (!hasEnoughFreeSpace(dir.usableSpace, remaining)) {
                        throw LowStorageException("离线空间不足，请清理后重试")
                    }
                    if (start == 0L) {
                        discardPartial(dest)
                        check(!part.exists() && !memo.exists()) { "无法重置离线数据下载" }
                        r.validator()?.let { memo.writeText(it) }
                    }
                    copy(requireNotNull(r.body).byteStream(), part, start, total, ::guard, progress)
                }
                guard()
                try {
                    verifyRd5(part, downloaded = true, guard = ::guard)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    discardPartial(dest)
                    throw e
                }
                return publish(part, dest, ::guard, protectedTiles).also { memo.delete() }
            } catch (e: IOException) {
                guard()
                throw e
            } finally {
                activeCalls.remove(call)
                if (transfer === call) transfer = null
            }
        }
        throw IOException("离线数据获取失败")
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
        progress: (Long, Long) -> Unit = { _, _ -> }
    ): Long {
        val lock = tileLocks.computeIfAbsent(name) { Any() }
        synchronized(lock) {
            val id = epoch.get()
            fun active() = id == epoch.get() && !Thread.currentThread().isInterrupted && allow()
            if (!active()) throw CancellationException("下载已暂停")

            val relaySrc = runCatching { relay?.invoke() }.getOrNull()
            if (relaySrc != null && relaySrc.authToken.isNotBlank() && relaySrc.port in 1..65535) {
                val pinned = relayClientBuilder(relaySrc.certSha256)
                    .newBuilder()
                    .addInterceptor { chain ->
                        if (!active()) throw IOException("下载已暂停")
                        chain.proceed(chain.request())
                    }
                    .build()
                try {
                    return downloadFromEndpoint(
                        name = name,
                        url = "https://${relaySrc.host}:${relaySrc.port}/api/v1/tiles/$name",
                        http = pinned,
                        bearerToken = relaySrc.authToken,
                        allow = allow,
                        protectedTiles = protectedTiles,
                        id = id,
                        progress = progress
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: LowStorageException) {
                    throw e
                } catch (_: Exception) {
                    // Relay failed or unavailable; fall through silently to brouter.de
                }
            }

            val remote = client.newBuilder().addInterceptor { chain ->
                if (!active()) throw IOException("下载已暂停")
                chain.proceed(chain.request())
            }.build()
            return downloadFromEndpoint(
                name = name,
                url = BASE + name,
                http = remote,
                bearerToken = null,
                allow = allow,
                protectedTiles = protectedTiles,
                id = id,
                progress = progress
            )
        }
    }
}
