package cn.meridian.pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkMachineTest {

    @Test
    fun happyPathTransitionsToOnline() {
        var s = MachineSnapshot()
        assertEquals(LinkState.Unpaired, s.state)

        s = LinkMachine.reduce(s, LinkEvent.Paired, 100L)
        assertEquals(LinkState.Searching, s.state)

        s = LinkMachine.reduce(s, LinkEvent.ProbeOk("192.168.71.10", 48443), 200L)
        assertEquals(LinkState.Connecting("192.168.71.10", 48443), s.state)

        s = LinkMachine.reduce(s, LinkEvent.WsOpen, 300L)
        assertEquals(LinkState.Online("192.168.71.10", 48443, 300L), s.state)
        assertEquals(0, s.backoffIndex)

        s = LinkMachine.reduce(s, LinkEvent.SyncStart, 400L)
        assertEquals(LinkState.Syncing, s.state)

        s = LinkMachine.reduce(s, LinkEvent.SyncEnd, 500L)
        assertEquals(LinkState.Online("192.168.71.10", 48443, 300L), s.state)
    }

    @Test
    fun backoffSequenceIsZeroTwoFourEightSixteenThirtyThirty() {
        val expectedDelaysMs = listOf(0L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L)
        var s = LinkMachine.reduce(MachineSnapshot(), LinkEvent.Paired, 0L)
        var now = 1_000L

        for ((idx, expectedDelay) in expectedDelaysMs.withIndex()) {
            if (idx % 2 == 0) {
                s = LinkMachine.reduce(s, LinkEvent.ProbeOk("192.168.71.10", 48443), now)
                s = LinkMachine.reduce(s, LinkEvent.WsClosed, now)
            } else {
                s = LinkMachine.reduce(s, LinkEvent.ProbeFail, now)
            }
            val off = s.state as LinkState.Offline
            assertEquals(OfflineReason.NOT_FOUND, off.reason)
            assertEquals("step $idx delay mismatch", now + expectedDelay, off.nextRetryAtMs)
            now = off.nextRetryAtMs + 10L
            s = LinkMachine.reduce(s, LinkEvent.Tick(now), now)
            assertEquals(LinkState.Searching, s.state)
        }
    }

    @Test
    fun networkAvailableAndForegroundResetBackoff() {
        var s = LinkMachine.reduce(MachineSnapshot(), LinkEvent.Paired, 0L)
        // Advance backoff index several steps
        s = LinkMachine.reduce(s, LinkEvent.ProbeFail, 100L)
        s = LinkMachine.reduce(s, LinkEvent.ProbeFail, 200L)
        s = LinkMachine.reduce(s, LinkEvent.ProbeFail, 300L)
        assertTrue(s.backoffIndex >= 3)

        val netReset = LinkMachine.reduce(s, LinkEvent.NetworkAvailable, 400L)
        assertEquals(LinkState.Searching, netReset.state)
        assertEquals(0, netReset.backoffIndex)

        val fgReset = LinkMachine.reduce(s, LinkEvent.Foreground, 400L)
        assertEquals(LinkState.Searching, fgReset.state)
        assertEquals(0, fgReset.backoffIndex)

        val offlineNoNet = LinkMachine.reduce(
            MachineSnapshot(LinkState.Offline(OfflineReason.NO_NETWORK, Long.MAX_VALUE), backoffIndex = 4),
            LinkEvent.NetworkAvailable,
            500L
        )
        assertEquals(LinkState.Searching, offlineNoNet.state)
        assertEquals(0, offlineNoNet.backoffIndex)
    }

    @Test
    fun unauthorizedMovesAnyPairedStateToNeedsRepairAndOnlyPairedLeaves() {
        val states = listOf(
            LinkState.Searching,
            LinkState.Connecting("192.168.71.10", 48443),
            LinkState.Online("192.168.71.10", 48443, 10L),
            LinkState.Syncing,
            LinkState.Offline(OfflineReason.NOT_FOUND, 999L),
            LinkState.Offline(OfflineReason.NO_NETWORK, Long.MAX_VALUE)
        )
        for (st in states) {
            val repaired = LinkMachine.reduce(MachineSnapshot(st, backoffIndex = 3), LinkEvent.Unauthorized, 1000L)
            assertEquals("state=$st should enter NeedsRepair", LinkState.NeedsRepair, repaired.state)
        }

        val stuck = MachineSnapshot(LinkState.NeedsRepair)
        val ignoredEvents = listOf(
            LinkEvent.Unpaired,
            LinkEvent.CandidateFound("192.168.71.10", 48443),
            LinkEvent.ProbeOk("192.168.71.10", 48443),
            LinkEvent.ProbeFail,
            LinkEvent.WsOpen,
            LinkEvent.WsClosed,
            LinkEvent.NetworkAvailable,
            LinkEvent.NetworkLost,
            LinkEvent.Foreground,
            LinkEvent.Background,
            LinkEvent.SyncStart,
            LinkEvent.SyncEnd,
            LinkEvent.Tick(Long.MAX_VALUE)
        )
        for (ev in ignoredEvents) {
            assertEquals("NeedsRepair must ignore $ev", LinkState.NeedsRepair, LinkMachine.reduce(stuck, ev, 2000L).state)
        }

        val left = LinkMachine.reduce(stuck, LinkEvent.Paired, 3000L)
        assertEquals(LinkState.Searching, left.state)
        assertEquals(0, left.backoffIndex)
    }

    @Test
    fun subnetCandidatesExcludeNetworkBroadcastAndSelf() {
        val list = generateSubnetCandidates("192.168.71.174", 24)
        assertEquals(253, list.size)
        assertFalse(list.contains("192.168.71.0"))
        assertFalse(list.contains("192.168.71.255"))
        assertFalse(list.contains("192.168.71.174"))
        assertTrue(list.contains("192.168.71.1"))
        assertTrue(list.contains("192.168.71.254"))
    }

    @Test
    fun linkCopyContainsZeroBannedTerms() {
        val banned = listOf(
            ".meridian", ".rd5", "RD5", "WGS-84", "GCJ-02",
            "证书", "指纹", "SHA", "IP", "端口", "token",
            "mDNS", "HTTP", "Exception", "failed"
        )
        val states = listOf(
            LinkState.Unpaired,
            LinkState.Searching,
            LinkState.Connecting("192.168.71.10", 48443),
            LinkState.Online("192.168.71.10", 48443, 100L),
            LinkState.Syncing,
            LinkState.Offline(OfflineReason.NOT_FOUND, 1000L),
            LinkState.Offline(OfflineReason.NO_NETWORK, Long.MAX_VALUE),
            LinkState.NeedsRepair
        )
        for (st in states) {
            val copy = LinkCopy.label(st, "我的电脑")
            val short = LinkCopy.statusShort(st)
            for (word in banned) {
                assertFalse("Banned term '$word' found in '$copy' for $st", copy.contains(word, ignoreCase = true))
                assertFalse("Banned term '$word' found in '$short' for $st", short.contains(word, ignoreCase = true))
            }
        }
    }
}
