package cn.meridian.pocket

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class OfflineRecoveryTest {
    @Test fun userPauseIsNeverClearedByConnectivityRoutingOrServiceEvents() {
        val paused = OfflineIntent.read("pause")
        assertEquals(OfflineIntent.PAUSE, paused)
        assertFalse(paused.allowRoads(automatic = true, routing = true))
        assertFalse(paused.allowMap(automatic = true))
        assertEquals(paused, paused.afterInterruption())
        assertTrue(OfflineIntent.read("requested").allowMap(automatic = false))
    }

    @Test fun mapGateAllowsRoadRepairButDoesNotOpenANewMapBatch() {
        val next = OfflineIntent.read("next")
        assertTrue(next.allowRoads(automatic = true, routing = false))
        assertTrue(next.allowRoads(automatic = false, routing = true))
        assertFalse(next.allowMap(automatic = true))
        assertFalse(next.allowMap(automatic = false))
        assertEquals(next, next.afterInterruption())
        assertTrue(OfflineCopy.label(OfflineRouteState(OfflineStateKind.NEXT_BATCH)).contains("点击继续下一批"))
    }

    @Test fun automaticRecoveryRespectsWifiPreferenceAndManualRequestSurvivesInterruption() {
        val automatic = OfflineIntent.read(null).afterInterruption()
        assertTrue(automatic.interrupted)
        assertFalse(automatic.allowMap(automatic = false))
        assertTrue(automatic.allowMap(automatic = true))
        val requested = OfflineIntent.REQUESTED.afterInterruption()
        assertTrue(requested.interrupted)
        assertTrue(OfflineIntent.read(requested.value).allowMap(automatic = false))
        assertEquals(requested, requested.afterInterruption())
        assertEquals(OfflineSource.NONE, offlineSource(false, true, false))
        assertEquals(OfflineSource.DESKTOP_ONLY, offlineSource(false, true, true))
        assertEquals(OfflineSource.NETWORK, offlineSource(true, true, true))
    }

    @Test fun foregroundServiceDenialKeepsWorkInTheVisibleApp() {
        assertFalse(shouldInterruptOffline(visible = true, background = false, downloading = true))
        assertFalse(shouldInterruptOffline(visible = false, background = true, downloading = true))
        assertFalse(shouldInterruptOffline(visible = false, background = false, downloading = false))
        assertTrue(shouldInterruptOffline(visible = false, background = false, downloading = true))
        val reasons = listOf(OfflineStateKind.INTERRUPTED, OfflineStateKind.PAUSED, OfflineStateKind.NEXT_BATCH)
        assertEquals(3, reasons.map { OfflineRouteState(it).caption }.distinct().size)
    }

    @Test fun pausedProgressCountsVerifiedFilesAndOnDiskPartOnce() {
        val names = listOf("a", "b")
        val local = offlineRoadProgress(names, mapOf("a" to 10L, "other" to 500L)) { if (it == "b") 4L else 200L }
        assertFalse(local.complete)
        assertEquals(14L, local.bytes)
        assertNull(local.percent)
        val resumed = offlineRoadTransfer(10, 4, 20, 0, "")
        assertEquals(local.bytes, resumed.bytes)
        assertEquals(30L, resumed.total)
        assertEquals(46, resumed.percent)
        val ready = offlineRoadProgress(names, mapOf("a" to 10L, "b" to 20L)) { error("verified file") }
        assertTrue(ready.complete)
        val saved = OfflinePart("底图", bytes = 123, count = 45, expected = 100)
        val paused = offlineSnapshot("route", ready, saved, OfflineStateKind.PAUSED)
        assertEquals(45, paused.progressPct)
        assertEquals(saved, paused.map)
        assertEquals("准备离线 45%", paused.copy(kind = OfflineStateKind.PREPARING).caption)
        assertEquals("离线待完成 · 等 Wi-Fi", paused.copy(kind = OfflineStateKind.NEEDS_WIFI).caption)
    }

    @Test fun interruptedBatchRestoresCountersAndRejectsLateResponses() {
        var bytes = 0L
        var tiles = 0
        val first = OfflineMapBudget.Batch { b, t -> bytes = b; tiles = t }
        first.charge(31_999_999, tile = true)
        assertTrue(bytes >= 31_999_999L)
        assertTrue(tiles >= 1)
        first.finish()
        assertEquals(31_999_999L, bytes)
        assertEquals(1, tiles)
        assertThrows(IOException::class.java) { first.charge(4096L) }
        val part = offlineMapPlan(listOf(Demo.start, Demo.finish)).single()
        val resumed = OfflineMapBudget.Batch(bytes, tiles)
        assertTrue(resumed.canStart(part))
        resumed.charge(1L)
        assertFalse(resumed.canStart(part))
        resumed.charge(10_000_000L)
        assertThrows(IOException::class.java) { resumed.charge(1L) }
        assertFalse(OfflineMapBudget.Batch(0L, 2_900).canStart(part))
        assertTrue(OfflineMapBudget.Batch().canStart(part))
    }
}
