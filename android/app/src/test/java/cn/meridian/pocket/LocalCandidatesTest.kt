package cn.meridian.pocket

import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class LocalCandidatesTest {
    private val start = Place(115.0, 28.0, 10.0)
    private val end = Place(115.1, 28.0, 10.0)
    private val plan = Plan(listOf(Pin(start), Pin(end)))
    private val lines = mapOf(
        Strategy.SHORT to line(.0, 90.0),
        Strategy.MAIN to line(.008, 50.0, true),
        Strategy.CLIMB to line(.004, 70.0)
    )

    private fun line(offset: Double, rise: Double?, mainRoad: Boolean = false) = Track(
        listOf(start, Place(115.05, 28.0 + offset, rise?.plus(10.0)), end),
        roads = Roads(main = if (mainRoad) 9700.0 else .0, known = 11000.0)
    )

    @Test fun fullPoolIncludesRoadProfileAndUsesSameDetourLimitAsMain() {
        val base = Metric(18000.0, 700.0, 5000.0, classifiedM = 18000.0, elevationSource = "local")
        val climbing = base.copy(distanceM = 18800.0, ascentM = 390.0, classifiedM = 18800.0)
        val road = base.copy(distanceM = 19000.0, ascentM = 200.0, classifiedM = 19000.0)
        val pool = listOf(base, climbing, road, road.copy(distanceM = 19441.0, ascentM = 0.0))
        assertEquals(0, chooseAlignedStrategy(Strategy.SHORT, pool))
        assertEquals(2, chooseAlignedStrategy(Strategy.MAIN, pool))
        assertEquals(2, chooseAlignedStrategy(Strategy.CLIMB, pool))
        assertEquals(1, chooseAlignedStrategy(Strategy.CLIMB, listOf(base, climbing.copy(ascentM = 699.0))))
        assertEquals(0, chooseAlignedStrategy(Strategy.CLIMB, listOf(base, climbing.copy(ascentM = null))))
        assertEquals(0, chooseAlignedStrategy(Strategy.CLIMB, listOf(base, climbing.copy(elevationSource = "other"))))
        assertEquals(0, chooseAlignedStrategy(Strategy.CLIMB,
            listOf(base.copy(distanceM = 249000.0), climbing.copy(distanceM = 250001.0))))
    }

    @Test fun commonPoolIsIndependentOfRequestOrderAndUnknownIsNotZero() {
        val routes = MeasuredRoutes(lines.values.reversed() + line(.002, null))
        assertSame(lines[Strategy.MAIN], routes.select(Strategy.CLIMB))
        assertSame(lines[Strategy.SHORT], routes.select(Strategy.SHORT))
        assertSame(lines[Strategy.MAIN], routes.select(Strategy.MAIN))
    }

    @Test fun unknownBoardingCannotDisplaceAnAvailableRoadAndSurvivesStitching() {
        val ferry = Track(lines.getValue(Strategy.SHORT).nodes, roads = Roads(unknownBoarding = true))
        val clear = lines.getValue(Strategy.MAIN)
        for (mode in Strategy.entries) {
            assertSame(clear, MeasuredRoutes(listOf(ferry, clear)).select(mode))
            assertSame(ferry, MeasuredRoutes(listOf(ferry)).select(mode))
        }
        assertTrue(joinTracks(listOf(ferry, Track(clear.nodes.reversed())), Provider.LOCAL).roads.unknownBoarding)
    }

    @Test fun aForbiddenBaselineDoesNotDiscardALegalRouteOrEnterTheCache() {
        val solver = RoutingCoordinator(Sender { _, _ -> error("network") }, { it.script }, { true },
            { Policy(strict = true) }, { false })
        for (mode in Strategy.entries) {
            val result = solver.route(plan.copy(mode = mode), { which, _ ->
                if (which != Strategy.MAIN) throw ForbiddenRoad()
                lines.getValue(which)
            }) { true }
            assertSame(lines.getValue(Strategy.MAIN), result.primary.line)
            assertNull(result.alternate)
        }
        assertThrows(ForbiddenRoad::class.java) {
            solver.route(plan, { _, _ -> throw ForbiddenRoad() }) { true }
        }
    }

    @Test fun repeatedStrategiesShareLocalWorkButNotDifferentMapsPolicyOrAvoidance() {
        var revision = mapOf("test" to 12L)
        var gate = Policy()
        val c = RoutingCoordinator(Sender { _, _ -> error("network") }, { it.script }, { true },
            { gate }, { true }, installed = { revision })
        var calls = 0
        val solver: LocalSolveWithNogos = { mode, _, _ -> calls++; lines.getValue(mode) }
        fun run(p: Plan) = c.routeWithNogos(p, solver) { true }.primary.line
        repeat(2) {
            for (mode in Strategy.entries) {
                val expected = if (mode == Strategy.SHORT) Strategy.SHORT else Strategy.MAIN
                assertSame(lines[expected], run(plan.copy(mode = mode)))
            }
        }
        assertEquals(3, calls)
        val avoided = plan.copy(avoid = listOf(AvoidPoint(point = Place(115.01, 28.01))))
        run(avoided)
        assertEquals(6, calls)
        gate = Policy(strict = true)
        run(avoided)
        assertEquals(9, calls)
        revision = mapOf("test" to 12L)
        run(avoided)
        assertEquals(12, calls)
        c.clearLocalCache()
        run(avoided)
        assertEquals(15, calls)
    }

    @Test fun bundledRoadNetworkSharesThreeNativeSolvesAcrossSixSwitches() {
        val engine = Engine(testEngineRoot)
        try {
            val c = RoutingCoordinator(Sender { _, _ -> error("network") }, { it.script }, { true },
                { Policy(strict = true) }, { false })
            val calls = mutableListOf<Strategy>()
            val solver: LocalSolve = { mode, points ->
                calls += mode
                engine.solve(0, mode, null, points)
            }
            val reference = mutableMapOf<Strategy, Track>()
            repeat(2) {
                for (mode in Strategy.entries) {
                    val actual = c.route(Plan.demo.copy(mode = mode), solver) { true }.primary.line
                    assertSame(reference.getOrPut(mode) { actual }, actual)
                }
            }
            val short = reference.getValue(Strategy.SHORT)
            val climb = reference.getValue(Strategy.CLIMB)
            assertEquals(listOf(Strategy.SHORT, Strategy.MAIN, Strategy.CLIMB), calls)
            for (line in reference.values) {
                assertTrue(short.meters <= line.meters)
                if (line.complete && climb.complete && line.unknownEdges.isEmpty() && climb.unknownEdges.isEmpty())
                    assertTrue(climb.ascent <= line.ascent)
            }
        } finally {
            engine.close()
        }
    }

    @Test fun cancelledWorkDoesNotPoisonCacheAndUnavailableAlternatesKeepFirstLine() {
        val c = RoutingCoordinator(Sender { _, _ -> error("network") }, { it.script }, { true },
            { Policy(zones = null) }, { true })
        var calls = 0
        val solver: LocalSolve = { mode, _ ->
            calls++
            if (mode != Strategy.SHORT) throw LocalRouteUnavailable()
            lines.getValue(mode)
        }
        assertThrows(CancellationException::class.java) { c.route(plan, solver) { calls == 0 } }
        assertEquals(1, calls)
        assertSame(lines[Strategy.SHORT], c.route(plan, solver) { true }.primary.line)
        assertEquals(4, calls)
    }
}
