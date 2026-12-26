package cn.meridian.pocket

import org.junit.Assert.*
import org.junit.Test

class GlassThemeTest {
    @Test fun drawerDetentsMatchProportions() {
        val peek = DrawerMath.peekDp()
        assertTrue("Peek must be within 100..120dp, got $peek", peek in 100f..120f)
        val maxH = 800f
        val half = DrawerMath.halfDp(maxH)
        val exp = DrawerMath.expandedDp(maxH)
        assertEquals(336f, half, 1f)
        assertEquals(600f, exp, 1f)
        assertTrue(peek < half && half < exp)
    }

    @Test fun drawerSettleRespectsVelocityAndNearest() {
        val peek = 112f
        val half = 336f
        val exp = 600f
        // Fast upward flick from Peek -> Half
        assertEquals(DrawerDetent.HALF, DrawerMath.settleDetent(180f, -600f, peek, half, exp))
        // Fast upward flick from Half -> Expanded
        assertEquals(DrawerDetent.EXPANDED, DrawerMath.settleDetent(380f, -600f, peek, half, exp))
        // Fast downward flick from Expanded -> Half
        assertEquals(DrawerDetent.HALF, DrawerMath.settleDetent(520f, 600f, peek, half, exp))
        // Fast downward flick from Half -> Peek
        assertEquals(DrawerDetent.PEEK, DrawerMath.settleDetent(260f, 600f, peek, half, exp))
        // Slow release snaps to nearest detent
        assertEquals(DrawerDetent.PEEK, DrawerMath.settleDetent(190f, 0f, peek, half, exp))
        assertEquals(DrawerDetent.HALF, DrawerMath.settleDetent(310f, 0f, peek, half, exp))
        assertEquals(DrawerDetent.EXPANDED, DrawerMath.settleDetent(510f, 0f, peek, half, exp))
    }

    @Test fun tapCycleDetents() {
        assertEquals(DrawerDetent.HALF, DrawerMath.nextTapDetent(DrawerDetent.PEEK))
        assertEquals(DrawerDetent.EXPANDED, DrawerMath.nextTapDetent(DrawerDetent.HALF))
        assertEquals(DrawerDetent.PEEK, DrawerMath.nextTapDetent(DrawerDetent.EXPANDED))
    }

    @Test fun doubleBackGuardWindow() {
        assertFalse(DrawerMath.shouldExitOnDoubleBack(1000L, 0L))
        assertTrue(DrawerMath.shouldExitOnDoubleBack(2200L, 1000L))
        assertTrue(DrawerMath.shouldExitOnDoubleBack(2500L, 1000L))
        assertFalse(DrawerMath.shouldExitOnDoubleBack(2600L, 1000L))
    }
}
