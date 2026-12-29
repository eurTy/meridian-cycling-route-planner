package cn.meridian.pocket

import org.junit.Assert.*
import org.junit.Test

class RouteIssueTest {
    private fun stop(km: Double, bend: Boolean = false) =
        Pin(Place(Math.toDegrees(km * 1000.0 / 6371008.8), 0.0), shape = bend)

    @Test fun onlyTheOffendingVisibleLegIsNamed() {
        val route = Plan(listOf(stop(0.0), stop(150.0), stop(160.0, bend = true), stop(450.0)))
        val hint = routeDistanceHint(route).orEmpty()
        assertTrue(hint.contains("第 2 段"))
        assertTrue(hint.contains("300 km"))
        assertTrue(hint.contains("250 km"))
    }

    @Test fun multiLegDistanceAndRetracedBendsDoNotTriggerTheSingleLegLimit() {
        val route = Plan(listOf(stop(0.0), stop(170.0), stop(490.0, bend = true), stop(340.0)))
        assertNull(routeDistanceHint(route))
        assertNull(routeDistanceHint(route.withLegMode(1, Strategy.SHORT)))
        assertNull(routeDistanceHint(Plan(emptyList())))
        assertNull(routeDistanceHint(Plan(listOf(stop(0.0)))))
    }

    @Test fun thePreviewAllowsForRoadSnappingButDirectLegsCannotSnap() {
        val nearLimit = Plan(listOf(stop(0.0), stop(250.3)))
        assertNull(routeDistanceHint(nearLimit))
        assertNotNull(routeDistanceHint(nearLimit.copy(directLegs = setOf(0))))
        assertNotNull(routeDistanceHint(Plan(listOf(stop(0.0), stop(250.4)))))
    }

    private fun hint(
        issue: String = "", missing: Boolean = true, state: OfflineStateKind = OfflineStateKind.NEEDS_WIFI,
        active: Boolean = false, restricted: Boolean = false, preview: Boolean = false
    ) = routeIssueMessage(issue, missing, OfflineRouteState(state, 38), active, restricted, preview)

    @Test fun preparingPausedFullAndPrivateRequireDifferentGuidance() {
        val state = OfflineStateKind.PREPARING
        assertTrue(hint(state = state, active = true).contains("38%"))
        assertTrue(hint(state = OfflineStateKind.PAUSED).contains("暂停"))
        assertTrue(hint(state = OfflineStateKind.LOW_SPACE).contains("空间不足"))
        assertTrue(hint(restricted = true).contains("导入"))
        assertFalse(hint(restricted = true).contains("联网"))
        assertTrue(hint(issue = OfflineCopy.DEGRADED).contains("路网"))
    }

    @Test fun actualFailureIsNotMaskedByAnUnrelatedOfflineStatus() {
        val prohibited = "路段明确禁骑，请另选道路"
        assertEquals(prohibited, hint(prohibited, false, OfflineStateKind.PREPARING, active = true))
        assertEquals("请将路点移近道路", hint("请将准星移近道路", missing = false))
        assertEquals("请将准星移近道路", hint("请将准星移近道路", missing = false, preview = true))
        assertFalse(hint("网络Exception异常", false).contains("Exception"))
    }
}
