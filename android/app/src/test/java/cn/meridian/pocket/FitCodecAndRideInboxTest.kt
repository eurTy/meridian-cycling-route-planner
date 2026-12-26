package cn.meridian.pocket

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FitCodecAndRideInboxTest {
    @get:Rule val tmp = TemporaryFolder()

    private class MemoryRideStore : RideLocalStore {
        private val map = LinkedHashMap<String, MeridianDb.RideRow>()
        override fun listActive() = map.values.filter { it.deletedAtMs == null }.toList()
        override fun listAll() = map.values.toList()
        override fun upsert(row: MeridianDb.RideRow) { map[row.id] = row }
        override fun setSyncState(id: String, state: String) { map[id]?.syncState = state }
        override fun clearRawPath(id: String) { map[id]?.rawPath = "" }
        override fun softDelete(id: String, nowMs: Long) { map[id]?.deletedAtMs = nowMs }
    }

    /** Builds a real spec-compliant binary FIT file with record + session + developer fields + compressed timestamp. */
    private fun buildSampleFit(
        baseUnixS: Long,
        latDeg: Double = 31.23,
        lonDeg: Double = 121.47,
        points: Int = 5,
        stepS: Long = 60L,
        includeDevField: Boolean = true,
        includeInvalidCoord: Boolean = true,
        includeCompressedTs: Boolean = true
    ): ByteArray {
        val data = ByteArrayOutputStream()
        fun u16(v: Int) { data.write(v and 0xFF); data.write((v shr 8) and 0xFF) }
        fun s32(v: Int) {
            val b = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()
            data.write(b)
        }
        fun u32(v: Long) = s32(v.toInt())

        // Record definition (local 0, global 20), optional 1 developer field (4 bytes)
        data.write(if (includeDevField) 0x60 else 0x40) // def | dev flag
        data.write(0) // reserved
        data.write(0) // little endian
        u16(20) // record mesg
        data.write(5) // 5 standard fields
        data.write(253); data.write(4); data.write(0x86) // timestamp
        data.write(0); data.write(4); data.write(0x85)   // position_lat
        data.write(1); data.write(4); data.write(0x85)   // position_long
        data.write(2); data.write(2); data.write(0x84)   // altitude (uint16, scale 5, offset 500)
        data.write(99); data.write(2); data.write(0x84)  // unknown field to skip
        if (includeDevField) {
            data.write(1) // 1 dev field
            data.write(0); data.write(4); data.write(0) // 4-byte dev field
        }

        val baseFitS = baseUnixS - FitCodec.FIT_EPOCH_UNIX_OFFSET_S
        for (i in 0 until points) {
            val ts = baseFitS + i * stepS
            data.write(0x00) // normal data header local 0
            u32(ts)
            s32(((latDeg + i * 0.002) / FitCodec.SEMICIRCLE_TO_DEG).toInt())
            s32(((lonDeg + i * 0.002) / FitCodec.SEMICIRCLE_TO_DEG).toInt())
            u16((500 + 10 + i * 2) * 5) // altitude 10, 12, 14... m
            u16(1234) // unknown
            if (includeDevField) u32(0x11223344L)
        }

        if (includeInvalidCoord) {
            data.write(0x00)
            u32(baseFitS + points * stepS)
            s32(0x7FFF_FFFF) // invalid lat
            s32(0x7FFF_FFFF) // invalid lon
            u16(0xFFFF)
            u16(0)
            if (includeDevField) u32(0)
        }

        if (includeCompressedTs) {
            val lastTs = baseFitS + (points - 1) * stepS
            val nextLow5 = ((lastTs + 10) and 0x1FL).toInt()
            data.write(0x80 or nextLow5) // compressed ts header for local 0
            u32(0xFFFF_FFFFL) // ignored; inherits compressed ts
            s32(((latDeg + points * 0.002) / FitCodec.SEMICIRCLE_TO_DEG).toInt())
            s32(((lonDeg + points * 0.002) / FitCodec.SEMICIRCLE_TO_DEG).toInt())
            u16((500 + 25) * 5)
            u16(0)
            if (includeDevField) u32(0)
        }

        // Session definition (local 1, global 18)
        data.write(0x41)
        data.write(0); data.write(0)
        u16(18)
        data.write(3)
        data.write(2); data.write(4); data.write(0x86) // start_time
        data.write(7); data.write(4); data.write(0x86) // total_elapsed_time (ms)
        data.write(9); data.write(4); data.write(0x86) // total_distance (cm)

        data.write(0x01)
        u32(baseFitS)
        u32((points - 1) * stepS * 1000L)
        u32(150_000L) // 1500 m

        val body = data.toByteArray()
        val header = ByteBuffer.allocate(14).order(ByteOrder.LITTLE_ENDIAN)
        header.put(14.toByte()) // header size
        header.put(0x20.toByte()) // protocol
        header.putShort(2100.toShort()) // profile
        header.putInt(body.size)
        header.put(".FIT".toByteArray(Charsets.US_ASCII))
        header.putShort(0) // crc placeholder
        return header.array() + body + byteArrayOf(0, 0)
    }

    @Test fun fitCodecDecodesEpochSemicirclesAndSkipsDevAndInvalidFields() {
        val baseUnixS = Instant.parse("2026-12-20T01:00:00Z").epochSecond
        val bytes = buildSampleFit(baseUnixS)
        assertTrue(FitCodec.isFitBytes(bytes))

        val decoded = FitCodec.decode(bytes)
        // 5 normal + 1 invalid skipped + 1 compressed-ts = 6 valid records
        assertEquals(6, decoded.records.size)
        assertEquals(baseUnixS * 1000L, decoded.records.first().timeMs)
        assertEquals(31.23, decoded.records.first().lat!!, 1e-4)
        assertEquals(121.47, decoded.records.first().lon!!, 1e-4)
        assertEquals(10.0, decoded.records.first().altitudeM!!, 0.25)
        assertEquals(25.0, decoded.records.last().altitudeM!!, 0.25)
        assertTrue(decoded.records.last().timeMs!! > decoded.records[4].timeMs!!)

        assertNotNull(decoded.session)
        assertEquals(baseUnixS * 1000L, decoded.session!!.startTimeMs)
        assertEquals(1500.0, decoded.session!!.distanceM!!, 0.1)
    }

    @Test fun gpxAndTcxAutoClassifyRideVsRouteAndKeepNullElevation() {
        val rideGpx = """<?xml version="1.0" encoding="UTF-8"?>
<gpx version="1.1"><trk><trkseg>
  <trkpt lat="31.2300" lon="121.4700"><time>2026-12-20T01:00:00Z</time></trkpt>
  <trkpt lat="31.2350" lon="121.4750"><time>2026-12-20T01:02:00Z</time></trkpt>
  <trkpt lat="31.2400" lon="121.4800"><time>2026-12-20T01:04:00Z</time></trkpt>
</trkseg></trk></gpx>"""
        val routeGpx = """<?xml version="1.0" encoding="UTF-8"?>
<gpx version="1.1"><trk><trkseg>
  <trkpt lat="31.2300" lon="121.4700"><ele>12</ele></trkpt>
  <trkpt lat="31.2350" lon="121.4750"><ele>18</ele></trkpt>
</trkseg></trk></gpx>"""
        val rideTcx = """<?xml version="1.0" encoding="UTF-8"?>
<TrainingCenterDatabase><Activities><Activity><Lap><Track>
  <Trackpoint><Time>2026-12-21T02:00:00Z</Time><Position><LatitudeDegrees>31.20</LatitudeDegrees><LongitudeDegrees>121.44</LongitudeDegrees></Position><AltitudeMeters>10</AltitudeMeters></Trackpoint>
  <Trackpoint><Time>2026-12-21T02:03:00Z</Time><Position><LatitudeDegrees>31.21</LatitudeDegrees><LongitudeDegrees>121.45</LongitudeDegrees></Position><AltitudeMeters>20</AltitudeMeters></Trackpoint>
</Track></Lap></Activity></Activities></TrainingCenterDatabase>"""

        val r1 = TrackParser.parseXmlBytes(rideGpx.toByteArray(), ExternalTrackFormat.GPX)
        assertTrue(r1.isRideHistory)
        assertNull("Missing elevation must stay null", r1.ascentM)
        assertEquals(240, r1.durationS)
        assertTrue(r1.distanceM > 1000.0)
        assertTrue(TrackParser.decodePolyline6(r1.previewPolyline).size == 3)

        val r2 = TrackParser.parseXmlBytes(routeGpx.toByteArray(), ExternalTrackFormat.GPX)
        assertFalse("Timestamp-less GPX must classify as route", r2.isRideHistory)
        assertEquals(6.0, r2.ascentM!!, 0.1)

        val r3 = TrackParser.parseXmlBytes(rideTcx.toByteArray(), ExternalTrackFormat.TCX)
        assertTrue(r3.isRideHistory)
        assertEquals("tcx", r3.sourceFormat)
        assertEquals(180, r3.durationS)
        assertEquals(10.0, r3.ascentM!!, 0.1)
    }

    @Test fun rideInboxEnforcesTwoLayerDedupAndOneWaySyncAnd30DayPrune() {
        val store = MemoryRideStore()
        val ridesDir = File(tmp.root, "rides")
        val inbox = RideInbox(
            ridesDir = ridesDir,
            store = store,
            clientBuilder = {
                OkHttpClient.Builder().addInterceptor { chain ->
                    val req = chain.request()
                    val code = 200
                    val body = when {
                        req.url.encodedPath == "/api/v1/rides/index" ->
                            """{"rides":[{"id":"desk-old","rawSha256":"deadbeef","deleted":true}]}"""
                        req.method == "PUT" -> {
                            assertNotNull(req.header("X-Meridian-Format"))
                            assertEquals(64, req.header("X-Meridian-Sha256")?.length)
                            """{"ok":true,"duplicate":false}"""
                        }
                        else -> "{}"
                    }
                    Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("OK")
                        .body(body.toResponseBody()).build()
                }.build()
            }
        )

        val now = System.currentTimeMillis()
        val baseTime = Instant.parse("2026-12-20T01:00:00Z").epochSecond
        val fitBytes = buildSampleFit(baseTime, points = 4, stepS = 60L, includeCompressedTs = false)
        val first = inbox.ingestBytes(fitBytes, "morning.fit", nowMs = now)
        assertTrue(first is RideImportOutcome.Imported)

        // Layer 1 dedup: identical raw bytes
        val dupSha = inbox.ingestBytes(fitBytes, "copy.fit", nowMs = now + 1_000L)
        assertTrue(dupSha is RideImportOutcome.Duplicate)

        // Layer 2 dedup: same startTime (±5s), duration (±5s), distance (±1%) in a different format (GPX)
        val sameRideGpx = """<?xml version="1.0" encoding="UTF-8"?>
<gpx version="1.1"><trk><trkseg>
  <trkpt lat="31.2300" lon="121.4700"><time>2026-12-20T01:00:02Z</time></trkpt>
  <trkpt lat="31.2320" lon="121.4720"><time>2026-12-20T01:01:02Z</time></trkpt>
  <trkpt lat="31.2340" lon="121.4740"><time>2026-12-20T01:02:02Z</time></trkpt>
  <trkpt lat="31.2360" lon="121.4760"><time>2026-12-20T01:03:02Z</time></trkpt>
</trkseg></trk></gpx>""".toByteArray()
        val dupFp = inbox.ingestBytes(sameRideGpx, "same.gpx", nowMs = now + 2_000L)
        assertTrue("Cross-format fingerprint duplicate must be rejected", dupFp is RideImportOutcome.Duplicate)

        // One-way sync: desktop deleted entries must NEVER delete mobile rides
        val syncRes = inbox.syncPendingToDesktop("127.0.0.1", 48443, "tok", "aa".repeat(32))
        assertEquals(1, syncRes.uploaded)
        assertEquals(1, store.listActive().size)
        assertEquals("synced", store.listActive().first().syncState)
        val rawPath = store.listActive().first().rawPath
        assertTrue(File(rawPath).isFile)

        // Before 30 days -> keep raw file
        assertEquals(0, inbox.pruneOldSyncedRawFiles(nowMs = now + 10L * 24 * 60 * 60 * 1000))
        assertTrue(File(rawPath).isFile)

        // After 30 days -> delete raw file, preserve summary & previewPolyline
        assertEquals(1, inbox.pruneOldSyncedRawFiles(nowMs = now + 31L * 24 * 60 * 60 * 1000))
        assertFalse(File(rawPath).exists())
        assertEquals("", store.listActive().first().rawPath)
        assertTrue(store.listActive().first().previewPolyline.isNotEmpty())
    }
}
