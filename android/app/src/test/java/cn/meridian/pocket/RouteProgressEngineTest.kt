package cn.meridian.pocket

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class RouteProgressEngineTest {
    private fun placeAtOffset(baseLat: Double, baseLon: Double, eastM: Double, northM: Double, height: Double? = null): Place {
        val dLat = northM / 111_320.0
        val dLon = eastM / (111_320.0 * cos(Math.toRadians(baseLat)))
        return Place(baseLon + dLon, baseLat + dLat, height)
    }

    private fun linearTrack(): Pair<Plan, Track> {
        val lat = 31.2304
        val lon = 121.4737
        // 0m -> 1000m -> 2000m -> 3000m eastward with climbing profile (10m -> 30m -> 25m -> 55m)
        val p0 = placeAtOffset(lat, lon, 0.0, 0.0, 10.0)
        val p1 = placeAtOffset(lat, lon, 1000.0, 0.0, 30.0)
        val p2 = placeAtOffset(lat, lon, 2000.0, 0.0, 25.0)
        val p3 = placeAtOffset(lat, lon, 3000.0, 0.0, 55.0)
        val cue = CuePoint(kind = CueKind.WATER, text = "便利店补水", point = placeAtOffset(lat, lon, 1400.0, 0.0))
        val risk = RouteRisk(
            id = "risk_1",
            kind = "tunnel",
            label = "隧道",
            startIdx = 1,
            endIdx = 2,
            startDistM = 1600.0,
            endDistM = 1800.0,
            midPoint = placeAtOffset(lat, lon, 1700.0, 0.0),
            distanceM = 200.0
        )
        val plan = Plan(
            pins = listOf(
                Pin(p0, label = "起点"),
                Pin(p1, label = "驿站A"),
                Pin(p3, label = "终点")
            ),
            title = "测试路线",
            cues = listOf(cue)
        )
        val track = Track(nodes = listOf(p0, p1, p2, p3), risks = listOf(risk))
        return plan to track
    }

    @Test fun linearProgressTracksNextWaypointCueAndRisk() {
        val (plan, track) = linearTrack()
        val engine = RouteProgressEngine()
        val fixPos = placeAtOffset(31.2304, 121.4737, 500.0, 5.0)
        val st = engine.update(
            track,
            plan,
            RiderFix(fixPos.lon, fixPos.lat, accuracyM = 8f, bearingDeg = 90f, speedMps = 6f)
        )
        assertEquals(RideStatus.ON_ROUTE, st.status)
        assertEquals(0, st.currentLegIndex)
        assertEquals(2, st.totalLegs)
        assertEquals(500.0, st.riddenM, 15.0)
        assertEquals(2500.0, st.remainingM, 15.0)
        assertNotNull(st.nextWaypoint)
        assertEquals("驿站A", st.nextWaypoint!!.label)
        assertEquals(500.0, st.nextWaypoint!!.remainingM, 15.0)
        assertEquals(10, st.nextWaypoint!!.remainingAscentM)
        assertNotNull(st.nextCue)
        assertEquals(900.0, st.nextCue!!.remainingM, 20.0)
        assertNotNull(st.nextRisk)
        assertEquals(1100.0, st.nextRisk!!.remainingM, 20.0)
    }

    @Test fun outAndBackRetraceDoesNotJumpAcrossLegs() {
        val lat = 31.2304
        val lon = 121.4737
        // Northward 0 -> 1000m, turnaround at 1000m, then Southward 1000 -> 0m along exact same coordinates!
        val a = placeAtOffset(lat, lon, 0.0, 0.0, 10.0)
        val b = placeAtOffset(lat, lon, 0.0, 500.0, 15.0)
        val c = placeAtOffset(lat, lon, 0.0, 1000.0, 20.0)
        val d = placeAtOffset(lat, lon, 0.0, 500.0, 15.0)
        val e = placeAtOffset(lat, lon, 0.0, 0.0, 10.0)
        val plan = Plan(listOf(Pin(a, label = "起"), Pin(c, label = "折返"), Pin(e, label = "终")))
        val track = Track(listOf(a, b, c, d, e))
        val engine = RouteProgressEngine()

        // Going NORTH (bearing ~0°) at 500m must stay on outbound leg (~500m), NEVER jump to return leg (~1500m)
        val s1 = engine.update(track, plan, RiderFix(b.lon, b.lat, 5f, bearingDeg = 0f, speedMps = 5f))
        assertEquals(500.0, s1.alongM, 20.0)

        // Advance near turnaround and turn SOUTH (bearing ~180°): should match return leg (>1000m)
        val nearTurn = placeAtOffset(lat, lon, 0.0, 990.0)
        engine.update(track, plan, RiderFix(nearTurn.lon, nearTurn.lat, 5f, bearingDeg = 10f, speedMps = 4f))
        val sReturn = engine.update(track, plan, RiderFix(d.lon, d.lat, 5f, bearingDeg = 180f, speedMps = 5f))
        assertTrue("Expected return leg (>1000m) but got ${sReturn.alongM}", sReturn.alongM > 1100.0)
    }

    @Test fun figureEightCrossingUsesHeadingToAvoidJumping() {
        val lat = 31.2304
        val lon = 121.4737
        // Crosses origin (0,0) heading East (first pass ~200m) and North (second pass ~1000m)
        val nodes = listOf(
            placeAtOffset(lat, lon, -200.0, 0.0, 10.0),
            placeAtOffset(lat, lon, 0.0, 0.0, 10.0),
            placeAtOffset(lat, lon, 200.0, 0.0, 10.0),
            placeAtOffset(lat, lon, 200.0, -200.0, 10.0),
            placeAtOffset(lat, lon, 0.0, -200.0, 10.0),
            placeAtOffset(lat, lon, 0.0, 0.0, 10.0),
            placeAtOffset(lat, lon, 0.0, 200.0, 10.0)
        )
        val plan = Plan(listOf(Pin(nodes.first()), Pin(nodes.last())))
        val track = Track(nodes)
        val engine = RouteProgressEngine()

        // Crossing origin heading EAST (~90°) must lock onto first pass (~200m), not second pass (~1000m)
        val hit = engine.update(track, plan, RiderFix(nodes[1].lon, nodes[1].lat, 5f, bearingDeg = 90f, speedMps = 6f))
        assertEquals(200.0, hit.alongM, 30.0)
    }

    @Test fun offRouteRequiresThreeFixesAndFreezesProgressThenRecovers() {
        val (plan, track) = linearTrack()
        val engine = RouteProgressEngine()
        val onPt = placeAtOffset(31.2304, 121.4737, 500.0, 0.0)
        val s0 = engine.update(track, plan, RiderFix(onPt.lon, onPt.lat, 5f))
        assertEquals(RideStatus.ON_ROUTE, s0.status)

        val farPt = placeAtOffset(31.2304, 121.4737, 520.0, 150.0)
        val o1 = engine.update(track, plan, RiderFix(farPt.lon, farPt.lat, 5f))
        val o2 = engine.update(track, plan, RiderFix(farPt.lon, farPt.lat, 5f))
        val o3 = engine.update(track, plan, RiderFix(farPt.lon, farPt.lat, 5f))
        assertEquals(RideStatus.ON_ROUTE, o1.status)
        assertEquals(RideStatus.ON_ROUTE, o2.status)
        assertEquals(RideStatus.OFF_ROUTE, o3.status)
        assertTrue(o3.offRouteDistanceM > 120.0)
        assertEquals(500.0, o3.alongM, 20.0) // frozen during off-route

        // Back onto route -> recovers cleanly
        val backPt = placeAtOffset(31.2304, 121.4737, 650.0, 5.0)
        val r = engine.update(track, plan, RiderFix(backPt.lon, backPt.lat, 5f))
        assertEquals(RideStatus.ON_ROUTE, r.status)
        assertEquals(650.0, r.alongM, 20.0)
    }

    @Test fun arrivedDetectedNearEndAndNullElevationNeverBecomesZero() {
        val lat = 31.2304
        val lon = 121.4737
        val a = placeAtOffset(lat, lon, 0.0, 0.0, null)
        val b = placeAtOffset(lat, lon, 500.0, 0.0, null)
        val plan = Plan(listOf(Pin(a), Pin(b)))
        val track = Track(listOf(a, b))
        val engine = RouteProgressEngine()

        val mid = placeAtOffset(lat, lon, 200.0, 0.0)
        val stMid = engine.update(track, plan, RiderFix(mid.lon, mid.lat, 5f))
        assertEquals(RideStatus.ON_ROUTE, stMid.status)
        assertNull("Missing elevation must remain null, never 0", stMid.remainingAscentM)
        assertNull(stMid.nextWaypoint?.remainingAscentM)

        val end = placeAtOffset(lat, lon, 480.0, 10.0)
        val stEnd = engine.update(track, plan, RiderFix(end.lon, end.lat, 5f))
        assertEquals(RideStatus.ARRIVED, stEnd.status)
    }

    @Test fun locationFilterDropsBadAccuracyAndSpikes() {
        val filter = LocationFilter()
        val p0 = placeAtOffset(31.2304, 121.4737, 0.0, 0.0)
        assertNull(filter.accept(RiderFix(p0.lon, p0.lat, accuracyM = 120f, timestampMs = 1000L)))
        val first = filter.accept(RiderFix(p0.lon, p0.lat, accuracyM = 10f, timestampMs = 1000L))
        assertNotNull(first)

        // Implausible 500 m jump in 1 second (500 m/s) with same accuracy -> dropped
        val spike = placeAtOffset(31.2304, 121.4737, 500.0, 0.0)
        assertNull(filter.accept(RiderFix(spike.lon, spike.lat, accuracyM = 10f, timestampMs = 2000L)))

        // Valid 10 m move in 2 seconds -> accepted and smoothed
        val okPt = placeAtOffset(31.2304, 121.4737, 10.0, 0.0)
        val smoothed = filter.accept(RiderFix(okPt.lon, okPt.lat, accuracyM = 8f, timestampMs = 3000L))
        assertNotNull(smoothed)
        assertTrue(smoothed!!.lonWgs84 > p0.lon && smoothed.lonWgs84 < okPt.lon)
    }

    @Test fun trackSplitPreservesGeometryWithoutGap() {
        val (_, track) = linearTrack()
        val (ridden, remaining) = RouteProgressEngine.splitTrackAtAlong(track, 1250.0)
        assertTrue(ridden.size >= 2)
        assertTrue(remaining.size >= 2)
        assertEquals(0.0, ridden.last().distance(remaining.first()), 1e-4)
    }

    @Test fun ridePlanMutationsRejoinSkipAndInsertBeforeNextWaypoint() {
        val (plan, track) = linearTrack()
        val engine = RouteProgressEngine()
        val at500 = placeAtOffset(31.2304, 121.4737, 500.0, 0.0)
        val st = engine.anchorAtPoint(track, plan, at500)

        // 1. Insert stop before next waypoint ("驿站A")
        val shop = placeAtOffset(31.2304, 121.4737, 700.0, 20.0)
        val inserted = RidePlanMutations.insertBeforeNextWaypoint(plan, st, shop, "便利店")!!
        assertEquals(4, inserted.pins.size)
        assertEquals("便利店", inserted.pins[1].label)
        assertEquals("驿站A", inserted.pins[2].label)

        // 2. Skip next waypoint ("驿站A")
        val skipped = RidePlanMutations.skipNextWaypoint(plan, st)!!
        assertEquals(2, skipped.pins.size)
        assertEquals("起点", skipped.pins[0].label)
        assertEquals("终点", skipped.pins[1].label)

        // 3. Rejoin from current GPS location toward next waypoint ("驿站A")
        val cur = placeAtOffset(31.2304, 121.4737, 520.0, 120.0)
        val rejoined = RidePlanMutations.rejoinFromCurrent(plan, st, cur)!!
        assertEquals(3, rejoined.pins.size)
        assertEquals("当前位置", rejoined.pins[0].label)
        assertEquals("驿站A", rejoined.pins[1].label)
        assertEquals("终点", rejoined.pins[2].label)
    }
}
