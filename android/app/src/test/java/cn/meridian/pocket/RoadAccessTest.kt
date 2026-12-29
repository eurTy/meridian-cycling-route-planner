package cn.meridian.pocket

import org.junit.Assert.*
import org.junit.Test

class RoadAccessTest {
    private fun line(vararg tags: String): Track {
        val nodes = List(tags.size + 1) { Place(115.8 + it * .001, 28.6, 12.0) }
        return roadTrack(nodes, tags.toList(), Provider.LOCAL)
    }

    private fun blocked(tags: String) {
        assertThrows(tags, ForbiddenRoad::class.java) { line(tags) }
    }

    @Test fun explicitRestrictionsUseTheTravelDirectionAndMostSpecificVehicle() {
        for (restriction in listOf("access=private", "vehicle=permit", "access=delivery",
            "bicycle=use_sidepath", "bicycle=private", "bicycle=dismount", "foot=only", "motorroad=1")) {
            blocked("highway=service $restriction")
        }
        blocked("highway=steps bicycle=yes")
        blocked("highway=motorway_link bicycle=yes")
        blocked("highway=primary bicycle=yes bicycle:forward=no")
        blocked("highway=primary bicycle=yes reversedirection=yes bicycle:backward=use_sidepath")
        blocked("highway=service access=yes vehicle:backward=private reversedirection=yes")
        for (permission in listOf("access=private bicycle=designated", "vehicle=no bicycle=permissive",
            "bicycle=no bicycle:forward=yes", "bicycle=yes bicycle:backward=no")) {
            val t = line("highway=service $permission")
            assertEquals(t.meters, t.roads.known, 1e-6)
        }
    }

    @Test fun ferryRestrictionsAndPermissionsAreCheckedOnTheActualCrossing() {
        blocked("route=ferry bicycle=no bicycle:forward=yes")
        blocked("route=ferry bicycle=dismount access=private")
        blocked("route=ferry bicycle=dismount access:backward=permit reversedirection=yes")
        blocked("route=ferry bicycle=yes bicycle:backward=no reversedirection=yes")
        val allowed = line("route=ferry bicycle=dismount", "route=ferry bicycle:forward=yes")
        assertFalse(allowed.roads.unknownBoarding)
        assertEquals(listOf(Span(0,2,"ferry")), allowed.spans)
        assertEquals(allowed.meters, allowed.roads.known, 1e-6)
        assertTrue(line("route=ferry vehicle=yes").roads.unknownBoarding)
        assertTrue(line("route=ferry bicycle:backward=yes").roads.unknownBoarding)
        assertTrue(line("route=ferry bicycle=yes bicycle:conditional=no @ (Mo-Fr 07:00-09:00)").roads.unknownBoarding)
        assertTrue(line("route=ferry bicycle=yes", "route=ferry").roads.unknownBoarding)
        assertFalse(line("highway=primary name=Ferry").roads.unknownBoarding)
    }

    @Test fun anUnsignedFootwayKeepsConnectivityWithARankingPenalty() {
        val unknown = line("highway=footway")
        val allowed = line("highway=footway bicycle=designated")
        assertEquals(unknown.meters * .45, unknown.roads.adjustment, 1e-6)
        assertEquals(0.0, allowed.roads.adjustment, 1e-6)
        blocked("highway=footway bicycle=no")
    }

    @Test fun linksAndOverlappingNationalNumbersKeepTheirOwnContinuousLengths() {
        val t = line("highway=primary_link ref=G105", "highway=trunk_link ref=g105; G320",
            "highway=secondary_link ref=G320", "highway=primary ref=G320",
            "route=ferry bicycle=yes ref=G320", "highway=trunk ref=G320")
        val step = t.meters / 6
        assertEquals(4 * step, t.roads.main, 1e-5)
        assertEquals(step, t.roads.secondary, 1e-5)
        assertEquals(3 * step, t.roads.continuity, 1e-5)
        assertEquals(t.meters, t.roads.known, 1e-6)
        assertEquals(0.0, line("highway=primary ref=G1234").roads.continuity, 1e-6)
    }

    @Test fun contraflowAndConditionalAccessCannotEarnMainRoadCredit() {
        assertEquals(0.0, line("highway=primary oneway=-1").roads.known, 1e-6)
        assertEquals(0.0, line("highway=primary junction=roundabout reversedirection=yes").roads.main, 1e-6)
        assertEquals(0.0, line("highway=primary oneway=yes reversedirection=yes cycleway=lane").roads.main, 1e-6)
        assertEquals(0.0, line("highway=primary bicycle:conditional=no @ (Mo-Fr 08:00-09:00)").roads.main, 1e-6)
        for (exception in listOf("oneway:bicycle=no", "cycleway=opposite_lane", "oneway=-1")) {
            val t = line("highway=primary oneway=yes reversedirection=yes $exception")
            assertEquals(t.meters, t.roads.main, 1e-6)
        }
    }

    @Test fun trunkExposureAndCycleFacilitiesAreScoredPerMetre() {
        val exposed = line("highway=trunk_link lanes=2 tunnel=yes route_bicycle_ncn=yes")
        assertEquals(exposed.meters * .45, exposed.roads.adjustment, 1e-6)
        val protected = line("highway=trunk_link lanes=3 cycleway:right=track")
        assertEquals(-protected.meters * .10, protected.roads.adjustment, 1e-6)
        val network = line("highway=trunk lanes=2 route_bicycle_rcn=yes")
        assertEquals(-network.meters * .02, network.roads.adjustment, 1e-6)
    }
}
