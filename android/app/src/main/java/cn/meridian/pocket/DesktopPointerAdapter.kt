package cn.meridian.pocket

import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PointerIcon
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot

internal enum class DesktopShortcut {
    UNDO, REDO, RESET_NORTH, RESET_PITCH, TOGGLE_FULLSCREEN, ESCAPE,
    ZOOM_IN, ZOOM_OUT,
    PAN_UP, PAN_DOWN, PAN_LEFT, PAN_RIGHT,
    ROTATE_LEFT, ROTATE_RIGHT,
    TOGGLE_FREEHAND
}

internal enum class LeftClickAction {
    NONE, ADD_START, APPEND_WAYPOINT, SWAP_ALT
}

/** Pure testable math & state helpers for desktop-identical pointer & keyboard interaction. */
internal object DesktopPointerMath {
    fun isLikelyEmulator(
        fingerprint: String = Build.FINGERPRINT.orEmpty(),
        model: String = Build.MODEL.orEmpty(),
        manufacturer: String = Build.MANUFACTURER.orEmpty(),
        hardware: String = Build.HARDWARE.orEmpty(),
        product: String = Build.PRODUCT.orEmpty()
    ): Boolean {
        val fp = fingerprint.lowercase()
        val m = model.lowercase()
        val mfg = manufacturer.lowercase()
        val hw = hardware.lowercase()
        val prod = product.lowercase()
        return fp.startsWith("generic") ||
            fp.contains("emulator") ||
            m.contains("google_sdk") ||
            m.contains("emulator") ||
            m.contains("android sdk built for") ||
            m.contains("sdk_gphone") ||
            mfg.contains("genymotion") ||
            hw.contains("goldfish") ||
            hw.contains("ranchu") ||
            hw.contains("vbox") ||
            prod.contains("sdk_gphone") ||
            prod.contains("emulator") ||
            prod.contains("simulator")
    }

    fun preserveGrabOffset(pinScreenX: Float, pinScreenY: Float, downX: Float, downY: Float): Pair<Float, Float> =
        (pinScreenX - downX) to (pinScreenY - downY)

    fun applyGrabOffset(pointerX: Float, pointerY: Float, offsetX: Float, offsetY: Float): Pair<Float, Float> =
        (pointerX + offsetX) to (pointerY + offsetY)

    fun resolveLeftClick(
        pinCount: Int,
        isDoubleClick: Boolean,
        hitAlternative: Boolean,
        hitRoute: Boolean,
        hitPin: Boolean
    ): LeftClickAction = when {
        hitAlternative -> LeftClickAction.SWAP_ALT
        hitPin -> LeftClickAction.NONE
        pinCount == 0 -> if (isDoubleClick) LeftClickAction.ADD_START else LeftClickAction.NONE
        isDoubleClick || hitRoute -> LeftClickAction.NONE
        else -> LeftClickAction.APPEND_WAYPOINT
    }

    fun resolveShortcut(keyCode: Int, isCtrl: Boolean, isShift: Boolean): DesktopShortcut? = when {
        keyCode == KeyEvent.KEYCODE_ESCAPE -> DesktopShortcut.ESCAPE
        isCtrl && isShift && keyCode == KeyEvent.KEYCODE_Z -> DesktopShortcut.REDO
        isCtrl && keyCode == KeyEvent.KEYCODE_Z -> DesktopShortcut.UNDO
        isCtrl && keyCode == KeyEvent.KEYCODE_Y -> DesktopShortcut.REDO
        !isCtrl && keyCode == KeyEvent.KEYCODE_N -> DesktopShortcut.RESET_NORTH
        !isCtrl && keyCode == KeyEvent.KEYCODE_U -> DesktopShortcut.RESET_PITCH
        !isCtrl && keyCode == KeyEvent.KEYCODE_F -> DesktopShortcut.TOGGLE_FULLSCREEN
        !isCtrl && keyCode == KeyEvent.KEYCODE_M -> DesktopShortcut.TOGGLE_FREEHAND
        !isCtrl && (keyCode == KeyEvent.KEYCODE_PLUS || keyCode == KeyEvent.KEYCODE_EQUALS || keyCode == KeyEvent.KEYCODE_NUMPAD_ADD) -> DesktopShortcut.ZOOM_IN
        !isCtrl && (keyCode == KeyEvent.KEYCODE_MINUS || keyCode == KeyEvent.KEYCODE_NUMPAD_SUBTRACT) -> DesktopShortcut.ZOOM_OUT
        !isCtrl && isShift && keyCode == KeyEvent.KEYCODE_DPAD_LEFT -> DesktopShortcut.ROTATE_LEFT
        !isCtrl && isShift && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT -> DesktopShortcut.ROTATE_RIGHT
        !isCtrl && (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_W) -> DesktopShortcut.PAN_UP
        !isCtrl && (keyCode == KeyEvent.KEYCODE_DPAD_DOWN || keyCode == KeyEvent.KEYCODE_S) -> DesktopShortcut.PAN_DOWN
        !isCtrl && (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_A) -> DesktopShortcut.PAN_LEFT
        !isCtrl && (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT || keyCode == KeyEvent.KEYCODE_D) -> DesktopShortcut.PAN_RIGHT
        else -> null
    }
}

/**
 * Isolated adapter that makes desktop Android emulator mouse & keyboard interactions
 * match Windows desktop `MapCanvas.tsx` without altering real-device touch gestures.
 */
internal class DesktopPointerAdapter(
    private val view: View,
    private val density: Float,
    private val host: Host,
    private val acceptTouchAsMouse: () -> Boolean = { false }
) {
    interface Host {
        val initialized: Boolean
        val editing: Boolean
        val canEdit: Boolean
        val immersive: Boolean
        val pinCount: Int
        fun exitImmersive()
        fun findPinAt(x: Float, y: Float, maxRadiusPx: Float): Pair<Int, Pair<Float, Float>>?
        fun hitAlternativeAt(x: Float, y: Float): Boolean
        fun hitRouteAt(x: Float, y: Float): Boolean
        fun screenToWgs84(x: Float, y: Float): Place?
        fun zoomAt(delta: Double, focusX: Float, focusY: Float)
        fun rotateAndTiltBy(dBearing: Double, dPitch: Double)
        fun previewPinDrag(index: Int, point: Place?)
        fun commitPinDrag(index: Int, point: Place)
        fun beginLineDrag(point: Place)
        fun moveLineDrag(point: Place)
        fun commitLineDrag()
        fun cancelLineDrag()
        fun onLeftAddPoint(point: Place)
        fun onSwapAlternative()
        fun onRightClickRoute(point: Place)
        fun onRightClickPin(index: Int)
        fun onRightClickEmpty(point: Place)
    }

    private enum class DragKind { NONE, PIN, LINE, ROTATE }

    private var dragKind = DragKind.NONE
    private var activeButton = 0
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var moved = false
    private var dragPinIndex = -1
    private var grabOffsetX = 0f
    private var grabOffsetY = 0f
    private var lastEmptyLeftClickAt = 0L
    private var lastEmptyLeftClickX = 0f
    private var lastEmptyLeftClickY = 0f
    private var shiftDown = false
    private var currentCursorType = PointerIcon.TYPE_ARROW

    private fun isMouse(ev: MotionEvent): Boolean =
        ev.isFromSource(InputDevice.SOURCE_MOUSE) ||
            (ev.pointerCount > 0 && ev.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE)

    private fun setCursor(type: Int) {
        if (currentCursorType == type) return
        currentCursorType = type
        view.pointerIcon = PointerIcon.getSystemIcon(view.context, type)
    }

    fun onHoverEvent(ev: MotionEvent): Boolean {
        if (!isMouse(ev) || ev.actionMasked != MotionEvent.ACTION_HOVER_MOVE) return false
        if (dragKind == DragKind.PIN || dragKind == DragKind.LINE) {
            setCursor(PointerIcon.TYPE_GRABBING)
            return true
        }
        val x = ev.x
        val y = ev.y
        val type = when {
            host.editing -> PointerIcon.TYPE_CROSSHAIR
            host.findPinAt(x, y, 22f * density) != null -> PointerIcon.TYPE_HAND
            host.hitAlternativeAt(x, y) -> PointerIcon.TYPE_HAND
            host.hitRouteAt(x, y) -> if (host.canEdit) PointerIcon.TYPE_GRAB else PointerIcon.TYPE_CROSSHAIR
            else -> PointerIcon.TYPE_ARROW
        }
        setCursor(type)
        return false
    }

    fun onGenericMotion(ev: MotionEvent): Boolean {
        return when (ev.actionMasked) {
            MotionEvent.ACTION_SCROLL -> {
                // Accept both AXIS_VSCROLL and AXIS_SCROLL from any pointer/rotary source
                // (compatible with scrcpy --mouse=uhid, external USB/BT mice, and emulators).
                val vScroll = ev.getAxisValue(MotionEvent.AXIS_VSCROLL)
                val genericScroll = ev.getAxisValue(MotionEvent.AXIS_SCROLL)
                val scroll = if (vScroll != 0f) vScroll else genericScroll
                if (scroll != 0f) {
                    val hasPos = ev.pointerCount > 0 && (ev.isFromSource(InputDevice.SOURCE_CLASS_POINTER))
                    val fx = if (hasPos) ev.x else view.width / 2f
                    val fy = if (hasPos) ev.y else view.height / 2f
                    host.zoomAt(scroll.toDouble() * 0.65, fx, fy)
                    true
                } else false
            }
            MotionEvent.ACTION_BUTTON_PRESS -> {
                if (isMouse(ev) && ev.actionButton == MotionEvent.BUTTON_SECONDARY) {
                    activeButton = MotionEvent.BUTTON_SECONDARY
                    downX = ev.x; downY = ev.y; lastX = ev.x; lastY = ev.y; moved = false
                    dragKind = DragKind.NONE
                    true
                } else false
            }
            MotionEvent.ACTION_BUTTON_RELEASE -> {
                if (isMouse(ev) && ev.actionButton == MotionEvent.BUTTON_SECONDARY) {
                    handleRightUp(ev.x, ev.y)
                    true
                } else false
            }
            else -> false
        }
    }

    fun onTouchEvent(ev: MotionEvent): Boolean {
        val mouse = isMouse(ev)
        if (!mouse && !acceptTouchAsMouse()) return false
        // Let multi-touch pinch/rotate pass cleanly to MapLibre Native.
        if (ev.actionMasked == MotionEvent.ACTION_POINTER_DOWN || ev.pointerCount >= 2) {
            if (dragKind == DragKind.PIN) host.previewPinDrag(dragPinIndex, null)
            if (dragKind == DragKind.LINE && host.editing) host.cancelLineDrag()
            dragKind = DragKind.NONE
            dragPinIndex = -1
            shiftDown = false
            moved = true
            lastEmptyLeftClickAt = 0L
            return false
        }
        val slop = 7f * density
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x; downY = ev.y; lastX = ev.x; lastY = ev.y; moved = false
                dragKind = DragKind.NONE
                shiftDown = (ev.metaState and KeyEvent.META_SHIFT_MASK) != 0
                activeButton = when {
                    (ev.buttonState and MotionEvent.BUTTON_SECONDARY) != 0 -> MotionEvent.BUTTON_SECONDARY
                    (ev.buttonState and MotionEvent.BUTTON_PRIMARY) != 0 -> MotionEvent.BUTTON_PRIMARY
                    else -> MotionEvent.BUTTON_PRIMARY
                }
                if (activeButton == MotionEvent.BUTTON_SECONDARY) {
                    // Consume secondary button down so MapLibre/Android won't emit Back.
                    return true
                }
                val ctrlOrShift = (ev.metaState and (KeyEvent.META_CTRL_MASK or KeyEvent.META_SHIFT_MASK)) != 0
                if (ctrlOrShift) {
                    dragKind = DragKind.ROTATE
                    if (mouse) setCursor(PointerIcon.TYPE_GRABBING)
                    return true
                }
                if (host.editing || host.immersive || !host.initialized) return false
                val hitPin = host.findPinAt(ev.x, ev.y, 22f * density)
                if (hitPin != null && host.canEdit) {
                    dragKind = DragKind.PIN
                    dragPinIndex = hitPin.first
                    val (ox, oy) = DesktopPointerMath.preserveGrabOffset(hitPin.second.first, hitPin.second.second, ev.x, ev.y)
                    grabOffsetX = ox; grabOffsetY = oy
                    if (mouse) setCursor(PointerIcon.TYPE_GRABBING)
                    return true
                }
                if (host.canEdit && host.hitRouteAt(ev.x, ev.y)) {
                    dragKind = DragKind.LINE
                    if (mouse) setCursor(PointerIcon.TYPE_GRABBING)
                    return true
                }
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - lastX
                val dy = ev.y - lastY
                lastX = ev.x; lastY = ev.y
                if (hypot(ev.x - downX, ev.y - downY) > slop) {
                    moved = true
                    lastEmptyLeftClickAt = 0L
                }

                if (activeButton == MotionEvent.BUTTON_SECONDARY) {
                    if (moved) {
                        dragKind = DragKind.ROTATE
                        host.rotateAndTiltBy(dx * 0.25, -dy * 0.2)
                    }
                    return true
                }
                return when (dragKind) {
                    DragKind.ROTATE -> {
                        if (moved) host.rotateAndTiltBy(dx * 0.25, -dy * 0.2)
                        true
                    }
                    DragKind.PIN -> {
                        val (tx, ty) = DesktopPointerMath.applyGrabOffset(ev.x, ev.y, grabOffsetX, grabOffsetY)
                        host.screenToWgs84(tx, ty)?.let { host.previewPinDrag(dragPinIndex, it) }
                        true
                    }
                    DragKind.LINE -> {
                        if (moved) {
                            host.screenToWgs84(ev.x, ev.y)?.let { wgs ->
                                if (!host.editing) host.beginLineDrag(wgs)
                                else host.moveLineDrag(wgs)
                            }
                        }
                        true
                    }
                    DragKind.NONE -> false
                }
            }

            MotionEvent.ACTION_UP -> {
                if (activeButton == MotionEvent.BUTTON_SECONDARY) {
                    shiftDown = false
                    handleRightUp(ev.x, ev.y)
                    return true
                }
                val wasMoved = moved
                val wasShift = shiftDown
                val kind = dragKind
                val pinIdx = dragPinIndex
                dragKind = DragKind.NONE
                dragPinIndex = -1
                activeButton = 0
                shiftDown = false
                if (mouse) setCursor(PointerIcon.TYPE_ARROW)

                if (kind == DragKind.PIN) {
                    if (wasMoved) {
                        val (tx, ty) = DesktopPointerMath.applyGrabOffset(ev.x, ev.y, grabOffsetX, grabOffsetY)
                        host.screenToWgs84(tx, ty)?.let { host.commitPinDrag(pinIdx, it) }
                    } else {
                        host.previewPinDrag(pinIdx, null)
                        host.onRightClickPin(pinIdx)
                    }
                    return true
                }
                if (kind == DragKind.LINE) {
                    if (wasMoved && host.editing) host.commitLineDrag()
                    else host.cancelLineDrag()
                    return true
                }
                if (kind == DragKind.ROTATE) {
                    if (wasShift && !wasMoved) handleRightUp(ev.x, ev.y)
                    return true
                }

                if (wasMoved || !host.initialized || host.editing) return false
                if (host.immersive) {
                    host.exitImmersive()
                    return true
                }

                val now = SystemClock.uptimeMillis()
                val isDbl = (now - lastEmptyLeftClickAt) < 320L &&
                    hypot(ev.x - lastEmptyLeftClickX, ev.y - lastEmptyLeftClickY) < 14f * density
                val hitAlt = host.hitAlternativeAt(ev.x, ev.y)
                val hitRoute = host.hitRouteAt(ev.x, ev.y)
                val hitPin = host.findPinAt(ev.x, ev.y, 22f * density) != null

                when (DesktopPointerMath.resolveLeftClick(host.pinCount, isDbl, hitAlt, hitRoute, hitPin)) {
                    LeftClickAction.SWAP_ALT -> {
                        lastEmptyLeftClickAt = 0L
                        host.onSwapAlternative()
                        return true
                    }
                    LeftClickAction.ADD_START -> {
                        lastEmptyLeftClickAt = 0L
                        host.screenToWgs84(ev.x, ev.y)?.let(host::onLeftAddPoint)
                        return true
                    }
                    LeftClickAction.APPEND_WAYPOINT -> {
                        lastEmptyLeftClickAt = now
                        lastEmptyLeftClickX = ev.x
                        lastEmptyLeftClickY = ev.y
                        host.screenToWgs84(ev.x, ev.y)?.let(host::onLeftAddPoint)
                        return true
                    }
                    LeftClickAction.NONE -> {
                        if (host.pinCount == 0 && !isDbl) {
                            lastEmptyLeftClickAt = now
                            lastEmptyLeftClickX = ev.x
                            lastEmptyLeftClickY = ev.y
                            // Consume single click on empty map so MapLibre doesn't double-tap zoom next click.
                            return true
                        }
                        return isDbl
                    }
                }
            }

            MotionEvent.ACTION_CANCEL -> {
                if (dragKind == DragKind.PIN) host.previewPinDrag(dragPinIndex, null)
                if (dragKind == DragKind.LINE && host.editing) host.cancelLineDrag()
                dragKind = DragKind.NONE
                dragPinIndex = -1
                activeButton = 0
                setCursor(PointerIcon.TYPE_ARROW)
                return false
            }
        }
        return false
    }

    private fun handleRightUp(x: Float, y: Float) {
        val wasMoved = moved
        dragKind = DragKind.NONE
        activeButton = 0
        setCursor(PointerIcon.TYPE_ARROW)
        if (wasMoved) return
        if (host.editing) {
            host.cancelLineDrag()
            return
        }
        if (!host.initialized) return
        val hitPin = host.findPinAt(x, y, 22f * density)
        if (hitPin != null) {
            host.onRightClickPin(hitPin.first)
            return
        }
        val wgs = host.screenToWgs84(x, y) ?: return
        if (host.hitRouteAt(x, y)) {
            host.onRightClickRoute(wgs)
        } else {
            host.onRightClickEmpty(wgs)
        }
    }
}
