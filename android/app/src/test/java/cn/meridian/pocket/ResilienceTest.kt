package cn.meridian.pocket

import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.CancellationException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class ResilienceTest {
    private val plan = Plan(listOf(Pin(Demo.start), Pin(Demo.stop)))
    private val live = { true }
    private val profile = """{"profileid":"custom_fast"}"""
    private val geo = """{"features":[{"geometry":{"type":"LineString",
        "coordinates":[[115.84,28.654,18],[115.8983,28.685,22]]}}]}"""
    private val backup = "https://fallback.example.org/brouter"
    private val noLocal: LocalSolve = { _, _ -> error("Unexpected local solve") }
    private val local: LocalSolve = { _, pts -> Track(pts) }

    @Test fun deadlinesDependOnLocalCoverage() {
        for (covered in listOf(false, true)) {
            val seen = CopyOnWriteArrayList<Query>()
            val service = RoutingCoordinator(Sender { q, _ ->
                seen += q
                if (q.body != null) profile else geo
            }, { it.script }, { covered }, { Policy() }, live, preferLocal = false)
            assertEquals(Provider.ONLINE, service.route(plan, noLocal, live).primary.line.source)
            assertEquals(4, seen.size)
            assertEquals(2, seen.count { it.body != null && it.timeoutMs == (if (covered) 4500L else 10000L) })
            assertEquals(2, seen.count { it.body == null && it.timeoutMs == (if (covered) 3000L else 10000L) })
        }
    }

    @Test fun coldWarmupSingleFlightAndParallelStrategyRequests() {
        val started = CountDownLatch(2)
        val release = CountDownLatch(1)
        val parallel = CountDownLatch(2)
        val posts = AtomicInteger()
        val service = RoutingCoordinator(Sender { q, _ ->
            if (q.body != null) {
                assertTrue(q.params.isEmpty())
                posts.incrementAndGet()
                started.countDown()
                assertTrue(release.await(5, TimeUnit.SECONDS))
                profile
            } else {
                parallel.countDown()
                assertTrue("Baseline and strategy must overlap", parallel.await(5, TimeUnit.SECONDS))
                geo
            }
        }, { it.script }, { false }, { Policy() }, live)
        val io = Executors.newFixedThreadPool(2)
        try {
            val warming = io.submit { service.prewarm(plan.points, live) }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            val first = io.submit<ResultLine> { service.route(plan, noLocal, live) }
            release.countDown()
            warming.get(6, TimeUnit.SECONDS)
            assertEquals(Provider.ONLINE, first.get(6, TimeUnit.SECONDS).primary.line.source)
            service.prewarm(plan.points, live)
            service.route(plan.copy(mode = Strategy.CLIMB), noLocal, live)
            assertEquals(2, posts.get())
        } finally {
            release.countDown()
            io.shutdownNow()
        }
    }

    @Test fun warmupDoesNotSendPointsOrRunInPrivateMode() {
        for (gate in listOf(Policy(strict = true), Policy(zones = null),
            Policy(zones = listOf(Zone(Demo.stop, 100.0))), Policy())) {
            val c = RoutingCoordinator(Sender { _, _ -> error("Private upload") },
                { it.script }, { true }, { gate }, { gate != Policy() })
            c.prewarm(plan.points, live)
        }
    }

    @Test fun cancelledWarmupDoesNotPoisonNextRoute() {
        val offline = AtomicInteger(1)
        val c = RoutingCoordinator(Sender { q, _ ->
            if (offline.get() > 0) throw CancellationException()
            if (q.body != null) profile else geo
        }, { it.script }, { false }, { Policy() }, live)
        c.prewarm(plan.points, live)
        offline.set(0)
        assertEquals(Provider.ONLINE, c.route(plan, noLocal, live).primary.line.source)
    }

    @Test fun rateLimitedWarmupUsesBackupAndReusesItForForeground() {
        val seen = CopyOnWriteArrayList<Query>()
        val c = RoutingCoordinator(Sender { q, _ ->
            seen += q
            if (q.base.startsWith(PUBLIC_NODE)) throw WebError(403)
            if (q.body != null) profile else geo
        }, { it.script }, { false }, { Policy(backup = backup) }, live)
        c.prewarm(plan.points, live)
        assertTrue(seen.all { it.body != null })
        assertEquals(2, seen.count { it.base.startsWith(backup) })
        seen.clear()
        assertEquals(Provider.ONLINE, c.route(plan, noLocal, live).primary.line.source)
        assertEquals(listOf(backup,backup), seen.map { it.base })
    }

    @Test fun previewFailsOverAndNeverSendsToBackupAfterPolicyChanges() {
        val line = Track(plan.points)
        for (closeGate in listOf(true, false)) {
            val seen = mutableListOf<String>()
            var gate = Policy(backup = backup)
            val c = RoutingCoordinator(Sender { q, _ ->
                seen += q.base
                if (q.base.startsWith(PUBLIC_NODE)) {
                    if(closeGate) gate=gate.copy(strict=true)
                    throw SocketTimeoutException()
                }
                if (q.body != null) profile else geo
            }, { it.script }, { false }, { gate }, live)
            val preview={c.preview(line, plan, line.at(.5), noLocal, live)}
            if (closeGate) {
                assertThrows(MissingSegmentException::class.java) { preview() }
                assertEquals(1,seen.size)
            } else {
                assertEquals(Provider.ONLINE,preview().source)
                assertEquals(backup,seen.last())
            }
        }
    }

    @Test fun backupReuploadsAtOwnNodeForBothPostAndGetFailures() {
        for (failPost in listOf(false, true)) for (timeout in listOf(false, true)) {
            val seen = CopyOnWriteArrayList<Query>()
            val c = RoutingCoordinator(Sender { q, _ ->
                seen += q
                if (q.base.startsWith(PUBLIC_NODE)) {
                    if ((q.body != null) == failPost) {
                        if (timeout) throw SocketTimeoutException()
                        if (failPost) return@Sender """{"error":"rejected"}"""
                        throw WebError(503)
                    }
                    profile
                } else {
                    assertTrue(q.base.startsWith(backup))
                    if (q.body != null) """{"profileid":"custom_backup"}"""
                    else {
                        assertEquals("custom_backup", q.params["profile"])
                        geo
                    }
                }
            }, { it.script }, { false }, { Policy(backup = backup) }, live)
            assertEquals(Provider.ONLINE, c.route(plan, noLocal, live).primary.line.source)
            assertTrue(seen.first().base.startsWith(PUBLIC_NODE))
            assertEquals(2, seen.count { it.base.startsWith(backup) && it.body != null })
            assertEquals(2, seen.count { it.base == backup })
        }
    }

    @Test fun timeoutOfQuickAttemptDoesNotBlockAnOnlineOnlyAttempt() {
        var covered = true
        val c = RoutingCoordinator(Sender { q, _ ->
            if (q.timeoutMs < 8000) throw SocketTimeoutException()
            if (q.body != null) profile else geo
        }, { it.script }, { covered }, { Policy() }, live, preferLocal = false)
        assertEquals(Provider.LOCAL, c.route(plan, local, live).primary.line.source)
        covered = false
        assertEquals(Provider.ONLINE, c.route(plan, noLocal, live).primary.line.source)
    }

    @Test fun missingSegmentsIncludeIntermediateTilesButExcludeInstalledOnes() {
        val p = Plan(listOf(Pin(Place(114.9, 24.8)), Pin(Place(120.1, 24.7))))
        val tried = CopyOnWriteArrayList<String>()
        val c = RoutingCoordinator(Sender { q, _ -> tried += q.base; throw IOException() },
            { it.script }, { false }, { Policy(backup = backup) }, live,
            installed = { mapOf("E110_N20.rd5" to 80L) })
        val e = assertThrows(MissingSegmentException::class.java) { c.route(p, noLocal, live) }
        assertTrue(tried.any { it.startsWith(PUBLIC_NODE) } && tried.any { it.startsWith(backup) })
        assertEquals(setOf("E115_N20.rd5", "E120_N20.rd5"), e.requiredTiles.toSet())
        assertTrue(e.message!!.contains("E115_N20.rd5"))
    }

    @Test fun previewMissingRoadsWhileStrictNeverAttemptsBackup() {
        val c = RoutingCoordinator(Sender { _, _ -> error("Preview leaked") }, { it.script }, { false },
            { Policy(strict = true, backup = backup) }, live)
        val line = Track(plan.points)
        val e = assertThrows(MissingSegmentException::class.java) {
            c.preview(line, plan, line.at(.5), noLocal, live)
        }
        assertEquals(listOf("E115_N25.rd5"), e.requiredTiles)
    }

    @Test fun rateLimitAppliesAlsoAfterCoverageChanges() {
        var covered = true
        var now = 1000L
        val calls = AtomicInteger()
        val c = RoutingCoordinator(Sender { _, _ -> calls.incrementAndGet();throw WebError(429,2) },
            { it.script }, { covered }, { Policy() }, live, now = { now }, preferLocal = false)
        c.route(plan, local, live)
        val firstBatch = calls.get()
        covered = false
        assertThrows(MissingSegmentException::class.java) { c.route(plan,noLocal,live) }
        assertEquals(firstBatch, calls.get())
        now += 2000
        assertThrows(MissingSegmentException::class.java) { c.route(plan,noLocal,live) }
        assertTrue(calls.get()>firstBatch)
    }

    @Test fun amapHealthHasOnlySanitisedErrorsAndLatestSuccess() {
        val marker = "synthetic-value-must-not-appear"
        var reply = """{"status":"1","regeocode":{"addressComponent":{"city":"南昌市"}}}"""
        var state = AmapHealth()
        var tick=0L
        val provider = AmapGateway(Sender { q, _ ->
            assertFalse(q.toString().contains(marker))
            if (reply.isEmpty()) throw IOException(marker)
            reply
        }, { marker }, { true }, clock={tick+=2000;tick}, onHealth={ state=it })
        provider.reverse(Demo.start, live)
        val last = state.lastSuccessAt
        assertNotNull(last)
        for ((code, message) in listOf("10009" to "Key 类型错误", "10003" to "配额受限", "" to "连接或响应异常")) {
            reply=if(code.isEmpty())"" else """{"status":"0","infocode":"$code","info":"$marker"}"""
            val e=assertThrows(IOException::class.java) { provider.reverse(Demo.start, live) }
            assertTrue(state.message.contains(message))
            assertEquals(last,state.lastSuccessAt)
            assertFalse((e.toString() + state.toString()).contains(marker))
        }
        provider.resetHealth()
        assertNull(state.lastSuccessAt)
        assertNull(provider.reverse(Demo.start) { false })
        assertEquals(AmapHealth(),state)
    }
}
