package cn.meridian.pocket

import com.google.gson.Gson
import java.io.ByteArrayOutputStream
import java.util.concurrent.CancellationException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.GZIPOutputStream
import org.junit.Assert.*
import org.junit.Test

class LongRouteTest {
    private val stops = listOf(
        Pin(Place(121.4737, 31.2304), label = "上海"),
        Pin(Place(121.0186, 30.6756), label = "平湖"),
        Pin(Place(120.7555, 30.7461), label = "嘉兴"),
        Pin(Place(120.1551, 30.2741), label = "杭州"),
        Pin(Place(120.5821, 29.9971), label = "绍兴")
    )
    private val plan = Plan(stops)
    private val blocked = Sender { _, _ -> throw AssertionError("unexpected network request") }
    private fun local() = RoutingCoordinator(blocked, { it.script }, { true }, { Policy(strict = true) }, { false })
    private fun geometry(points: List<Place>, offset: Double = .18): List<Place> {
        val a = points.first()
        val b = points.last()
        val via = Place((a.lon + b.lon) * .5, (a.lat + b.lat) * .5 + offset, 20.0)
        return listOf(a.copy(height = 10.0), via, b.copy(height = 10.0))
    }

    @Test fun fiveStopsUseFourActualLegsAndShareTheCandidatePoolAcrossStrategies() {
        val solver = local()
        val solves = mutableListOf<List<Place>>()
        val avoid = listOf(AvoidPoint(point = Place(120.42, 30.41)))
        val copy = plan.copy(avoid = avoid)
        val solve: LocalSolveWithNogos = { _, points, nogos ->
            assertEquals(avoid, nogos)
            assertEquals(2, points.size)
            solves.add(points)
            Track(geometry(points), roads = Roads(main = 1000.0))
        }
        for (mode in Strategy.entries) {
            val chosen = solver.routeWithNogos(copy.copy(mode = mode), solve) { true }.primary
            val route = chosen.line
            assertTrue(route.meters > MAX_LEG_METERS)
            assertEquals(listOf(2, 4, 6), route.verifiedBreaks)
            assertTrue(route.hasVerifiedLegs(chosen.plan))
            assertFalse(route.hasVerifiedLegs(Plan(listOf(stops.first(), stops.last()))))
            assertEquals(4000.0, route.roads.main, .001)
            assertEquals(stops, chosen.plan.pins)
            assertEquals(mode, chosen.plan.mode)
        }
        assertEquals(12, solves.size)
        assertEquals(plan.points.windowed(2), solves.distinct())
    }

    @Test fun parallelLegsRespectTheTwoSolverLimitAndKeepResultsInStopOrder() {
        val solver = RoutingCoordinator(blocked, { it.script }, { true },
            { Policy(strict = true) }, { false }, concurrentRoutes = true)
        val active = java.util.concurrent.atomic.AtomicInteger()
        val peak = java.util.concurrent.atomic.AtomicInteger()
        val starts = java.util.concurrent.CountDownLatch(2)
        val modes = CopyOnWriteArrayList<Pair<Strategy, List<Place>>>()
        val progress = mutableListOf<Int>()
        val local: LocalSolveWithNogos = { mode, points, _ ->
            modes.add(mode to points)
            val running = active.incrementAndGet()
            peak.updateAndGet { maxOf(it, running) }
            starts.countDown()
            try {
                assertTrue(starts.await(4, java.util.concurrent.TimeUnit.SECONDS))
                Track(geometry(points))
            } finally { active.decrementAndGet() }
        }
        val route = solver.routeWithNogos(plan, local, onLeg = { i, n ->
            assertEquals(4, n)
            progress.add(i)
        }) { true }.primary.line
        assertEquals(2, peak.get())
        assertEquals(listOf(1, 2, 3, 4), progress)
        assertEquals(listOf(2, 4, 6), route.verifiedBreaks)
        assertTrue(route.hasVerifiedLegs(plan))
        solver.routeWithNogos(plan.copy(mode = Strategy.CLIMB), local) { true }
        assertEquals(12, modes.size)
        assertEquals(12, modes.distinct().size)
    }

    @Test fun draftAndPortableRoundTripsRetainVerifiedStopsAndRecoverOlderDrafts() {
        val result = local().route(plan, { _, p -> Track(geometry(p)) }) { true }.primary
        val original = Board(plan, result.line)
        val draft = DraftCodec.decode(DraftCodec.encode(original))
        val reopened = Portable.read(Portable.write(draft).inputStream())
        val legacy = Gson().toJsonTree(original).asJsonObject
        legacy.getAsJsonObject("route").remove("verifiedBreaks")
        fun restore(): Board {
            val bytes = ByteArrayOutputStream()
            GZIPOutputStream(bytes).bufferedWriter().use { it.write(legacy.toString()) }
            return DraftCodec.decode(bytes.toByteArray())
        }
        for (board in listOf(draft, reopened, restore())) {
            val track = requireNotNull(board.route)
            assertEquals(result.line.nodes, track.nodes)
            assertEquals(result.line.verifiedBreaks, track.verifiedBreaks)
            assertTrue(track.hasVerifiedLegs(board.plan))
            assertEquals(stops, board.plan.visible)
        }
        legacy.add("plan", Gson().toJsonTree(Plan(listOf(stops.first(), stops.last()))))
        assertThrows(LegTooLong::class.java) { restore() }
    }

    @Test fun explicitStopIndicesSurviveARepeatedWaypointOnALoop() {
        val a = Place(120.0, 30.0)
        val b = Place(121.0, 30.0)
        val c = Place(121.0, 31.0)
        val d = Place(121.5, 30.0)
        val loop = listOf(a, b, c, b, d)
        val board = Board(Plan(listOf(a, b, b, d).map { Pin(it) }), Track(loop, verifiedBreaks = listOf(1, 3)))
        val restored = Portable.read(Portable.write(board).inputStream())
        assertEquals(listOf(1, 3), restored.route!!.verifiedBreaks)
        assertEquals(loop, restored.route!!.nodes)
        val edited = restored.plan.withLegMode(1, Strategy.CLIMB).insertBend(restored.route!!, c)
        assertEquals(listOf(a, b, c, b, d), edited.points)
        assertEquals(Strategy.CLIMB, edited.modeAt(restored.route!!, c))
        assertEquals(restored.plan.pins, edited.clearLegBendsAt(restored.route!!, c).pins)
    }

    @Test fun previewKeepsCutsOutsideTheEditedLegAndMovesLaterIndices() {
        val track = local().route(plan, { _, p -> Track(geometry(p)) }) { true }.primary.line
        val target = track.nodes[3].copy(lat = track.nodes[3].lat + .001)
        val preview = local().preview(track, plan, target, { _, points ->
            val a = points.first()
            val b = points[1]
            val extra = Place((a.lon + b.lon) / 2, (a.lat + b.lat) / 2)
            Track(listOf(a, extra) + points.drop(1))
        }) { true }
        assertEquals(listOf(2, 5, 7), preview.verifiedBreaks)
        assertTrue(preview.hasVerifiedLegs(plan))
        assertTrue(target in preview.nodes)
        assertEquals(track.nodes.take(3), preview.nodes.take(3))
        assertEquals(track.nodes.takeLast(5), preview.nodes.takeLast(5))
    }

    @Test fun trueLongLegFailsEvenWithShapingPointsAndDiscontinuousGeometryNeverPublishes() {
        val far = Plan(listOf(Pin(Place(115.0, 30.0)), Pin(Place(116.5, 30.0), true), Pin(Place(118.0, 30.0))))
        assertThrows(LegTooLong::class.java) { local().route(far, { _, points -> Track(points) }) { true } }
        val failed: LocalSolve = { _, points ->
            val first = if (points.last() == stops[2].point) stops[1].point.copy(lat = 30.678) else points.first()
            Track(listOf(first, points.last()))
        }
        val error = assertThrows(IllegalArgumentException::class.java) { local().route(plan, failed) { true } }
        assertTrue(error.message!!.contains("断点"))
    }

    @Test fun discontinuousAlternateDoesNotDiscardConnectedPrimary() {
        val solver: LocalSolve = { mode, points ->
            if (mode == Strategy.MAIN) {
                val shifted = points.first().copy(lat = points.first().lat + .0002)
                Track(geometry(listOf(shifted, points.last()), offset = .25))
            } else Track(geometry(points))
        }
        val result = local().route(plan.copy(mode = Strategy.SHORT), solver) { true }
        assertTrue(result.primary.line.hasVerifiedLegs(plan))
        assertNull(result.alternate)
    }

    @Test fun privateStopBlocksAllOnlineLegsAndOneFailureRequestsTheEntireMissingRoute() {
        val privateStop = stops.last().point
        val coordinator = RoutingCoordinator(blocked, { it.script }, { false },
            { Policy(zones = listOf(Zone(privateStop, 100.0))) }, { true })
        val error = assertThrows(MissingSegmentException::class.java) {
            coordinator.route(plan, { _, _ -> error("no local coverage") }) { true }
        }
        val expected = plan.points.windowed(2).flatMap { requiredTiles(it) }.toSet()
        assertEquals(expected, error.requiredTiles.toSet())
        val calls = mutableListOf<List<Place>>()
        assertThrows(CancellationException::class.java) {
            local().route(plan, { _, points -> calls.add(points); Track(geometry(points)) }) { calls.size < 3 }
        }
        assertTrue(calls.all { it == plan.points.take(2) })
    }

    @Test fun fourthOnlineLegIsNotStarvedByEarlierLegs() {
        val queries = CopyOnWriteArrayList<String>()
        val sender = Sender { request, permit ->
            assertTrue(permit())
            if (request.body != null) """{"profileid":"custom_test"}""" else {
                val pairs = request.params.getValue("lonlats")
                queries.add(pairs)
                val points = pairs.split('|').map { Place(it.substringBefore(',').toDouble(), it.substringAfter(',').toDouble()) }
                val geometry = geometry(points).joinToString(",") { "[${it.lon},${it.lat},${it.height}]" }
                """{"features":[{"geometry":{"type":"LineString","coordinates":[$geometry]}}]}"""
            }
        }
        val coordinator = RoutingCoordinator(sender, { it.script }, { false }, { Policy() }, { true })
        val line = coordinator.route(plan, { _, _ -> error("unexpected local route") }) { true }.primary.line
        assertTrue(line.meters > MAX_LEG_METERS)
        assertEquals(Provider.ONLINE, line.source)
        assertEquals(listOf(2, 4, 6), line.verifiedBreaks)
        assertEquals(4, queries.distinct().size)
        assertTrue(queries.groupingBy { it }.eachCount().values.all { it == 2 })
    }
}
