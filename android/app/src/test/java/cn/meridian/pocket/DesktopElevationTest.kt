package cn.meridian.pocket

import com.google.gson.JsonParser
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.roundToInt

class DesktopElevationTest {
    private fun at(m: Int, height: Double?) = Place(m * 180.0 / (6371008.8 * PI), 0.0, height)
    private fun measured(vararg z: Double?) = z.mapIndexed { i, h -> at(i * 50, h) }

    @Test fun sameAsDesktopLushanRoadAndPartialTerrain() {
        val path = File("../../process/meridian-migration/experiments/terrain-lushan-20261214/route.geojson")
        val route = JsonParser.parseString(path.readText()).asJsonObject
        val points = route.getAsJsonObject("geometry").getAsJsonArray("coordinates").map {
            val p = it.asJsonArray
            Place(p[0].asDouble, p[1].asDouble, p[2].asDouble)
        }
        val full = Track(points)
        assertEquals(574, full.nodes.size)
        assertEquals(14232.6173, full.meters, .01)
        assertEquals(1302, full.ascent)
        assertEquals(581, full.descent)
        assertEquals(14, full.steepCount)
        assertEquals(67, full.nodes.count { it.height == null })
        assertEquals(listOf(327, 234, 246, 254, 684, 209, 380, 1327, 210, 631, 204, 520, 287, 227),
            full.risks.map { it.distanceM.roundToInt() })
        val partial = Track(points.mapIndexed { i, p -> if (i in 151..299) p.copy(height = null) else p })
        assertTrue(partial.partialElevation)
        assertEquals(926, partial.ascent)
        assertEquals(395, partial.descent)
        assertEquals(12, partial.steepCount)
        assertEquals(partial.ascent, partial.ascentBetween(0.0, partial.meters))
        assertNull(partial.ascentBetween(partial.along[152], partial.along[250]))
        assertTrue(partial.profile.samples.any { it.gap })
    }

    @Test fun partialElevationCountsOnlyObservedEdges() {
        val track = Track(measured(0.0, 4.0, 3.0, 5.0, null, 60.0, 80.0, 70.0, 0.0), unknownEdges = setOf(8))
        assertTrue(track.hasElevation)
        assertTrue(track.partialElevation)
        assertEquals("+25 m", track.riseText(true))
        assertEquals("−10 m", track.fallText(true))
        assertEquals(21, track.ascentBetween(track.along[1], track.meters))
        assertNull(track.ascentBetween(track.along[7], track.along[8]))
        assertNull(track.profile.gradeAt(.53))
        val unknown = directTrack(listOf(Demo.start, Demo.stop))
        assertFalse(unknown.hasElevation)
        assertFalse(unknown.partialElevation)
        assertEquals("—", unknown.riseText(true))
        assertEquals("—", unknown.fallText())
        assertTrue(unknown.profile.samples.isEmpty())
        val isolated = Track(measured(10.0, null, 50.0, Double.NaN, -8192.0))
        assertFalse(isolated.hasElevation)
        assertEquals("—", isolated.riseText())
        val basin = Track(measured(-155.0, -150.0, -144.0))
        assertEquals(11, basin.ascent)
        assertEquals("0 m", basin.fallText(true))
    }

    @Test fun sustainedGradeSurvivesLegBoundariesButNotUnknownEdges() {
        val nodes = (0..10).map { at(it * 50, it * 5.0) }
        val joined = joinTracks(nodes.zipWithNext().map { (a,b) -> Track(listOf(a,b)) }, Provider.LOCAL)
        assertEquals(1, joined.steepCount)
        assertEquals("陡上坡 10.0% · 500 m", joined.risks.single().label)
        assertEquals(10.0, joined.profile.gradeAt(.7)!!, .001)
        val split = Track(nodes, unknownEdges = setOf(5))
        assertEquals(2, split.steepCount)
        assertEquals(45, split.ascent)
        val brief = Track(nodes.take(4))
        assertEquals(0, brief.steepCount)
        val unsupported = Track(listOf(at(0, 0.0), at(568, 122.68)))
        assertEquals(0, unsupported.steepCount)
        assertTrue(unsupported.gradeGaps.contains(1))
        assertEquals(123, unsupported.ascent)
    }

    @Test fun trueExtremaSurviveCompactProfileAndSpuriousSamplesAreRejected() {
        val clean = Track(listOf(at(0, 10.0), at(25, 60.0), at(100, 14.0)))
        assertEquals(11.0, clean.nodes[1].height!!, .001)
        val ridge = Track(measured(10.0, 10.0, 25.0, 44.0, 50.0, 35.0, 12.0, 12.0))
        assertTrue(ridge.partialElevation)
        assertEquals(0, ridge.ascent)
        val long = Track((0..5000).map { at(it * 20, 500.0 - kotlin.math.abs(2085 - it) * .1) })
        assertEquals(500.0, long.profile.maxHeight, .001)
        assertTrue(long.profile.samples.size <= 516)
        assertEquals(0.0, long.profile.samples.first().fraction, .001)
        assertEquals(1.0, long.profile.samples.last().fraction, .001)
    }

    @Test fun nativeNanchangRouteKeepsStatsAfterRoundTrip() {
        val engine = Engine(testEngineRoot)
        try {
            val route = engine.route(0, Strategy.MAIN)
            val book = Board(Plan.demo, route)
            val restored = requireNotNull(Portable.read(Portable.write(book).inputStream()).route)
            assertEquals(route.ascent, restored.ascent)
            assertEquals(route.descent, restored.descent)
            assertEquals(route.steepCount, restored.steepCount)
            assertEquals(route.meters, restored.meters, 2.0)
        } finally {
            engine.close()
        }
    }
}
