package cn.meridian.pocket

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class OnlineCandidateCacheTest {
    private val plan = Plan(listOf(Pin(Demo.start), Pin(Demo.stop)), mode = Strategy.SHORT)
    private val noLocal: LocalSolve = { _, _ -> error("unexpected local solve") }
    private val profile = """{"profileid":"custom_demo"}"""
    private fun response(q: Query): String {
        if (q.body != null) return profile
        val coords = q.params.getValue("lonlats").split('|').joinToString(",") { "[$it,18]" }
        return """{"features":[{"geometry":{"type":"LineString","coordinates":[$coords]}}]}"""
    }

    private val measured = Plan(listOf(Pin(Place(115.0,28.0)),Pin(Place(115.1,28.0))))
    private fun terrain(offset: Double, rise: Int, tags: String = "highway=residential") = """
        {"features":[{"geometry":{"type":"LineString","coordinates":[
        [115,28,10],[115.05,${28 + offset},${10 + rise}],[115.1,28,10]]},
        "properties":{"messages":[[],[115100000,28000000,10,1000,0,0,0,0,0,"$tags"]]}}]}
    """

    @Test fun laterProfilesImproveEarlierSelectionsWithoutExtraRequests() {
        val sent = CopyOnWriteArrayList<Query>()
        val service = RoutingCoordinator(Sender { q, _ ->
            sent += q
            if (q.body != null) profile else when (q.params["profile:roadplan_strategy"]) {
                "0" -> terrain(.004, 90)
                "2" -> terrain(.008, 70)
                else -> terrain(.0, 30, "highway=primary")
            }
        }, { it.script }, { false }, { Policy() }, { true })
        fun line(mode: Strategy) = service.route(measured.copy(mode = mode), noLocal) { true }.primary.line
        assertEquals(70, line(Strategy.CLIMB).ascent)
        assertEquals(2, sent.count { it.body == null })
        assertEquals(1, sent.count { it.body != null })
        val history = StrategyHistory()
        val climbPlan = measured.copy(mode = Strategy.CLIMB)
        history.remember(Board(climbPlan, line(Strategy.CLIMB)), Policy())
        val result = service.route(measured.copy(mode = Strategy.MAIN), noLocal) { true }
        val road = result.primary.line
        val latest = Board(result.primary.plan, road)
        history.remember(latest, Policy(), result.ranked)
        assertSame(road, history.recall(latest, climbPlan, Policy())!!.route)
        assertSame(road, history.recall(latest, measured.copy(mode = Strategy.SHORT), Policy())!!.route)
        assertEquals(30, road.ascent)
        assertSame(road, line(Strategy.CLIMB))
        assertSame(road, line(Strategy.SHORT))
        assertEquals(3, sent.count { it.body == null })
        assertEquals(2, sent.count { it.body != null })
    }

    @Test fun optionalProfileMustMatchCurrentScriptAndPrivacyPolicy() {
        val gets = AtomicInteger()
        var gate = Policy()
        var roadScript = "old-road"
        val service = RoutingCoordinator(Sender { q, _ ->
            if (q.body != null) profile else {
                gets.incrementAndGet()
                when (q.params["profile:roadplan_strategy"]) {
                    "0" -> terrain(.0, 90)
                    "2" -> terrain(.004, 70)
                    else -> terrain(.008, 30, "highway=primary")
                }
            }
        }, { if (it == Strategy.MAIN) roadScript else it.script }, { false }, { gate }, { true })
        fun line(mode: Strategy) = service.route(measured.copy(mode = mode), noLocal) { true }.primary.line
        val road = line(Strategy.MAIN)
        roadScript = "new-road"
        assertEquals(70, line(Strategy.CLIMB).ascent)
        roadScript = "old-road"
        assertSame(road, line(Strategy.CLIMB))
        assertEquals(3, gets.get())
        gate = Policy(zones = listOf(Zone(Demo.finish, 20.0)))
        assertEquals(70, line(Strategy.CLIMB).ascent)
        assertEquals(5, gets.get())
    }

    @Test fun unknownPortalGradesAndExcessiveDetoursCannotWinFromCache() {
        for (road in listOf(
            terrain(.008, 0, "highway=primary roadplan:portal_grade_unknown=1"),
            terrain(.03, 0, "highway=primary")
        )) {
            val service = RoutingCoordinator(Sender { q, _ ->
                if (q.body != null) profile else when (q.params["profile:roadplan_strategy"]) {
                    "0" -> terrain(.0, 90)
                    "2" -> terrain(.004, 70)
                    else -> road
                }
            }, { it.script }, { false }, { Policy() }, { true })
            service.route(measured, noLocal) { true }
            val best = service.route(measured.copy(mode = Strategy.CLIMB), noLocal) { true }.primary.line
            assertEquals(70, best.ascent)
            assertFalse(best.partialElevation)
        }
    }

    @Test fun forbiddenCandidateDoesNotCancelLegalPeerAndOutranksLengthFailure() {
        val blocked = terrain(.0, 10, "highway=primary bicycle=no")
        for (legal in listOf(true, false)) {
            val service = RoutingCoordinator(Sender { q, _ ->
                when {
                    q.body != null -> profile
                    q.params["profile:roadplan_strategy"] == "0" -> blocked
                    legal -> terrain(.004, 40)
                    else -> terrain(2.0, 40)
                }
            }, { it.script }, { false }, { Policy() }, { true })
            fun solve() = service.route(measured, noLocal) { true }
            if (legal) assertEquals(40, solve().primary.line.ascent)
            else assertThrows(ForbiddenRoad::class.java) { solve() }
        }
    }

    @Test fun savedScriptsAvoidUploadOnRelaunchAndRecoverOnceIfTheNodeForgotThem() {
        val saved = object : ProfileIds {
            val values = mutableMapOf<String,String?>()
            override fun lookup(key: String) = values[key]
            override fun put(key: String, name: String?) { values[key] = name }
        }
        val sent = CopyOnWriteArrayList<Query>()
        var expired = false
        val service = Sender { q, _ ->
            sent += q
            if (expired && q.body == null) {
                expired = false
                throw WebError(404)
            }
            response(q)
        }
        fun boot() = RoutingCoordinator(service, { it.script }, { false }, { Policy() }, { true }, profileIds = saved)
        boot().route(plan, noLocal) { true }
        assertEquals(1, saved.values.size)
        assertTrue(saved.values.keys.single().matches(Regex("[0-9a-f]{64}")))
        boot().route(plan, noLocal) { true }
        assertEquals(1, sent.count { it.body != null })
        expired = true
        boot().route(plan, noLocal) { true }
        assertEquals(2, sent.count { it.body != null })
        assertEquals(4, sent.count { it.body == null })
    }

    @Test fun onlineLookaheadOverlapsTwoSegmentsAndPreservesTheirOrder() {
        val start = CountDownLatch(2)
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val service = RoutingCoordinator(Sender { q, permit ->
            assertTrue(permit())
            if (q.body == null) {
                val n = active.incrementAndGet()
                peak.updateAndGet { maxOf(it, n) }
                start.countDown()
                assertTrue(start.await(3, TimeUnit.SECONDS))
                active.decrementAndGet()
            }
            response(q)
        }, { it.script }, { false }, { Policy() }, { true }, overlapOnline = true)
        val three = plan.copy(pins = plan.pins + Pin(Demo.finish))
        val result = service.route(three, noLocal) { true }.primary.line
        assertEquals(2, peak.get())
        assertEquals(three.points.map { it.copy(height=18.0) }, result.nodes)
    }

    @Test fun switchesRequestOnlyTheMissingProfileAndEditingKeepsUnaffectedLegs() {
        val sent = CopyOnWriteArrayList<Query>()
        val service = RoutingCoordinator(Sender { q, _ -> sent += q; response(q) },
            { it.script }, { false }, { Policy() }, { true })
        val multi = plan.copy(pins = plan.pins + Pin(Demo.finish), mode = Strategy.MAIN)
        fun solve(p: Plan) = service.route(p, noLocal) { true }
        solve(multi)
        assertEquals(4, sent.count { it.body == null })
        solve(multi.copy(mode = Strategy.CLIMB))
        assertEquals(6, sent.count { it.body == null })
        assertEquals(2, sent.count { it.params["profile:roadplan_strategy"] == "0" })
        assertEquals(2, sent.count { it.params["profile:roadplan_strategy"] == "2" })
        solve(multi.copy(pins = plan.pins + Pin(Demo.detour)))
        assertEquals(8, sent.count { it.body == null })
        assertEquals(2, sent.count { it.body != null })
    }

    @Test fun expiresAndInvalidatesForPolicyProfileAvoidanceAndRetry() {
        val gets = AtomicInteger()
        var now = 5000L
        var gate = Policy()
        var script = "a"
        val service = RoutingCoordinator(Sender { q, _ ->
            if (q.body == null) gets.incrementAndGet()
            response(q)
        }, { script }, { false }, { gate }, { true }, now = { now })
        fun solve(p: Plan = plan) = service.route(p, noLocal) { true }
        solve(); solve()
        assertEquals(1, gets.get())
        now += 180_000L
        solve()
        script = "b"
        solve()
        gate = Policy(zones = listOf(Zone(Demo.finish, 50.0)))
        solve()
        val avoided = plan.copy(avoid = listOf(AvoidPoint(point = Demo.detour)))
        solve(avoided); solve(avoided)
        assertEquals(5, gets.get())
        service.clearLocalCache()
        solve(avoided)
        assertEquals(6, gets.get())
        gate = Policy(strict = true)
        assertThrows(MissingSegmentException::class.java) { solve(avoided) }
        assertEquals(6, gets.get())
    }

    @Test fun malformedPrimaryNeverPollutesRecoveryAndBackupHasItsOwnKey() {
        val backup = "https://fallback.example.org/brouter"
        val calls = CopyOnWriteArrayList<String>()
        var reject = true
        val service = RoutingCoordinator(Sender { q, _ ->
            if (q.body == null) calls += q.base
            if (q.body == null && q.base == PUBLIC_NODE && reject) "{}" else response(q)
        }, { it.script }, { false }, { Policy(backup = backup) }, { true })
        repeat(2) { service.route(plan, noLocal) { true } }
        reject = false
        repeat(2) { service.route(plan, noLocal) { true } }
        assertEquals(listOf(PUBLIC_NODE, backup, PUBLIC_NODE, PUBLIC_NODE), calls)
    }

    @Test fun parallelRequestsShareOneSolveAndNeverOccupyMoreThanTwoSlots() {
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val gets = AtomicInteger()
        val start = CountDownLatch(1)
        val parallel = CountDownLatch(2)
        val service = RoutingCoordinator(Sender { q, _ ->
            val n = active.incrementAndGet()
            peak.updateAndGet { maxOf(it, n) }
            try {
                if (q.body == null) {
                    gets.incrementAndGet()
                    parallel.countDown()
                    assertTrue(parallel.await(4, TimeUnit.SECONDS))
                }
                response(q)
            } finally { active.decrementAndGet() }
        }, { it.script }, { false }, { Policy() }, { true })
        val pool = Executors.newFixedThreadPool(6)
        try {
            val jobs = List(6) { i ->
                pool.submit<ResultLine> {
                    start.await()
                    val end = Demo.stop.copy(lon = Demo.stop.lon + i % 3 * .001)
                    service.route(plan.copy(pins = listOf(plan.pins.first(), Pin(end))), noLocal) { true }
                }
            }
            start.countDown()
            for (job in jobs) assertEquals(Provider.ONLINE, job.get(6, TimeUnit.SECONDS).primary.line.source)
            assertEquals(2, peak.get())
            assertEquals(3, gets.get())
        } finally { pool.shutdownNow() }
    }

    @Test fun baselineStartsWithoutWaitingForIndependentProfile() {
        val baseline = CountDownLatch(1)
        val service = RoutingCoordinator(Sender { q, _ ->
            if (q.body == Strategy.MAIN.script) assertTrue(baseline.await(4, TimeUnit.SECONDS))
            if (q.params["profile:roadplan_strategy"] == "0") baseline.countDown()
            response(q)
        }, { it.script }, { false }, { Policy() }, { true })
        assertEquals(Provider.ONLINE, service.route(plan.copy(mode = Strategy.MAIN), noLocal) { true }.primary.line.source)
    }
}
