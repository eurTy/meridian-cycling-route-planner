package cn.meridian.pocket

import java.io.IOException
import okhttp3.Interceptor
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer

internal const val OFFLINE_MORE = "本批下载已达上限，点击继续下一批"

/** Limits one user request, independently of the on-device cache quota. */
internal object OfflineMapBudget : Interceptor {
    // Leave headroom for requests that MapLibre Native already has in flight.
    private const val MAX_BYTES = 42_000_000L
    private const val MAX_TILES = 2_900

    class Batch(
        initialBytes: Long = 0L, initialTiles: Int = 0,
        private val checkpoint: (Long, Int) -> Unit = { _, _ -> }
    ) {
        @Volatile var exhausted = false
            private set
        @Volatile var received = 0L
            private set
        private var bytes = initialBytes.coerceIn(0L, MAX_BYTES)
        private var tiles = initialTiles.coerceIn(0, MAX_TILES)
        private var reservedBytes = bytes
        private var reservedTiles = tiles
        private var closed = false

        @Synchronized fun canStart(part: OfflineMapPart): Boolean {
            return !closed && !exhausted && bytes < 32_000_000L && tiles + part.tileCount <= MAX_TILES
        }

        @Synchronized fun charge(length: Long, tile: Boolean = false, success: Boolean = true) {
            if (closed) throw IOException("下载已停止")
            if (exhausted) throw IOException(OFFLINE_MORE)
            bytes += length
            if (success) received += length
            if (tile) tiles++
            // Reserve a small block before the next reads. If the process dies,
            // resuming the same route cannot silently open another full batch.
            if (bytes > reservedBytes || tiles > reservedTiles) {
                if (bytes > reservedBytes) reservedBytes = (bytes + 262_143L).coerceAtMost(MAX_BYTES)
                if (tiles > reservedTiles) reservedTiles = (tiles + 15).coerceAtMost(MAX_TILES)
                checkpoint(reservedBytes, reservedTiles)
            }
            if (bytes > MAX_BYTES || tiles > MAX_TILES) {
                exhausted = true
                throw IOException(OFFLINE_MORE)
            }
        }

        @Synchronized fun finish() {
            if (closed) return
            closed = true
            checkpoint(bytes.coerceAtMost(MAX_BYTES), tiles.coerceAtMost(MAX_TILES))
        }
    }

    @Volatile var current: Batch? = null

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = request.url
        if (url.host != "tiles.openfreemap.org" || url.queryParameter("meridian_offline") != "1") {
            return chain.proceed(request)
        }
        val batch = current
        val clean = url.newBuilder().removeAllQueryParameters("meridian_offline").build()
        val source=request.newBuilder().url(clean)
        if(batch==null)return chain.proceed(source.cacheControl(okhttp3.CacheControl.FORCE_CACHE).build())
        batch.charge(0, tile = url.encodedPath.startsWith("/planet/latest/"))
        val response = chain.proceed(source.build())
        val body = response.body ?: return response
        if (response.networkResponse == null) return response
        // Count reads, including streaming and transparently decompressed responses,
        // without loading a second copy of the response in memory.
        return response.newBuilder().body(object : ResponseBody() {
            override fun contentType() = body.contentType()
            override fun contentLength() = body.contentLength()
            private val limited = object : ForwardingSource(body.source()) {
                override fun read(sink: Buffer, byteCount: Long): Long {
                    val n = super.read(sink, byteCount)
                    if (n > 0) batch.charge(n, success = response.isSuccessful)
                    return n
                }
            }.buffer()
            override fun source() = limited
        }).build()
    }
}
