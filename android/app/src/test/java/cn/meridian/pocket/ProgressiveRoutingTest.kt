package cn.meridian.pocket

import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class ProgressiveRoutingTest {
    private val denied = Sender { _, _ -> error("unexpected network") }
    private val plan = Plan(List(5) { Pin(Place(115.0 + it * .75, 28.0)) }, mode = Strategy.CLIMB)
    private val single = plan.copy(pins = plan.pins.take(2))
    private val pair = plan.copy(pins = plan.pins.take(3))
    private fun service() = RoutingCoordinator(denied, { it.script }, { true }, { Policy() }, { true })
    private fun geometry(mode: Strategy, points: List<Place>): Track {
        val a = points.first()
        val b = points.last()
        val shift = when (mode) { Strategy.MAIN -> .018; Strategy.CLIMB -> .009; Strategy.SHORT -> .0 }
        val height = when (mode) { Strategy.MAIN -> 30.0; Strategy.CLIMB -> 80.0; Strategy.SHORT -> 100.0 }
        val via = Place((a.lon + b.lon) / 2, a.lat + shift, height)
        return Track(listOf(a.copy(height = 10.0), via, b.copy(height = 10.0)),
            roads = Roads(main = if (mode == Strategy.MAIN) 70_000.0 else .0, known = 80_000.0))
    }

    @Test fun fourForegroundSolvesThenEightFillAllModesWithTheSameGeometryAsTheFullSearch() {
        val c = service()
        val called = mutableListOf<Pair<Strategy,List<Place>>>()
        val solve: LocalSolveWithNogos = { mode, points, _ ->
            called.add(mode to points)
            geometry(mode, points)
        }
        val shown = mutableListOf<Plan>()
        val quick = c.routeWithNogos(plan, solve, onlyRequested = true, onPrefix = { partial, track ->
            assertEquals(partial.legCount, called.size)
            assertNotNull(track.verifiedStopIndices(partial))
            assertEquals(plan.pins.take(partial.legCount + 1), partial.pins)
            shown.add(partial)
        }) { true }
        assertEquals(listOf(1, 2, 3), shown.map { it.legCount })
        assertTrue(quick.needsCompletion)
        assertEquals(List(4) { Strategy.CLIMB }, called.map { it.first })
        assertTrue(quick.primary.line.meters > MAX_LEG_METERS)
        val full = requireNotNull(c.completeLocally(quick.primary.plan, solve) { true })
        assertFalse(full.needsCompletion)
        assertEquals(12, called.size)
        assertEquals(12, called.distinct().size)
        assertTrue(full.primary.line.ascent < quick.primary.line.ascent)
        assertEquals(Strategy.entries.toSet(), full.ranked.keys)
        for (mode in Strategy.entries) {
            val target = plan.copy(mode = mode)
            val original = service().route(target, ::geometry) { true }.primary.line
            val ranked = full.ranked.getValue(mode)
            assertEquals(original.nodes, ranked.nodes)
            assertNotNull(ranked.verifiedStopIndices(target))
            val cached = c.routeWithNogos(target, solve, onlyRequested = true) { true }
            assertFalse(cached.needsCompletion)
            assertEquals(original.nodes, cached.primary.line.nodes)
        }
        assertEquals(12, called.size)
    }

    @Test fun eachModeRepairsItsOwnSeamWithoutRecomputingUnchangedLegs() {
        val c = service()
        val stop = pair.points[1]
        val shifted = stop.copy(lat = stop.lat + .0003)
        val calls = mutableListOf<Pair<Strategy,List<Place>>>()
        val solve: LocalSolveWithNogos = { mode, points, _ ->
            calls.add(mode to points)
            val first = points.last() == stop
            val ends = if (first && mode == Strategy.MAIN) listOf(points.first(), shifted) else points
            geometry(mode, ends)
        }
        val target = pair.copy(mode = Strategy.SHORT)
        c.routeWithNogos(target, solve, onlyRequested = true) { true }
        val full = requireNotNull(c.completeLocally(target, solve) { true })
        assertEquals(Strategy.entries.toSet(), full.ranked.keys)
        val main = full.ranked.getValue(Strategy.MAIN)
        val seam = main.nodes[main.verifiedBreaks!!.single()]
        assertEquals(0.0, seam.distance(shifted), .1)
        assertNotNull(main.verifiedStopIndices(target))
        assertEquals(9, calls.size)
        assertEquals(9, calls.distinct().size)
    }

    @Test fun cancellationAfterFirstVerifiedPrefixStopsLaterLegs() {
        val calls = AtomicInteger()
        var active = true
        val solve: LocalSolveWithNogos = { mode, points, _ -> calls.incrementAndGet(); geometry(mode, points) }
        assertThrows(CancellationException::class.java) {
            service().routeWithNogos(plan, solve, onlyRequested = true, onPrefix = { _, _ ->
                active = false
            }) { active }
        }
        assertEquals(1, calls.get())
    }

    @Test fun missingCoverageAndLocalFailureInBackgroundNeverUseTheNetwork() {
        var covered = true
        val c = RoutingCoordinator(denied, { error("profile upload") }, { covered }, { Policy() }, { true })
        val solve: LocalSolveWithNogos = { mode, points, _ -> geometry(mode, points) }
        c.routeWithNogos(single, solve, onlyRequested = true) { true }
        covered = false
        assertNull(c.completeLocally(single, { _, _, _ -> error("missing tile") }) { true })
        covered = true
        assertNull(c.completeLocally(single, { _, _, _ -> throw LocalRouteUnavailable() }) { true })
    }

    @Test fun changesToRevisionPolicyOrGenerationDiscardOngoingWork() {
        for (cause in 0..2) {
            var maps = mapOf("area" to 10L)
            var policy = Policy()
            val c = RoutingCoordinator(denied, { it.script }, { true }, { policy }, { true }, installed = { maps })
            val solve: LocalSolveWithNogos = { mode, points, _ -> geometry(mode, points) }
            c.routeWithNogos(single, solve, onlyRequested = true) { true }
            assertThrows(CancellationException::class.java) {
                c.completeLocally(single, { mode, points, _ ->
                    when (cause) {
                        0 -> maps = mapOf("area" to 10L)
                        1 -> policy = Policy(strict = true)
                        else -> c.clearLocalCache()
                    }
                    geometry(mode, points)
                }) { true }
            }
            val retry = AtomicInteger()
            c.routeWithNogos(single, { mode, points, _ ->
                retry.incrementAndGet()
                geometry(mode, points)
            }, onlyRequested = true) { true }
            assertEquals(1, retry.get())
        }
    }

    @Test fun simultaneousColdRequestsShareTheSameLocalProfile() {
        val c = service()
        val attempts = AtomicInteger()
        val ready = CountDownLatch(2)
        val running = CountDownLatch(1)
        val release = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val jobs = List(2) {
                pool.submit<ResultLine> {
                    ready.countDown()
                    c.routeWithNogos(single, { mode, points, _ ->
                        attempts.incrementAndGet()
                        running.countDown()
                        assertTrue(release.await(4, TimeUnit.SECONDS))
                        geometry(mode, points)
                    }, onlyRequested = true) { true }
                }
            }
            assertTrue(ready.await(4, TimeUnit.SECONDS))
            assertTrue(running.await(4, TimeUnit.SECONDS))
            release.countDown()
            val lines = jobs.map { it.get(4, TimeUnit.SECONDS).primary.line }
            assertSame(lines[0], lines[1])
            assertEquals(1, attempts.get())
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
    }

    @Test fun onlineFirstLineUsesOnlyTheSelectedProfileAndRechecksPolicyForCompletion() {
        val gets = AtomicInteger()
        var policy = Policy()
        val c = RoutingCoordinator(Sender { query, _ ->
            if (query.body != null) """{"profileid":"custom_ready"}""" else {
                gets.incrementAndGet()
                val coords = query.params.getValue("lonlats").split('|').joinToString(",") { "[$it,18]" }
                """{"features":[{"geometry":{"type":"LineString","coordinates":[$coords]}}]}"""
            }
        }, { it.script }, { false }, { policy }, { true })
        val result = c.routeWithNogos(pair, { _, _, _ -> error("unexpected local solve") },
            onlyRequested = true) { true }
        assertTrue(result.needsCompletion)
        assertEquals(2, gets.get())
        assertEquals(Provider.ONLINE, result.primary.line.source)
        policy = Policy(strict = true)
        assertNull(result.finishOnline!! { true })
        assertEquals(2, gets.get())
        policy = Policy()
        val filled = result.finishOnline!! { true }
        assertEquals(Strategy.entries.toSet(), filled!!.ranked.keys)
        assertEquals(6, gets.get())
        assertFalse(c.routeWithNogos(pair,{ _,_,_->error("unexpected local solve") },
            onlyRequested=true){true}.needsCompletion)
        assertEquals(6,gets.get())
    }

    @Test fun comparisonDoesNotSwitchServersOrSendANewPointAfterTheInitialRequest() {
        val calls = AtomicInteger()
        val backup = "https://backup.example.org/brouter"
        val c = RoutingCoordinator(Sender { query, _ ->
            assertFalse(query.base.startsWith(backup))
            if (query.body != null) """{"profileid":"custom_ready"}""" else {
                if (calls.incrementAndGet() > 1) throw java.io.IOException("offline")
                val coords = query.params.getValue("lonlats").split('|').joinToString(",") { "[$it,18]" }
                """{"features":[{"geometry":{"type":"LineString","coordinates":[$coords]}}]}"""
            }
        }, { it.script }, { false }, { Policy(backup=backup) }, { true })
        val result = c.routeWithNogos(single,{_,_,_->error("local")},onlyRequested=true){true}
        assertNull(result.finishOnline!! { false })
        assertEquals(1,calls.get())
        assertNull(result.finishOnline!! { true })
        assertTrue(calls.get() in 2..3)
    }

    @Test fun unconfirmedFerryAndForbiddenRoadWaitForALegalAlternative() {
        for (forbidden in listOf(true, false)) {
            val c = service()
            val result = c.routeWithNogos(single, { mode, points, _ ->
                if (mode == Strategy.CLIMB && forbidden) throw ForbiddenRoad()
                val line = geometry(mode, points)
                if (mode != Strategy.CLIMB) line else Track(line.nodes, roads = Roads(unknownBoarding = true))
            }, onlyRequested = true) { true }
            assertFalse(result.needsCompletion)
            assertFalse(result.primary.line.roads.unknownBoarding)
            assertEquals(geometry(Strategy.MAIN, single.points).nodes, result.primary.line.nodes)
        }
    }
}
