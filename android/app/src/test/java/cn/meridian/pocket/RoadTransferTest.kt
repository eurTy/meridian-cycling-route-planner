package cn.meridian.pocket

import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.CRC32
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RoadTransferTest {
    @get:Rule val tmp = TemporaryFolder()
    private val name = "E115_N25.rd5"
    private val folder get() = File(tmp.root, "segments4")
    private val dest get() = File(folder, name)
    private val relay = TileRelaySource("192.168.1.10", 48443, "private-key", "aa".repeat(32))

    private fun client(reply: (Request) -> Response) =
        OkHttpClient.Builder().addInterceptor { reply(it.request()) }.build()

    private fun reply(request: Request, bytes: ByteArray, code: Int = 200, size: Long = bytes.size.toLong(), tag: String = "abc") =
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("internal")
            .header("ETag", "\"" + tag + "\"").body(Buffer().write(bytes).asResponseBody(contentLength = size))
            .build()

    private fun fixture(): ByteArray {
        fun sum(a: ByteArray) = CRC32().apply { update(a) }.value.toInt().inv()
        val payload = ByteArray(128) { it.toByte() }
        val cells = ByteBuffer.allocate(4096)
        val end = cells.capacity() + payload.size + 4
        repeat(1024) { cells.putInt(end) }
        val header = ByteBuffer.allocate(200)
        repeat(25) { header.putLong(200L + end) }
        header.putShort(0, 11)
        val footer = ByteBuffer.allocate(113).putInt(8, sum(header.array()) xor 2).putInt(12, sum(cells.array()))
        return header.array() + cells.array() + payload + ByteBuffer.allocate(4).putInt(sum(payload) xor 2).array() + footer.array()
    }

    @Test fun parallelTotalsAndRatesIgnoreExistingPrefixesAndLateCallbacks() {
        val progress = RoadTransferProgress(2)
        assertEquals(-1L, progress.update(0, 600, 1000, 0)!!.total)
        val start = progress.update(1, 200, 400, 0)!!
        assertEquals(800L, start.received)
        assertEquals(1400L, start.total)
        assertEquals(57, start.percent)
        assertEquals(0L, start.bytesPerSec)
        progress.update(1, 400, 400, 250)
        val next = progress.update(0, 800, 1000, 500)!!
        assertEquals(1200L, next.received)
        assertEquals(800L, next.bytesPerSec)
        val verified = progress.update(1, 400, 400, 501, verified = true)!!
        assertEquals(0, verified.activeIndex)
        assertEquals(1, verified.completed)
        assertNull(progress.update(1, 0, -1, 800))
        val end = progress.update(0, 1000, 1000, 1000, verified = true)!!
        assertEquals(1400L, end.received)
        assertEquals(99, end.percent)
        assertEquals(0L, end.bytesPerSec)
    }

    @Test fun unknownLengthShowsBytesUntilVerifiedAndRestartDoesNotDoubleCount() {
        val meter = RoadTransferProgress(2)
        meter.update(0, 0, -1, 0)
        val first = meter.update(0, 45, -1, 1)!!
        assertEquals(45L, first.received)
        assertEquals(-1L, first.total)
        meter.update(1, 20, 100, 100)
        val complete = meter.update(0, 100, -1, 200, true)!!
        assertEquals(120L, complete.received)
        assertEquals(200L, complete.total)
        val restarted = meter.update(1, 0, 100, 300)!!
        assertEquals(100L, restarted.received)
        assertEquals(complete.percent, restarted.percent)
        assertEquals(200L, meter.update(1, 100, 100, 600, true)!!.received)
    }

    @Test fun truncatedBodyRetriesFromDiskAndVerifiedCacheSkipsNetworkUnlessRefreshed() {
        val data = fixture()
        var hits = 0
        val store = SegmentStore(tmp.root, client { request ->
            when (++hits) {
                1 -> reply(request, data.copyOf(512), size = data.size.toLong())
                2 -> {
                    assertEquals("bytes=512-", request.header("Range"))
                    assertEquals("\"abc\"", request.header("If-Range"))
                    reply(request, data.copyOfRange(512, data.size), 206).newBuilder()
                        .header("Content-Range", "bytes 512-${data.lastIndex}/${data.size}").build()
                }
                else -> reply(request, data)
            }
        })
        assertEquals(data.size.toLong(), store.download(name, { true }))
        assertArrayEquals(data, dest.readBytes())
        assertEquals(data.size.toLong(), store.download(name, { true }))
        assertEquals(2, hits)
        store.download(name, { true }, refresh = true)
        assertEquals(3, hits)
        assertEquals(listOf(name), folder.list()?.toList())
    }

    @Test fun freshResponseAfterChangedValidatorIsNeverAppended() {
        val data = fixture()
        folder.mkdirs()
        File(dest.path + ".part").writeBytes(data.copyOf(256))
        File(dest.path + ".validator").writeText("\"old\"")
        var hits = 0
        val store = SegmentStore(tmp.root, client { request ->
            if (++hits == 1) {
                assertEquals("bytes=256-", request.header("Range"))
                reply(request, data, 206)
            } else {
                assertNull(request.header("Range"))
                assertNull(request.header("If-Range"))
                reply(request, data, size = -1L)
            }
        })
        val samples = mutableListOf<Pair<Long, Long>>()
        store.download(name, { true }) { received, size -> samples.add(received to size) }
        assertEquals(data.size.toLong() to -1L, samples.last())
        assertArrayEquals(data, dest.readBytes())
        assertEquals(2, hits)
    }

    @Test fun cancelledFinalVerificationResumesWithoutRetransmittingOrTrustingPartialBytes() {
        val bytes = fixture()
        var hits = 0
        val store = SegmentStore(tmp.root, client { request ->
            if (++hits == 1) reply(request, bytes)
            else {
                assertEquals("bytes=${bytes.size}-", request.header("Range"))
                reply(request, byteArrayOf(), 416).newBuilder()
                    .header("Content-Range", "bytes */${bytes.size}").build()
            }
        })
        assertThrows(CancellationException::class.java) {
            store.download(name, { true }) { seen, total -> if (seen == total) store.cancel() }
        }
        assertFalse(dest.exists())
        assertEquals(bytes.size.toLong(), store.download(name, { true }))
        assertEquals(2, hits)
        assertArrayEquals(bytes, dest.readBytes())
    }

    @Test fun aFreshStoreVerifiesAnExistingFileAndRefetchesAChangedFile() {
        val bytes = fixture()
        folder.mkdirs()
        dest.writeBytes(bytes)
        var hits = 0
        val store = SegmentStore(tmp.root, client { request -> hits++; reply(request, bytes) })
        assertEquals(bytes.size.toLong(), store.download(name, { true }))
        assertEquals(0, hits)
        dest.writeBytes(ByteArray(bytes.size))
        assertTrue(dest.setLastModified(1_000_000L))
        assertFalse(store.has(name))
        store.download(name, { true })
        assertEquals(1, hits)
        assertArrayEquals(bytes, dest.readBytes())
    }

    @Test fun parallelRequestsForTheSameTileOnlyTransferOnce() {
        val bytes = fixture()
        val hits = AtomicInteger()
        val store = SegmentStore(tmp.root, client { request -> hits.incrementAndGet(); reply(request, bytes) })
        val pool = Executors.newFixedThreadPool(2)
        val start = CountDownLatch(1)
        try {
            val downloads = List(2) {
                pool.submit<Long> { start.await(); store.download(name, { true }) }
            }
            start.countDown()
            downloads.forEach { assertEquals(bytes.size.toLong(), it.get(4, TimeUnit.SECONDS)) }
            assertEquals(1, hits.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun relayValidatorAndCredentialsStayOutOfPublicFallback() {
        val data = fixture()
        val public = client { request ->
            assertNull(request.header("Authorization"))
            assertNull(request.header("If-Range"))
            assertNull(request.header("Range"))
            reply(request, data)
        }
        var hits = 0
        val desktop = client { request ->
            assertEquals("Bearer " + relay.authToken, request.header("Authorization"))
            if (++hits == 1) reply(request, data.copyOf(512), tag = "desktop")
            else {
                assertEquals("\"desktop\"", request.header("If-Range"))
                reply(request, byteArrayOf(), 404)
            }
        }
        val store = SegmentStore(tmp.root, public) { desktop }
        assertThrows(CancellationException::class.java) {
            store.download(name, { true }, relay = { relay }) { bytes, _ -> if (bytes > 0) store.cancel() }
        }
        assertFalse(File(dest.path + ".validator").readText().contains(relay.authToken))
        store.download(name, { true }, relay = { relay })
        assertEquals(2, hits)
        assertArrayEquals(data, dest.readBytes())
    }

    @Test fun retryPolicyIsBoundedAndDoesNotRetryPermanentOrLocalErrors() {
        val temporary = RoadResponseFailure(503, null)
        val first = roadRetryDelayMs(temporary, 0, false)!!
        val second = roadRetryDelayMs(temporary, 1, false)!!
        assertTrue(first > 0 && second > first)
        assertNull(roadRetryDelayMs(temporary, 2, false))
        assertEquals(2000L, roadRetryDelayMs(RoadResponseFailure(429, "2"), 0, false))
        assertNull(roadRetryDelayMs(RoadResponseFailure(429, "30"), 0, false))
        assertNotNull(roadRetryDelayMs(RoadNetworkFailure(SocketTimeoutException()), 0, true))
        for (error in listOf(RoadResponseFailure(403, null), RoadResponseFailure(404, null),
            RoadNetworkFailure(SSLHandshakeException("private")), LowStorageException("private"), IOException("private"))) {
            assertNull(roadRetryDelayMs(error, 0, false))
            assertFalse(roadFailureMessage(error).contains("private"))
        }
        assertTrue(roadFailureMessage(RoadRelayFailure(RoadResponseFailure(401, null))).contains("配对"))
        assertFalse(roadFailureMessage(IllegalArgumentException("失败，地址和密钥 private")).contains("private"))
    }

    @Test fun certificateAndPeerChecksTakePriorityOverDisconnectSignals() {
        for (problem in listOf(
            SSLHandshakeException("Connection reset").apply { initCause(CertificateException("private")) },
            SSLHandshakeException("private").apply { initCause(CertPathValidatorException("private")) },
            SSLPeerUnverifiedException("private").apply { initCause(EOFException()) },
            SSLHandshakeException("certificate verify failed private")
        )) {
            val error = RoadNetworkFailure(problem)
            assertNull(roadRetryDelayMs(error, 0, false))
            assertNull(roadRetryDelayMs(error, 0, true))
            assertEquals("tls_identity", roadFailureReason(error))
            assertTrue(roadFailureMessage(error).contains("验证下载服务"))
            assertTrue(roadFailureMessage(RoadRelayFailure(error)).contains("重新配对"))
            assertFalse(roadFailureMessage(error).contains("private"))
            assertFalse(error.toString().contains("private"))
        }
    }

    @Test fun tlsDisconnectsAndTimeoutsAreRetryableButUnknownHandshakeErrorsAreNot() {
        for (problem in listOf(
            SSLHandshakeException("private").apply { initCause(EOFException("private")) },
            SSLHandshakeException("private").apply { initCause(SocketException("private")) },
            SSLHandshakeException("Connection closed by peer private"),
            SSLHandshakeException("read error ECONNRESET private")
        )) {
            val error = RoadNetworkFailure(IOException("private", problem))
            assertEquals("tls_disconnect", roadFailureReason(error))
            assertNotNull(roadRetryDelayMs(error, 0, false))
            assertNotNull(roadRetryDelayMs(error, 1, true))
            assertNull(roadRetryDelayMs(error, 2, false))
            assertTrue(roadFailureMessage(error).contains("中断"))
            assertFalse(roadFailureMessage(error).contains("private"))
            assertFalse(roadFailureMessage(RoadRelayFailure(error)).contains("配对"))
        }
        val timeout = RoadNetworkFailure(SSLHandshakeException("private").apply { initCause(SocketTimeoutException()) })
        assertEquals("tls_timeout", roadFailureReason(timeout))
        assertNotNull(roadRetryDelayMs(timeout, 0, true))
        val unknown = RoadNetworkFailure(SSLHandshakeException("private"))
        assertEquals("tls_handshake", roadFailureReason(unknown))
        assertNull(roadRetryDelayMs(unknown, 0, false))
        assertFalse(roadFailureMessage(unknown).contains("验证"))
    }

    @Test fun handshakeEofGetsAFreshSecureRequestButInvalidPeerStopsImmediately() {
        var calls = 0
        val bytes = fixture()
        val store = SegmentStore(tmp.root, client { request ->
            assertTrue(request.url.isHttps)
            when (++calls) {
                1 -> throw SSLHandshakeException("private").apply { initCause(EOFException()) }
                2 -> reply(request, bytes)
                else -> throw SSLPeerUnverifiedException("private")
            }
        })
        assertEquals(bytes.size.toLong(), store.download(name, { true }))
        val error = assertThrows(RoadNetworkFailure::class.java) { store.download(name, { true }, refresh = true) }
        assertEquals("tls_identity", roadFailureReason(error))
        assertEquals(3, calls)
        assertArrayEquals(bytes, dest.readBytes())
    }

    @Test fun cancellationDuringTransientFailureDoesNotRetryOrPublish() {
        val pool = Executors.newSingleThreadExecutor()
        val called = CountDownLatch(1)
        val hits = AtomicInteger()
        val store = SegmentStore(tmp.root, client { request ->
            hits.incrementAndGet()
            called.countDown()
            reply(request, byteArrayOf(), 503)
        })
        try {
            val stopped = pool.submit<Boolean> {
                runCatching { store.download(name, { true }) }.exceptionOrNull() is CancellationException
            }
            assertTrue(called.await(3, TimeUnit.SECONDS))
            store.cancel()
            assertTrue(stopped.get(3, TimeUnit.SECONDS))
            assertEquals(1, hits.get())
            assertFalse(dest.exists())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun unknownLengthCannotReplaceProtectedFilesBeyondBudget() {
        val bytes = fixture()
        val other = "E120_N25.rd5"
        val store = SegmentStore(tmp.root, client { reply(it, bytes, size = -1) })
        store.importTile(other, bytes.inputStream())
        store.setLimitBytesForTest(bytes.size.toLong() + 1)
        assertThrows(LowStorageException::class.java) { store.download(name, { true }, protectedTiles = setOf(other)) }
        assertTrue(store.has(other))
        assertFalse(dest.exists())
    }
}
