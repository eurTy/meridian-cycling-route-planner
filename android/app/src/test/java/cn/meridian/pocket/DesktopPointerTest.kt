package cn.meridian.pocket

import android.view.KeyEvent
import org.junit.Assert.*
import org.junit.Test

class DesktopPointerTest {
    @Test fun grabOffsetPreventsPinJump() {
        val (ox, oy) = DesktopPointerMath.preserveGrabOffset(pinScreenX = 500f, pinScreenY = 800f, downX = 488f, downY = 812f)
        assertEquals(12f, ox, 1e-4f)
        assertEquals(-12f, oy, 1e-4f)
        val (tx, ty) = DesktopPointerMath.applyGrabOffset(pointerX = 600f, pointerY = 900f, offsetX = ox, offsetY = oy)
        assertEquals(612f, tx, 1e-4f)
        assertEquals(888f, ty, 1e-4f)
    }

    @Test fun leftClickMatchesDesktopSemantics() {
        assertEquals(LeftClickAction.NONE, DesktopPointerMath.resolveLeftClick(0, isDoubleClick = false, hitAlternative = false, hitRoute = false, hitPin = false))
        assertEquals(LeftClickAction.ADD_START, DesktopPointerMath.resolveLeftClick(0, isDoubleClick = true, hitAlternative = false, hitRoute = false, hitPin = false))
        assertEquals(LeftClickAction.APPEND_WAYPOINT, DesktopPointerMath.resolveLeftClick(1, isDoubleClick = false, hitAlternative = false, hitRoute = false, hitPin = false))
        assertEquals(LeftClickAction.NONE, DesktopPointerMath.resolveLeftClick(1, isDoubleClick = true, hitAlternative = false, hitRoute = false, hitPin = false))
        assertEquals(LeftClickAction.NONE, DesktopPointerMath.resolveLeftClick(2, isDoubleClick = false, hitAlternative = false, hitRoute = true, hitPin = false))
        assertEquals(LeftClickAction.SWAP_ALT, DesktopPointerMath.resolveLeftClick(2, isDoubleClick = false, hitAlternative = true, hitRoute = false, hitPin = false))
    }

    @Test fun keyboardShortcutsMatchDesktop() {
        assertEquals(DesktopShortcut.UNDO, DesktopPointerMath.resolveShortcut(KeyEvent.KEYCODE_Z, isCtrl = true, isShift = false))
        assertEquals(DesktopShortcut.REDO, DesktopPointerMath.resolveShortcut(KeyEvent.KEYCODE_Y, isCtrl = true, isShift = false))
        assertEquals(DesktopShortcut.REDO, DesktopPointerMath.resolveShortcut(KeyEvent.KEYCODE_Z, isCtrl = true, isShift = true))
        assertEquals(DesktopShortcut.RESET_NORTH, DesktopPointerMath.resolveShortcut(KeyEvent.KEYCODE_N, isCtrl = false, isShift = false))
        assertEquals(DesktopShortcut.RESET_PITCH, DesktopPointerMath.resolveShortcut(KeyEvent.KEYCODE_U, isCtrl = false, isShift = false))
        assertEquals(DesktopShortcut.TOGGLE_FULLSCREEN, DesktopPointerMath.resolveShortcut(KeyEvent.KEYCODE_F, isCtrl = false, isShift = false))
        assertEquals(DesktopShortcut.TOGGLE_FULLSCREEN, DesktopPointerMath.resolveShortcut(KeyEvent.KEYCODE_F, isCtrl = false, isShift = true))
        assertEquals(DesktopShortcut.TOGGLE_FREEHAND, DesktopPointerMath.resolveShortcut(KeyEvent.KEYCODE_M, isCtrl = false, isShift = false))
        assertEquals(DesktopShortcut.ESCAPE, DesktopPointerMath.resolveShortcut(KeyEvent.KEYCODE_ESCAPE, isCtrl = false, isShift = false))
        assertEquals(DesktopShortcut.ZOOM_IN, DesktopPointerMath.resolveShortcut(KeyEvent.KEYCODE_EQUALS, isCtrl = false, isShift = false))
        assertEquals(DesktopShortcut.ZOOM_IN, DesktopPointerMath.resolveShortcut(KeyEvent.KEYCODE_EQUALS, isCtrl = false, isShift = true))
        assertEquals(DesktopShortcut.ZOOM_IN, DesktopPointerMath.resolveShortcut(KeyEvent.KEYCODE_PLUS, isCtrl = false, isShift = false))
        assertEquals(DesktopShortcut.ZOOM_IN, DesktopPointerMath.resolveShortcut(KeyEvent.KEYCODE_NUMPAD_ADD, isCtrl = false, isShift = false))
        assertEquals(DesktopShortcut.ZOOM_OUT, DesktopPointerMath.resolveShortcut(KeyEvent.KEYCODE_MINUS, isCtrl = false, isShift = false))
        assertEquals(DesktopShortcut.ZOOM_OUT, DesktopPointerMath.resolveShortcut(KeyEvent.KEYCODE_NUMPAD_SUBTRACT, isCtrl = false, isShift = false))
        assertEquals(DesktopShortcut.PAN_UP, DesktopPointerMath.resolveShortcut(KeyEvent.KEYCODE_DPAD_UP, isCtrl = false, isShift = false))
        assertEquals(DesktopShortcut.PAN_DOWN, DesktopPointerMath.resolveShortcut(KeyEvent.KEYCODE_DPAD_DOWN, isCtrl = false, isShift = false))
        assertEquals(DesktopShortcut.PAN_LEFT, DesktopPointerMath.resolveShortcut(KeyEvent.KEYCODE_DPAD_LEFT, isCtrl = false, isShift = false))
        assertEquals(DesktopShortcut.PAN_RIGHT, DesktopPointerMath.resolveShortcut(KeyEvent.KEYCODE_DPAD_RIGHT, isCtrl = false, isShift = false))
        assertEquals(DesktopShortcut.PAN_UP, DesktopPointerMath.resolveShortcut(KeyEvent.KEYCODE_W, isCtrl = false, isShift = false))
        assertEquals(DesktopShortcut.PAN_DOWN, DesktopPointerMath.resolveShortcut(KeyEvent.KEYCODE_S, isCtrl = false, isShift = false))
        assertEquals(DesktopShortcut.PAN_LEFT, DesktopPointerMath.resolveShortcut(KeyEvent.KEYCODE_A, isCtrl = false, isShift = false))
        assertEquals(DesktopShortcut.PAN_RIGHT, DesktopPointerMath.resolveShortcut(KeyEvent.KEYCODE_D, isCtrl = false, isShift = false))
        assertEquals(DesktopShortcut.ROTATE_LEFT, DesktopPointerMath.resolveShortcut(KeyEvent.KEYCODE_DPAD_LEFT, isCtrl = false, isShift = true))
        assertEquals(DesktopShortcut.ROTATE_RIGHT, DesktopPointerMath.resolveShortcut(KeyEvent.KEYCODE_DPAD_RIGHT, isCtrl = false, isShift = true))
    }

    @Test fun emulatorDetectionAndScopeLabelMatchDesktop() {
        assertTrue(DesktopPointerMath.isLikelyEmulator(fingerprint = "google/sdk_gphone64_x86_64/emu64xa:16", model = "sdk_gphone64_x86_64", manufacturer = "Google", hardware = "ranchu", product = "sdk_gphone64_x86_64"))
        assertFalse(DesktopPointerMath.isLikelyEmulator(fingerprint = "Xiaomi/mondrian/mondrian:15", model = "23013RK75C", manufacturer = "Xiaomi", hardware = "qcom", product = "mondrian"))
        assertEquals("全程", StrategyScope.ALL.title)
        assertEquals("下一段", StrategyScope.NEXT_LEG.title)
    }
}
