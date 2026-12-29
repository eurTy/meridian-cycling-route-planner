package cn.meridian.pocket

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.CancellationException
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

class OfflinePreparerTest {
    @get:Rule val tmp = TemporaryFolder()
    private val name = "W5_N50.rd5"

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
        return header.array() + entry.array() + payload +
            ByteBuffer.allocate(4).putInt(sum(payload) xor 2).array() + footer.array()
    }

    private fun okResponse(q: Request, body: ByteArray, stamp: String = "v1") =
        Response.Builder().request(q).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .header("ETag", "\"$stamp\"").body(body.toResponseBody()).build()

    @Test fun segmentCrossingReducesTilesVsBoundingBoxOnDiagonalRoute() {
        val start = Place(111.0, 21.0)
        val end = Place(124.0, 34.0)
        val bbox = viewportTiles(start.lon, start.lat, end.lon, end.lat)
        val crossed = requiredTiles(listOf(start, end), bufferKm = 0.0)
        assertEquals(9, bbox.size)
        assertTrue("Expected fewer crossed tiles than bbox, got ${crossed.size} vs ${bbox.size}", crossed.size < bbox.size)
        assertTrue(crossed.contains("E110_N20.rd5"))
        assertTrue(crossed.contains("E115_N25.rd5"))
        assertTrue(crossed.contains("E120_N30.rd5"))
        assertFalse("Should not pull far NW corner", crossed.contains("E110_N30.rd5"))
        assertFalse("Should not pull far SE corner", crossed.contains("E120_N20.rd5"))
    }

    @Test fun twoKmBufferPullsAdjacentTileNearBoundary() {
        // 119.99°E at 27°N is ~1.0 km west of the 120°E seam.
        val nearEdge = listOf(Place(119.99, 27.0))
        val exact = requiredTiles(nearEdge, bufferKm = 0.0)
        val buffered = requiredTiles(nearEdge, bufferKm = 2.0)
        assertEquals(listOf("E115_N25.rd5"), exact)
        assertTrue("2 km buffer should include adjacent east tile", buffered.contains("E120_N25.rd5"))
        assertTrue(buffered.contains("E115_N25.rd5"))
    }

    @Test fun denseRoutesUseUniqueGridNamesInTraversalOrder() {
        val dense = List(150_000) { i -> Place(114.5 + i * .00005, 24.0) }
        assertEquals(listOf("E110_N20.rd5", "E115_N20.rd5", "E120_N20.rd5"), requiredTiles(dense))
        assertEquals(listOf("E120_N20.rd5", "E115_N20.rd5", "E110_N20.rd5"), requiredTiles(dense.asReversed()))
    }

    @Test fun wrappedLongitudesKeepDateLineAndPolarNeighbors() {
        val route = listOf(Place(179.99, 84.99), Place(-179.99, 85.01))
        val names = requiredTiles(route)
        assertEquals(setOf("E175_N80.rd5", "W180_N80.rd5", "E175_N85.rd5", "W180_N85.rd5"), names.toSet())
        assertEquals(4, names.size)
        assertEquals(listOf("W180_S90.rd5"), requiredTiles(listOf(Place(-180.0, -90.0)), 0.0))
        assertEquals(listOf("E175_N85.rd5"), requiredTiles(listOf(Place(179.9, 90.0)), 0.0))
        val world = (-18..17).flatMap { y -> (-36..35).map { x -> Place(x * 5.0 + 1, y * 5.0 + 1) } }
        assertEquals(viewportTiles(-180.0, -90.0, 180.0, 90.0), requiredTiles(world, 0.0))
    }

    @Test fun desktopRelayIsPreferredOverRemote() {
        val bytes = fixture()
        var relayHits = 0
        var remoteHits = 0
        val relayClient = OkHttpClient.Builder().addInterceptor { chain ->
            relayHits++
            val req = chain.request()
            assertEquals("https://192.168.1.10:48443/api/v1/tiles/$name", req.url.toString())
            assertEquals("Bearer secret-tok", req.header("Authorization"))
            okResponse(req, bytes)
        }.build()
        val remoteClient = OkHttpClient.Builder().addInterceptor { chain ->
            remoteHits++
            error("Remote should not be hit when desktop relay succeeds")
        }.build()
        val store = SegmentStore(tmp.root, client = remoteClient, relayClientBuilder = { relayClient })
        val relay = TileRelaySource("192.168.1.10", 48443, "secret-tok", "aa".repeat(32))
        assertEquals(bytes.size.toLong(), store.download(name, { true }, relay = { relay }))
        assertEquals(1, relayHits)
        assertEquals(0, remoteHits)
        assertArrayEquals(bytes, File(tmp.root, "segments4/$name").readBytes())
    }

    @Test fun desktopTransferIsIndependentOfMeteringAndDoesNotLeakToRemote() {
        assertEquals(OfflineSource.NONE, offlineSource(false, true, false))
        assertEquals(OfflineSource.NONE, offlineSource(true, false, false))
        assertEquals(OfflineSource.NETWORK, offlineSource(true, true, true))
        assertEquals(OfflineSource.DESKTOP_ONLY, offlineSource(false, true, true))
        assertEquals(OfflineSource.DESKTOP_ONLY, offlineSource(false, false, true))
        assertEquals(OfflineSource.DESKTOP_ONLY, offlineSource(true, false, true))
        val bytes = fixture()
        var relayHits = 0
        val relayClient = OkHttpClient.Builder().addInterceptor { chain ->
            if (++relayHits == 1) throw IOException("disconnected")
            okResponse(chain.request(), bytes)
        }.build()
        val remoteClient = OkHttpClient.Builder().addInterceptor { throw AssertionError("public request") }.build()
        val store = SegmentStore(tmp.root, client = remoteClient, relayClientBuilder = { relayClient })
        val relay = TileRelaySource("192.168.1.10", 48443, "secret-tok", "aa".repeat(32))
        assertThrows(IllegalStateException::class.java) {
            store.download(name, { true }, relay = { null }, relayOnly = true)
        }
        assertThrows(IllegalStateException::class.java) {
            store.download(name, { true }, relay = { relay }, relayOnly = true)
        }
        assertEquals(bytes.size.toLong(), store.download(name, { true }, relay = { relay }, relayOnly = true))
        assertEquals(2, relayHits)
    }

    @Test fun relayFailureFallsBackSilentlyToRemote() {
        val bytes = fixture()
        var relayHits = 0
        var remoteHits = 0
        val relayClient = OkHttpClient.Builder().addInterceptor {
            relayHits++
            throw IOException("relay unreachable")
        }.build()
        val remoteClient = OkHttpClient.Builder().addInterceptor { chain ->
            remoteHits++
            val req = chain.request()
            assertEquals("https://brouter.de/brouter/segments4/$name", req.url.toString())
            assertNull(req.header("Authorization"))
            okResponse(req, bytes)
        }.build()
        val store = SegmentStore(tmp.root, client = remoteClient, relayClientBuilder = { relayClient })
        val relay = TileRelaySource("192.168.1.10", 48443, "secret-tok", "aa".repeat(32))
        assertEquals(bytes.size.toLong(), store.download(name, { true }, relay = { relay }))
        assertEquals(1, relayHits)
        assertEquals(1, remoteHits)
    }

    @Test fun cancellationStopsBeforeRemoteFallback() {
        var remoteHits = 0
        val storeRef = arrayOfNulls<SegmentStore>(1)
        val relayClient = OkHttpClient.Builder().addInterceptor {
            storeRef[0]!!.cancel()
            throw IOException("cancelled")
        }.build()
        val remoteClient = OkHttpClient.Builder().addInterceptor {
            remoteHits++
            error("Must not fall back after cancellation")
        }.build()
        val store = SegmentStore(tmp.root, client = remoteClient, relayClientBuilder = { relayClient })
        storeRef[0] = store
        val relay = TileRelaySource("192.168.1.10", 48443, "secret-tok", "aa".repeat(32))
        assertThrows(CancellationException::class.java) {
            store.download(name, { true }, relay = { relay })
        }
        assertEquals(0, remoteHits)
    }

    @Test fun freeSpaceGuardEnforcesOnePointFiveMultiplier() {
        assertTrue(hasEnoughFreeSpace(usableBytes = 1500L, requiredBytes = 1000L))
        assertFalse(hasEnoughFreeSpace(usableBytes = 1499L, requiredBytes = 1000L))
        assertTrue(hasEnoughFreeSpace(usableBytes = 0L, requiredBytes = 0L))
    }

    @Test fun lruEvictionProtectsCurrentAndTopThreeRoutes() {
        val mb = 1024L * 1024L
        val regions = listOf(
            OfflineRegionMeta("current", 120 * mb, 100L),
            OfflineRegionMeta("book1", 80 * mb, 200L),
            OfflineRegionMeta("book2", 80 * mb, 300L),
            OfflineRegionMeta("book3", 80 * mb, 400L),
            OfflineRegionMeta("old1", 90 * mb, 500L),
            OfflineRegionMeta("old2", 90 * mb, 600L)
        )
        // Total = 540 MB, limit = 300 MB -> must evict old1 & old2, never current/book1/book2/book3.
        val evicted = selectOfflineRegionsToEvict(
            regions = regions,
            limitBytes = 300 * mb,
            protectedKeys = setOf("current", "book1", "book2", "book3")
        )
        assertEquals(listOf("old1", "old2"), evicted)
    }

    @Test fun offlinePolygonIsClosedRingForTwoAndMultiPointRoutes() {
        val pairRing = buildOfflinePolygonCoords(listOf(Place(121.40, 31.20), Place(121.55, 31.30)))
        assertTrue("Expected >= 5 vertices", pairRing.size >= 5)
        assertEquals(pairRing.first(), pairRing.last())

        val multi = listOf(Place(121.40, 31.20), Place(121.45, 31.24), Place(121.52, 31.22), Place(121.58, 31.30))
        val multiRing = buildOfflinePolygonCoords(multi, bufferKm = 1.5)
        assertTrue("Expected >= 5 vertices", multiRing.size >= 5)
        assertEquals(multiRing.first(), multiRing.last())
        assertTrue(multiRing.all { (lon, lat) -> lon in -180.0..180.0 && lat in -85.0..85.0 })
        assertTrue(buildOfflinePolygonCoords(emptyList()).isEmpty())
    }

    @Test fun unifiedOfflineStateAndCopyAreConsistentAndJargonFree() {
        val roads=OfflinePart("路网", 500, 1000)
        val map=OfflinePart("底图", count=2, expected=10)
        val preparing=offlineSnapshot("rt_1", roads, map, OfflineStateKind.PREPARING)
        assertEquals(OfflineStateKind.PREPARING, preparing.kind)
        assertEquals(50, preparing.progressPct)
        assertEquals("准备离线 50%", OfflineCopy.label(preparing))
        assertEquals("准备离线 20%", offlineSnapshot("rt_1",roads.copy(complete=true),map,OfflineStateKind.PREPARING).caption)
        val ready=offlineSnapshot("rt_1",roads.copy(complete=true),map.copy(complete=true),OfflineStateKind.PREPARING)
        assertEquals(OfflineStateKind.READY, ready.kind)
        assertEquals("✓ 离线可用", OfflineCopy.label(ready))

        val banned = listOf(
            ".meridian", ".rd5", "RD5", "WGS-84", "GCJ-02", "证书", "指纹", "SHA",
            "重算", "BRouter", "走廊", "瓦片", "IP", "端口", "token", "mDNS", "HTTP",
            "Exception", "failed", "路书", "MiB"
        )
        val uiCopyTexts = listOf(
            OfflineCopy.READY,
            OfflineCopy.NEEDS_WIFI,
            OfflineCopy.DEGRADED,
            OfflineCopy.LOW_SPACE,
            OfflineCopy.SWITCHED_OFFLINE_MAP,
            OfflineCopy.label(preparing)
        )
        for (text in uiCopyTexts) {
            for (word in banned) {
                assertFalse("Banned word '$word' leaked in '$text'", text.contains(word))
            }
        }

        // Source-level audit of M3 UI screens.
        val root = File("src/main/java/cn/meridian/pocket")
        val auditedFiles = listOf(
            "screens/RouteDrawer.kt",
            "screens/RouteDrawerParts.kt",
            "screens/SettingsSheet.kt",
            "screens/ExportSheet.kt",
            "screens/RidesSheet.kt",
            "WaypointSheets.kt",
            "OfflinePreparer.kt",
            "OfflineModels.kt",
            "PortableReader.kt",
            "UI.kt"
        )
        val stringLiteral = Regex("\"((?:\\\\.|[^\"\\\\])*)\"")
        for (rel in auditedFiles) {
            val file = File(root, rel)
            assertTrue("Missing file $rel", file.isFile)
            file.readLines().forEachIndexed { idx, raw ->
                val line = raw.trim()
                if (line.startsWith("//") || line.startsWith("*") || line.startsWith("import ") ||
                    line.startsWith("Log.") || line.contains("MessageDigest.getInstance")
                ) return@forEachIndexed
                for (m in stringLiteral.findAll(line)) {
                    val lit = m.groupValues[1].replace(Regex("""\$\{[^}]*\}|\$[A-Za-z_]\w*"""), "")
                    for (word in banned) {
                        assertFalse(
                            "Banned UI word '$word' found in $rel:${idx + 1}: \"$lit\"",
                            lit.contains(word)
                        )
                    }
                }
            }
        }
    }
}
