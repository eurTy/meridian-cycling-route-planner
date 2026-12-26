package cn.meridian.pocket

import btools.mapaccess.PhysicalFile
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SegmentsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val name = "W5_N50.rd5"
    private val folder get() = File(tmp.root, "segments4")
    private val dest get() = File(folder, name)
    private fun store(reply: (Request) -> Response) = SegmentStore(tmp.root,
        OkHttpClient.Builder().addInterceptor { reply(it.request()) }.build())

    private fun response(q: Request, body: ByteArray, code: Int = 200, stamp: String = "abc", range: String? = null) =
        Response.Builder().request(q).protocol(Protocol.HTTP_1_1).code(code).message("test")
            .header("ETag", "\"$stamp\"").body(body.toResponseBody())
            .apply { if (range != null) header("Content-Range", range) }.build()

    private fun fixture(divisor: Int = 32, tail: Int = 113): ByteArray {
        fun sum(a: ByteArray) = CRC32().apply { update(a) }.value.toInt().inv()
        val payload = ByteArray(256) { it.toByte() }
        val entry = ByteBuffer.allocate(4 * divisor * divisor)
        val end = entry.capacity() + payload.size + 4
        repeat(divisor * divisor) { entry.putInt(end) }
        val header = ByteBuffer.allocate(200)
        repeat(25) { header.putLong(200L + end) }
        header.putShort(0, 11)
        val footer = ByteBuffer.allocate(tail)
        if (tail > 0) {
            footer.putInt(8, sum(header.array()) xor if (divisor == 32) 2 else 0)
            footer.putInt(12, sum(entry.array()))
        }
        return header.array() + entry.array() + payload + ByteBuffer.allocate(4).putInt(sum(payload) xor 2).array() + footer.array()
    }

    @Test fun coversEntireBoundsInBothHemispheres() {
        assertEquals(setOf("W5_S5.rd5","E0_N0.rd5"),
            requiredTiles(listOf(Place(-.01, -.01), Place(0.0, 0.0)), bufferKm = 0.0).toSet())
        assertEquals(setOf("W5_S5.rd5","E0_S5.rd5","W5_N0.rd5","E0_N0.rd5"),
            requiredTiles(listOf(Place(-.01, -.01), Place(0.0, 0.0)), bufferKm = 2.0).toSet())
        assertEquals(setOf("E110_N20.rd5","E115_N20.rd5","E120_N20.rd5"),
            requiredTiles(listOf(Place(111.9, 21.0), Place(120.2, 24.5)), bufferKm = 0.0).toSet())
        assertEquals(listOf("E175_N10.rd5","W180_N10.rd5"), viewportTiles(179.2, 10.0, -179.0, 11.0))
        assertEquals(setOf("E175_N10.rd5","W180_N10.rd5"),
            requiredTiles(listOf(Place(-179.8, 10.0), Place(179.7, 11.0)), bufferKm = 0.0).toSet())
        assertEquals(listOf("W180_N85.rd5"), requiredTiles(listOf(Place(180.0,90.0)), bufferKm = 0.0))
        assertTrue(requiredTiles(listOf(Place(180.0,90.0)), bufferKm = 2.0).contains("W180_N85.rd5"))
        assertEquals(72*36, viewportTiles(-180.0,-90.0,180.0,90.0).toSet().size)
        assertTrue(requiredTiles(emptyList()).isEmpty())
    }

    @Test fun canonicalNamesOnly() {
        assertTrue(validTileName("W180_S90.rd5"))
        assertTrue(validTileName("E0_N0.rd5"))
        for (invalid in listOf("W0_N0.rd5","E180_S5.rd5","E0_N90.rd5","E005_N5.rd5","E10_S0.rd5",
            "E1_N5.rd5","../$name","E10_N10.rd5?test","/E15_N10.rd5")) {
            assertFalse(invalid, validTileName(invalid))
        }
    }

    @Test fun validatesAndRetainsRealDesktopTile() {
        val real = File("src/main/assets/segments4/E115_N25.rd5")
        val installed = File(tmp.root, "segments4/" + real.name)
        real.copyTo(installed)
        val mobile = SegmentStore(tmp.root)
        assertEquals(mapOf(real.name to real.length()), mobile.scan())
        assertNull(PhysicalFile.checkFileIntegrity(installed))
        assertTrue(mobile.covers(listOf(Place(115.9, 28.6))))
        assertFalse(mobile.covers(listOf(Place(115.9, 28.6),Place(120.2, 28.5))))
    }

    @Test fun checksAllCrcLevelsAndProtectsOldCopy() {
        val mobile = SegmentStore(tmp.root)
        val data = fixture()
        mobile.importTile(name, data.inputStream())
        for (index in listOf(1, 7, 201, 4300, data.size - 104)) {
            val corrupt = data.copyOf()
            corrupt[index] = (corrupt[index].toInt() xor 1).toByte()
            assertTrue(runCatching { mobile.importTile(name, corrupt.inputStream()) }.isFailure)
            assertArrayEquals(data, dest.readBytes())
        }
        assertTrue(runCatching { mobile.importTile(name, data.copyOf(320).inputStream()) }.isFailure)
        assertArrayEquals(data, dest.readBytes())
        assertEquals(listOf(name), folder.list()?.toList())
    }

    @Test fun acceptsSupportedFooterVariants() {
        val mobile = SegmentStore(tmp.root)
        for ((divisor, tail) in listOf(80 to 0, 80 to 112, 32 to 112, 32 to 113)) {
            val data = fixture(divisor, tail)
            assertEquals(data.size.toLong(), mobile.importTile(name,data.inputStream()))
            assertNull(PhysicalFile.checkFileIntegrity(dest))
            if (tail == 0) assertThrows(IllegalArgumentException::class.java) { verifyRd5(dest, downloaded = true) }
        }
    }

    @Test fun resumableDownloadUsesRangeAndStrongValidator() {
        val bytes = fixture()
        var n = 0
        val mobile = store { q ->
            assertEquals("https://brouter.de/brouter/segments4/$name", q.url.toString())
            assertEquals("identity", q.header("Accept-Encoding"))
            when (++n) {
                1 -> response(q,bytes.copyOf(512))
                else -> {
                    assertEquals("bytes=512-", q.header("Range"))
                    assertEquals("\"abc\"", q.header("If-Range"))
                    response(q, bytes.copyOfRange(512,bytes.size),206,range="bytes 512-${bytes.lastIndex}/${bytes.size}")
                }
            }
        }
        assertThrows(CancellationException::class.java) {
            mobile.download(name, { true }) { received, _ -> if (received > 0) mobile.cancel() }
        }
        assertFalse(dest.exists())
        assertEquals(bytes.size.toLong(), mobile.download(name, { true }))
        assertArrayEquals(bytes, dest.readBytes())
        assertEquals(listOf(name), folder.list()?.toList())
    }

    @Test fun replacesPartialWhenServerChangedAndRefusesWrongOffsets() {
        val data = fixture()
        folder.mkdirs()
        File(dest.path + ".part").writeBytes(ByteArray(228))
        File(dest.path + ".validator").writeText("\"abc\"")
        val wrong = store { q -> response(q,data,206,range="bytes 0-${data.lastIndex}/${data.size}") }
        assertThrows(IllegalArgumentException::class.java) { wrong.download(name, {true}) }
        assertFalse(dest.exists())
        val fixed = store { q -> response(q,data,stamp="new") }
        fixed.download(name, {true})
        assertArrayEquals(data, dest.readBytes())
    }

    @Test fun blockedDownloadDoesNotReachNetworkOrCreatePart() {
        val mobile = store { error("unexpected network") }
        assertThrows(CancellationException::class.java) { mobile.download(name, {false}) }
        assertFalse(folder.exists())
    }

    @Test fun activeSolveProtectsTileFromRemoval() {
        val mobile = SegmentStore(tmp.root)
        mobile.importTile(name, fixture().inputStream())
        val pool = Executors.newSingleThreadExecutor()
        val started = CountDownLatch(1)
        try {
            val task = mobile.withRoads {
                val future = pool.submit<Boolean> { started.countDown(); mobile.remove(name) }
                assertTrue(started.await(3, TimeUnit.SECONDS))
                assertFalse(future.isDone)
                assertTrue(dest.exists())
                future
            }
            assertTrue(task.get(3,TimeUnit.SECONDS))
            assertFalse(dest.exists())
            assertFalse(mobile.has(name))
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun rd5CacheJsonLivesOutsideSegmentsDir() {
        val mobile = SegmentStore(tmp.root)
        mobile.importTile(name, fixture().inputStream())
        assertTrue(File(tmp.root, "rd5-cache.json").isFile)
        assertEquals(listOf(name), folder.list()?.toList())
    }

    @Test fun lruEvictionRemovesOldestAndProtectsActiveTiles() {
        val mobile = SegmentStore(tmp.root)
        val t1 = "E110_N25.rd5"
        val t2 = "E115_N25.rd5"
        val t3 = "E120_N25.rd5"
        val data = fixture()
        mobile.importTile(t1, data.inputStream())
        mobile.importTile(t2, data.inputStream())
        mobile.importTile(t3, data.inputStream())
        // Explicit timestamps: t2 is oldest, t1 is recently touched, t3 is protected.
        mobile.setLastUsedForTest(t1, 3000L)
        mobile.setLastUsedForTest(t3, 1000L)
        mobile.setLastUsedForTest(t2, 500L)
        // Limit fits ~2 tiles, forcing eviction of 1 oldest non-protected tile.
        mobile.setLimitBytesForTest((data.size * 2.1).toLong())
        val removed = mobile.trimToLimit(protectedTiles = setOf(t3), targetRatio = 1.0)
        assertEquals(1, removed)
        assertTrue("Recently touched t1 must stay", mobile.has(t1))
        assertFalse("Oldest t2 must be evicted", mobile.has(t2))
        assertTrue("Protected t3 must stay", mobile.has(t3))
    }

    @Test fun limitMiBPersistsAcrossStoreRestart() {
        val first = SegmentStore(tmp.root)
        assertEquals(1024, first.limitMiB())
        first.setLimitMiB(512)
        assertEquals(512, SegmentStore(tmp.root).limitMiB())
        first.setLimitMiB(2048)
        assertEquals(2048, SegmentStore(tmp.root).limitMiB())
    }

    @Test fun clearAllPreservesProtectedTiles() {
        val mobile = SegmentStore(tmp.root)
        val t1 = "E110_N25.rd5"
        val t2 = "E115_N25.rd5"
        val data = fixture()
        mobile.importTile(t1, data.inputStream())
        mobile.importTile(t2, data.inputStream())
        assertEquals(1, mobile.clearAll(protectedTiles = setOf(t1)))
        assertTrue(mobile.has(t1))
        assertFalse(mobile.has(t2))
    }

    @Test fun wifiPrewarmGateBlocksMeteredDisabledPrivacyAndCompleteCache() {
        val missing = listOf("E115_N25.rd5")
        assertTrue(shouldPrewarmTilesOnWifi(enabled = true, unmeteredWifi = true, canDownload = true, missingTiles = missing))
        assertFalse(shouldPrewarmTilesOnWifi(enabled = true, unmeteredWifi = false, canDownload = true, missingTiles = missing))
        assertFalse(shouldPrewarmTilesOnWifi(enabled = false, unmeteredWifi = true, canDownload = true, missingTiles = missing))
        assertFalse(shouldPrewarmTilesOnWifi(enabled = true, unmeteredWifi = true, canDownload = false, missingTiles = missing))
        assertFalse(shouldPrewarmTilesOnWifi(enabled = true, unmeteredWifi = true, canDownload = true, missingTiles = emptyList()))
    }
}
