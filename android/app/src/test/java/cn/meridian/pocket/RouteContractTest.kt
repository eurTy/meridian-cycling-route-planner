package cn.meridian.pocket

import com.google.gson.JsonObject
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

private fun catalog() = interopJson("route-cases").also {
    assertEquals(1, it["schemaVersion"].integer())
}

class RouteContractTest {
    private val routes = catalog().getAsJsonObject("routes")

    @Test fun g01ToG06RequireBothSourcesAndEveryExchangeInput() {
        assertEquals(mapOf("G01" to "RT-01", "G02" to "RT-02", "G03" to "RT-03",
            "G04" to "RT-05", "G05" to "RT-04", "G06" to "RT-07"),
            routes.entrySet().associate { it.key to it.value.asJsonObject.str("rt") })
        for (id in listOf("G02", "G03")) assertEquals("G01", routes.getAsJsonObject(id).str("reference"))
        val transfer = routes.getAsJsonObject("G01").str("plan")
        val matrix = routes.getAsJsonObject("G06").str("matrix")
        assertEquals("transfer-water.json", transfer)
        assertEquals("g06-two-metre-joins.json", matrix)
        val link = interopJson(transfer.removeSuffix(".json")).list("legs")[1].asJsonObject
        assertEquals("transfer", link.str("mode"))
        assertEquals(0, link.list("coordinates").size())
        assertEquals(0, link["distanceM"].integer())
        assertEquals(listOf(2, 3, 6, 11), interopJson(matrix.removeSuffix(".json")).list("cases")
            .map { it.asJsonObject["legs"].integer() })
    }

    @Test fun g02AndG05DistinguishMetadataTimeFromIncreasingPointTimes() {
        fun scan(id: String) = TrackParser.parseXmlBytes(
            interopFixture(routes.getAsJsonObject(id).str("gpx")).readBytes(), ExternalTrackFormat.GPX)
        val route = scan("G02")
        assertFalse(route.isRideHistory)
        assertEquals(5, route.pointCount)
        assertEquals(2000.0, route.distanceM, 0.05)
        val history = scan("G05")
        val expected = routes.getAsJsonObject("G05").getAsJsonObject("expected")
        assertTrue(history.isRideHistory)
        assertEquals(expected["points"].integer(), history.pointCount)
        assertEquals(Instant.parse(expected.str("start")).toEpochMilli(), history.startTimeMs)
        assertEquals(expected["durationS"].integer(), history.durationS)
        assertEquals(expected["cyclingDistance"].number(), history.distanceM, 0.05)
    }

    @Test fun g03AndG04PreserveTheTransmittedDirectFlagAndWater() {
        val continuous = routes.getAsJsonObject("G04")
        val legacy = routes.getAsJsonObject("G03").str("legacyBook")
        val raw = interopFixture(continuous.str("gpx")).readBytes()
        val scan = TrackParser.parseXmlBytes(raw, ExternalTrackFormat.GPX)
        assertFalse(scan.isRideHistory)
        assertEquals(2000.0, scan.distanceM, 0.05)
        for ((file, direct) in listOf(legacy to setOf(1), continuous.str("book") to emptySet())) {
            val board = interopFixture(file).inputStream().use { Portable.read(it) }
            assertEquals(direct, board.plan.directLegs)
            val cue = board.plan.cues.single()
            assertEquals(CueKind.WATER, cue.kind)
            assertEquals("Water", cue.text)
            assertEquals(500.0, Place(0.0, 0.0).distance(cue.point), 0.05)
            if (direct.isEmpty()) assertEquals(2000.0, checkNotNull(board.route).meters, 0.05)
        }
    }
}

// The desktop chooses the alternative. Android's joinTracks receives the two raw
// traces, without desktop review flags or a synthetic line covering the gap.
@RunWith(Parameterized::class)
class ContractJoinTest(private val id: String, private val row: JsonObject) {
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0} / RT-06")
        fun cases(): List<Array<Any>> {
            val joins = catalog().getAsJsonObject("joins")
            assertEquals("RT-06", joins.str("rt"))
            assertEquals("G04", joins.str("base"))
            assertEquals("amap", joins.str("source"))
            val cases = joins.list("cases").map { it.asJsonObject }
            assertEquals(listOf("G07", "G08", "G09", "G10", "G11", "G12"), cases.map { it.str("id") })
            assertEquals(listOf(0, 2, 30, 250, 251, 30), cases.map { it["gapM"].integer() })
            return cases.map { arrayOf<Any>(it.str("id"), it) }
        }
    }

    @Test fun rejectUnverifiedJoinsOrCountOnlyTheSuppliedEdges() {
        val base = catalog().getAsJsonObject("routes").getAsJsonObject("G04").str("plan")
        assertEquals("continuous-water.json", base)
        val legs = interopJson(base.removeSuffix(".json")).list("legs")
        val parts = legs.mapIndexed { i, leg ->
            val provider = i == row["providerLeg"].integer()
            val trace = if (provider) row else leg.asJsonObject
            val points = trace.list("coordinates").map {
                val pair = it.asJsonArray
                assertEquals(2, pair.size())
                Place(pair[0].number(), pair[1].number())
            }
            Track(points, source = if (provider) Provider.AMAP else Provider.LOCAL)
        }
        val gap = parts.first().nodes.last().distance(parts.last().nodes.first())
        val expected = row.getAsJsonObject("expected")
        val metres = expected["cyclingDistance"].number()
        assertEquals(row["gapM"].number(), gap, 1e-6)
        assertEquals(metres, parts.sumOf { it.meters }, 1e-6)
        if (!expected["navigationEligible"].asBoolean) {
            val refusal = assertThrows(IllegalArgumentException::class.java) { joinTracks(parts, Provider.AMAP) }
            assertEquals("相邻轨迹存在断点", refusal.message)
        } else {
            val joined = joinTracks(parts, Provider.AMAP)
            val gpx = TrackParser.parseXmlBytes(RouteFiles.gpx(joined), ExternalTrackFormat.GPX)
            val fit = readCourse(RouteFiles.fit(joined, unix = 1_767_225_600L))
            val observed = doubleArrayOf(joined.meters, gpx.distanceM, fit.recordsM.last(), fit.lapsM.single())
            println("$id expectedM=$metres joined/GPX/FIT/lap=${observed.contentToString()}")
            assertArrayEquals(doubleArrayOf(metres, metres, metres, metres), observed, 0.05)
            assertEquals(metres, fit.recordsM.last(), 0.0)
            assertEquals(metres, fit.lapsM.single(), 0.0)
        }
    }
}
