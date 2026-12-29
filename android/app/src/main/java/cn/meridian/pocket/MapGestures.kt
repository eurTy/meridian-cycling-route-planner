package cn.meridian.pocket

import android.graphics.RectF
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.runtime.*
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.geojson.Point
import kotlin.math.*

internal fun NativeMap.bindGestures(vm:Planner,m:MapLibreMap) {
    var lastPointerWasMouse=false
    var draggingFeature=false
    var desktopActive=false
    var lineTap:Place?=null
    val desktopAdapter = DesktopPointerAdapter(view, density, object : DesktopPointerAdapter.Host {
        override val initialized get() = vm.initialized && vm.tab==AppTab.MAP
        override val editing get() = vm.editing
        override val canEdit get() = vm.tab==AppTab.MAP && vm.canEdit && (vm.mapEditing || desktopActive) && !vm.freehandMode
        override val immersive get() = vm.immersiveMap
        override val pinCount get() = vm.data.plan.pins.size
        override fun exitImmersive() { vm.immersiveMap = false }
        override fun findPinAt(x: Float, y: Float, maxRadiusPx: Float): Pair<Int, Pair<Float, Float>>? {
            val showBends = shouldShowBends()
            var bestIdx = -1
            var bestDist = maxRadiusPx
            var bestX = 0f
            var bestY = 0f
            vm.data.plan.pins.forEachIndexed { i, pin ->
                if (pin.shape && !showBends) return@forEachIndexed
                val sc = wgs84ToScreen(pin.point) ?: return@forEachIndexed
                val d = hypot(sc.x - x, sc.y - y)
                if (d <= bestDist) {
                    bestDist = d
                    bestIdx = i
                    bestX = sc.x
                    bestY = sc.y
                }
            }
            return if (bestIdx >= 0) bestIdx to (bestX to bestY) else null
        }
        override fun hitAlternativeAt(x: Float, y: Float): Boolean {
            if (!vm.showAlternatives) return false
            val m = map ?: return false
            val d = 12f * density
            return m.queryRenderedFeatures(RectF(x - d, y - d, x + d, y + d), "alternative-halo").isNotEmpty()
        }
        override fun hitRouteAt(x: Float, y: Float): Boolean {
            val m = map ?: return false
            val d = 12f * density
            return m.queryRenderedFeatures(RectF(x - d, y - d, x + d, y + d), "route-halo").isNotEmpty()
        }
        override fun screenToWgs84(x: Float, y: Float): Place? = this@bindGestures.screenToWgs84(x, y)
        override fun zoomAt(delta: Double, focusX: Float, focusY: Float) {
            val m = map ?: return
            userMovedCamera = true
            m.moveCamera(
                CameraUpdateFactory.zoomBy(
                    delta,
                    android.graphics.Point(focusX.roundToInt(), focusY.roundToInt())
                )
            )
        }
        override fun rotateAndTiltBy(dBearing: Double, dPitch: Double) {
            val m = map ?: return
            val cur = m.cameraPosition
            val nextBearing = cur.bearing + dBearing
            val nextTilt = (cur.tilt + dPitch).coerceIn(0.0, 60.0)
            m.moveCamera(
                CameraUpdateFactory.newCameraPosition(
                    CameraPosition.Builder(cur).bearing(nextBearing).tilt(nextTilt).build()
                )
            )
        }
        override fun previewPinDrag(index: Int, point: Place?) {
            if (point == null) {
                draggedPinIndex = -1
                draggedPinPoint = null
            } else {
                draggedPinIndex = index
                draggedPinPoint = point
            }
            updatePinsSource()
        }
        override fun commitPinDrag(index: Int, point: Place) {
            draggedPinIndex = -1
            draggedPinPoint = null
            vm.mapEditing=true
            vm.movePin(index, point)
            updatePinsSource()
        }
        override fun beginLineDrag(point: Place) { lineTap=null; vm.mapEditing=true; vm.edit(point) }
        override fun moveLineDrag(point: Place) { vm.move(point) }
        override fun commitLineDrag() { if (!vm.working && vm.preview != null) vm.adopt() }
        override fun cancelLineDrag() {
            if (vm.editing) vm.cancel() else lineTap?.let { vm.routeMenuPoint=it }
            lineTap=null
        }
        override fun onLeftAddPoint(point: Place) {
            vm.mapEditing=true
            when {
                placingWithCrosshair -> m.animateCamera(CameraUpdateFactory.newLatLng(point.toDisplay(activeCrs).coord()), 220)
                vm.freehandMode -> vm.addFreehandPoint(point)
                else -> vm.addPoint(point)
            }
        }
        override fun onSwapAlternative() { vm.swap() }
        override fun onRightClickRoute(point: Place) {
            if (vm.freehandMode) vm.finishFreehand() else vm.routeMenuPoint = point
        }
        override fun onRightClickPin(index: Int) {
            if (vm.freehandMode) vm.finishFreehand() else vm.pinMenuIndex = index
        }
        override fun onRightClickEmpty(point: Place) {
            if (vm.freehandMode) vm.finishFreehand() else vm.pending = SearchHit(point, "")
        }
    }, acceptTouchAsMouse = { vm.desktopInputMode || draggingFeature })
    view.setOnTouchListener { _, ev ->
        lastPointerWasMouse=ev.isFromSource(InputDevice.SOURCE_MOUSE) ||
            ev.pointerCount>0 && ev.getToolType(0)==MotionEvent.TOOL_TYPE_MOUSE
        desktopActive=lastPointerWasMouse || vm.desktopInputMode
        m.uiSettings.isDoubleTapGesturesEnabled=!desktopActive && !vm.mapEditing
        if (ev.actionMasked==MotionEvent.ACTION_DOWN) {
            lineTap=screenToWgs84(ev.x,ev.y)
            draggingFeature=!desktopActive && vm.mapEditing && !vm.editing && !vm.freehandMode && !placingWithCrosshair
            if(draggingFeature) {
                draggingFeature=desktopAdapter.onTouchEvent(ev)
                return@setOnTouchListener draggingFeature
            }
        }
        if(ev.actionMasked==MotionEvent.ACTION_CANCEL || ev.pointerCount>1)lineTap=null
        if(desktopActive || draggingFeature)desktopAdapter.onTouchEvent(ev) else false
    }
    view.setOnGenericMotionListener { _, ev -> desktopAdapter.onGenericMotion(ev) }
    view.setOnHoverListener { _, ev -> desktopAdapter.onHoverEvent(ev) }

    m.addOnMapLongClickListener { p ->
        if (lastPointerWasMouse) return@addOnMapLongClickListener true
        if (vm.immersiveMap) {
            vm.immersiveMap = false
            return@addOnMapLongClickListener true
        }
        if (!vm.editing && !placingWithCrosshair && vm.initialized && vm.tab == AppTab.MAP) {
            val wgs = Place(p.longitude, p.latitude).fromDisplay(activeCrs)
            if (vm.desktopInputMode) {
                val pos = m.projection.toScreenLocation(p)
                val d = 18f * density
                val hitPinIdx = vm.data.plan.pins.indices.firstOrNull { i ->
                    val sc = wgs84ToScreen(vm.data.plan.pins[i].point) ?: return@firstOrNull false
                    hypot(sc.x - pos.x, sc.y - pos.y) <= 24f * density
                }
                when {
                    hitPinIdx != null -> vm.pinMenuIndex = hitPinIdx
                    m.queryRenderedFeatures(RectF(pos.x - d, pos.y - d, pos.x + d, pos.y + d), "route-halo").isNotEmpty() ->
                        vm.routeMenuPoint = wgs
                    else -> if(vm.beginMapEdit())vm.pending = SearchHit(wgs, "")
                }
            } else {
                val pos = m.projection.toScreenLocation(p)
                val hitPinIdx = vm.data.plan.pins.indices
                    .filter { !vm.data.plan.pins[it].shape || shouldShowBends() }
                    .minByOrNull { i ->
                        val sc = wgs84ToScreen(vm.data.plan.pins[i].point) ?: return@minByOrNull Float.MAX_VALUE
                        hypot(sc.x - pos.x, sc.y - pos.y)
                    }?.takeIf { i ->
                        val sc = wgs84ToScreen(vm.data.plan.pins[i].point) ?: return@takeIf false
                        hypot(sc.x - pos.x, sc.y - pos.y) <= 30f * density
                    }
                when {
                    hitPinIdx != null -> vm.pinMenuIndex = hitPinIdx
                    vm.data.plan.pins.isEmpty() -> { vm.mapEditing=true; vm.addPoint(wgs) }
                    else -> if(vm.beginMapEdit())vm.pending = SearchHit(wgs, "")
                }
            }
        }
        true
    }
    m.addOnMapClickListener { point ->
        if (vm.tab != AppTab.MAP || lastPointerWasMouse || vm.desktopInputMode) return@addOnMapClickListener true
        if (vm.immersiveMap) {
            vm.immersiveMap = false
            return@addOnMapClickListener true
        }
        val pos = m.projection.toScreenLocation(point)
        if (vm.editing || placingWithCrosshair) {
            m.animateCamera(CameraUpdateFactory.newLatLng(point), 220)
            true
        } else {
            val showBends = shouldShowBends()
            // 1) Tap ANY waypoint pin (start/via/end/visible bend) -> open pin action sheet.
            val pinIdx = vm.data.plan.pins.indices
                .filter { !vm.data.plan.pins[it].shape || showBends }
                .minByOrNull {
                    val hit = wgs84ToScreen(vm.data.plan.pins[it].point) ?: return@minByOrNull Float.MAX_VALUE
                    hypot(hit.x - pos.x, hit.y - pos.y)
                }
            if (pinIdx != null) {
                val hit = wgs84ToScreen(vm.data.plan.pins[pinIdx].point)
                if (hit != null && hypot(hit.x - pos.x, hit.y - pos.y) <= 30f * density) {
                    vm.pinMenuIndex = pinIdx
                    return@addOnMapClickListener true
                }
            }
            // 2) Tap any cue marker -> open cue editor sheet.
            val cueHit = vm.data.plan.cues.minByOrNull { cue ->
                val hit = wgs84ToScreen(cue.point) ?: return@minByOrNull Float.MAX_VALUE
                hypot(hit.x - pos.x, hit.y - pos.y)
            }
            if (cueHit != null) {
                val hit = wgs84ToScreen(cueHit.point)
                if (hit != null && hypot(hit.x - pos.x, hit.y - pos.y) <= 26f * density) {
                    vm.editingCue = cueHit
                    return@addOnMapClickListener true
                }
            }
            val d = 15 * density
            val box = RectF(pos.x - d, pos.y - d, pos.x + d, pos.y + d)
            // 3) Tap alternative dashed line -> swap route.
            if (vm.showAlternatives && m.queryRenderedFeatures(box, "alternative-halo").isNotEmpty()) {
                vm.swap()
                return@addOnMapClickListener true
            }
            // 4) Freehand mode -> append freehand point.
            if (vm.freehandMode) {
                vm.addFreehandPoint(Place(point.longitude, point.latitude).fromDisplay(activeCrs))
                return@addOnMapClickListener true
            }
            // 5) Tap main route line -> open route action menu (insert/avoid/cue/mark progress).
            if (vm.initialized && vm.current != null && m.queryRenderedFeatures(box, "route-halo").isNotEmpty()) {
                val wgs = Place(point.longitude, point.latitude).fromDisplay(activeCrs)
                vm.routeMenuPoint = wgs
                return@addOnMapClickListener true
            }
            if (vm.initialized && !vm.showSearch && vm.tab == AppTab.MAP) {
                if (vm.mapEditing) vm.addPoint(Place(point.longitude,point.latitude).fromDisplay(activeCrs))
                else vm.immersiveMap=true
                true
            } else false
        }
    }
}

internal fun NativeMap.handleShortcut(shortcut: DesktopShortcut) {
    val m = map
    val panStep = 140f * density
    when (shortcut) {
        DesktopShortcut.UNDO -> vm.undo()
        DesktopShortcut.REDO -> vm.redo()
        DesktopShortcut.RESET_NORTH -> resetNorth()
        DesktopShortcut.RESET_PITCH -> resetPitch()
        DesktopShortcut.TOGGLE_FULLSCREEN -> vm.immersiveMap = !vm.immersiveMap
        DesktopShortcut.TOGGLE_FREEHAND -> { vm.mapEditing=true; vm.toggleFreehand() }
        DesktopShortcut.ESCAPE -> when {
            vm.renamingTitle -> vm.renamingTitle = false
            vm.freehandMode -> vm.cancelFreehand()
            vm.editingCue != null -> vm.editingCue = null
            vm.editing -> vm.cancel()
            vm.routeMenuPoint != null -> vm.routeMenuPoint = null
            vm.pinMenuIndex >= 0 -> vm.pinMenuIndex = -1
            vm.showSearch -> vm.cancelSearch()
            vm.showLayersSheet -> vm.showLayersSheet = false
            vm.focusedRisk != null -> vm.focusRisk(null)
            vm.immersiveMap -> vm.immersiveMap = false
            vm.mapEditing -> vm.finishMapEdit()
        }
        DesktopShortcut.ZOOM_IN -> {
            userMovedCamera = true
            m?.moveCamera(CameraUpdateFactory.zoomBy(0.45))
            syncCameraMetrics(force = true)
        }
        DesktopShortcut.ZOOM_OUT -> {
            userMovedCamera = true
            m?.moveCamera(CameraUpdateFactory.zoomBy(-0.45))
            syncCameraMetrics(force = true)
        }
        DesktopShortcut.PAN_UP -> {
            userMovedCamera = true
            m?.scrollBy(0f, panStep, 90L)
        }
        DesktopShortcut.PAN_DOWN -> {
            userMovedCamera = true
            m?.scrollBy(0f, -panStep, 90L)
        }
        DesktopShortcut.PAN_LEFT -> {
            userMovedCamera = true
            m?.scrollBy(panStep, 0f, 90L)
        }
        DesktopShortcut.PAN_RIGHT -> {
            userMovedCamera = true
            m?.scrollBy(-panStep, 0f, 90L)
        }
        DesktopShortcut.ROTATE_LEFT -> {
            userMovedCamera = true
            m?.let {
                val cur = it.cameraPosition
                it.moveCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder(cur).bearing(cur.bearing - 12.0).build()))
                syncCameraMetrics(force = true)
            }
        }
        DesktopShortcut.ROTATE_RIGHT -> {
            userMovedCamera = true
            m?.let {
                val cur = it.cameraPosition
                it.moveCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder(cur).bearing(cur.bearing + 12.0).build()))
                syncCameraMetrics(force = true)
            }
        }
    }
}
