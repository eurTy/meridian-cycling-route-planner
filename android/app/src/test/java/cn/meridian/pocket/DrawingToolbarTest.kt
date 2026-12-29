package cn.meridian.pocket

import cn.meridian.pocket.DrawingAction.*
import org.junit.Assert.*
import org.junit.Test

class DrawingToolbarTest {
    @Test fun bothOrientationsFitTheNarrowestDrawingRowWithFullTouchTargets() {
        val bools = listOf(true, false)
        assertTrue(DRAWING_TOOL_DP >= 48)
        for (manual in bools) for (preview in bools) for (pins in bools)
            for (route in bools) for (busy in bools) for (issue in bools) {
                val tools = drawingActions(manual, preview, pins, route, busy, issue)
                assertEquals(tools.distinct(), tools)
                assertTrue(tools.size * DRAWING_TOOL_DP + 2 <= 252)
            }
    }

    @Test fun errorsReplaceTheListSlotEvenWhenTheOldRouteWasKept() {
        val error = drawingActions(false, false, true, false, false, true)
        assertEquals(listOf(POINT, PLACE, FREEHAND, ISSUE, MORE), error)
        val retained = drawingActions(false, false, true, true, false, true)
        assertEquals(listOf(POINT, CROSSHAIR, FREEHAND, ISSUE, MORE), retained)
        val ready = drawingActions(false, false, true, true, false, false)
        assertEquals(listOf(POINT, CROSSHAIR, FREEHAND, PINS, MORE), ready)
    }

    @Test fun emptyMapOffersPointAndExplicitCrosshairConfirmation() {
        assertEquals(listOf(POINT, PLACE, FREEHAND, PINS, MORE), drawingActions(false, false, false, false, false, false))
        assertEquals(listOf(CANCEL, APPLY), drawingActions(false, true, false, false, false, false))
        assertEquals("最短", Plan.demo.copy(mode = Strategy.SHORT).shortStrategyLabel())
        assertEquals("大路", Plan.demo.copy(mode = Strategy.MAIN).shortStrategyLabel())
        assertEquals("少爬", Plan.demo.copy(mode = Strategy.CLIMB).shortStrategyLabel())
        assertEquals("混合", Plan.demo.copy(legModes = listOf(Strategy.MAIN, Strategy.SHORT)).shortStrategyLabel())
    }

    @Test fun manualConnectionAndDetourRemainCancelableAndDoNotAddDuplicateActions() {
        assertEquals(listOf(CANCEL, APPLY), drawingActions(true, false, true, true, false, true))
        assertEquals(listOf(CANCEL, PROGRESS, APPLY), drawingActions(false, true, true, true, true, true))
        assertEquals(listOf(CANCEL, ISSUE, APPLY), drawingActions(false, true, true, true, false, true))
    }
}
