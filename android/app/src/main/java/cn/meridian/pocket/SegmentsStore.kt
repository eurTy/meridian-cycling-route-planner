package cn.meridian.pocket

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

private const val BASE = "https://brouter.de/brouter/segments4/"
private val range = Regex("""bytes (\d+)-(\d+)/(\d+)""")

class SegmentStore(
    root: File,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.MINUTES)
        .build()
) {
    private val dir = File(root, "segments4")
    private val roads = ReentrantReadWriteLock(true)
    private val epoch = AtomicLong()
    @Volatile private var transfer: Call? = null
    @Volatile private var sizes = emptyMap<String, Long>()

    fun installed(): Map<String, Long> = sizes
    fun has(name: String): Boolean = sizes.containsKey(name)
    fun covers(points: List<Place>): Boolean = points.isNotEmpty() && requiredTiles(points).all(::has)
    fun <T> withRoads(solve: () -> T): T = roads.read { solve() }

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
        return sizes
    }

    @Synchronized fun remove(name: String): Boolean {
        val file = target(name)
        discardPartial(file)
        return roads.write {
            if (file.exists() && !file.delete()) false else {
                sizes = sizes - name
                true
            }
        }
    }

    fun cancel() {
        epoch.incrementAndGet()
        transfer?.cancel()
    }

    private fun publish(stage: File, dest: File, checkActive: () -> Unit): Long {
        val length = stage.length()
        roads.write {
            checkActive()
            Files.move(stage.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            sizes = sizes + (dest.name to length)
        }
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

    @Synchronized fun download(
        name: String, allow: () -> Boolean, progress: (Long, Long) -> Unit = { _, _ -> }
    ): Long {
        val id = epoch.get()
        fun active() = id == epoch.get() && !Thread.currentThread().isInterrupted && allow()
        fun guard() { if (!active()) throw CancellationException("下载已暂停") }
        guard()
        val dest = target(name)
        val part = File(dir, "$name.part")
        val memo = File(dir, "$name.validator")
        val http = client.newBuilder().addInterceptor { chain ->
            if (!active()) throw IOException("下载已暂停")
            chain.proceed(chain.request())
        }.build()
        repeat(2) { attempt ->
            guard()
            val offset = part.length()
            val stamp = if (offset in 1..MAX_RD5_BYTES && memo.length() in 1..512) memo.readText() else ""
            val resume = stamp.isNotBlank() && stamp.all { it.code in 32..126 }
            val request = Request.Builder().url(BASE + name)
                .header("User-Agent", "Meridian-Android/0.3 (BRouter segments)")
                .header("Accept-Encoding", "identity")
                .apply { if (resume) header("Range", "bytes=$offset-").header("If-Range", stamp) }
                .build()
            val call = http.newCall(request)
            transfer = call
            try {
                guard()
                call.execute().use { r ->
                    guard()
                    if (resume && attempt == 0 && (r.code == 416 || r.code == 206 && r.validator() != stamp)) {
                        discardPartial(dest)
                        return@repeat
                    }
                    if (r.code != 200 && !(r.code == 206 && resume && r.validator() == stamp))
                        throw IOException("瓦片下载失败（HTTP " + r.code + "）")
                    val start = if (r.code == 206) offset else 0L
                    val total = r.total(start)
                    require(total == -1L || total in 313..MAX_RD5_BYTES) { "RD5 响应大小异常" }
                    if (start == 0L) {
                        discardPartial(dest)
                        check(!part.exists() && !memo.exists()) { "无法重置瓦片下载" }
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
                return publish(part, dest, ::guard).also { memo.delete() }
            } catch (e: IOException) {
                guard()
                throw e
            } finally {
                transfer = null
            }
        }
        throw IOException("瓦片下载失败")
    }
}
