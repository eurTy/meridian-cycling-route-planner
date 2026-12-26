package cn.meridian.pocket

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.runtime.*
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.lineOpacity
import org.maplibre.android.style.layers.PropertyFactory.textField
import org.maplibre.android.style.layers.PropertyFactory.visibility
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.MultiLineString
import org.maplibre.geojson.Point
import kotlin.math.*

fun Place.coord() = LatLng(lat, lon)

private data class StyleKey(
    val basemap: BasemapId,
    val dark: Boolean,
    val online: Boolean,
    val customUrl: String,
    val heatmapUrl: String,
    val showContours: Boolean,
    val useWithin: Boolean
)

data class AltHintState(
    val label: String,
    val xPx: Float,
    val yPx: Float
)

class NativeMap(private val context: Context, private val vm: Planner) {
    // SurfaceView hardware overlay avoids TextureView GPU readback stalls during Compose pan/zoom.
    val view = MapView(context, MapLibreMapOptions.createFromAttributes(context).textureMode(false))
    private var style: Style? by mutableStateOf(null)
    private var map: MapLibreMap? = null
    private val density = context.resources.displayMetrics.density
    private val baseStyleCache = mutableMapOf<String, String>()
    private val baseSymbolIdsCache = mutableMapOf<String, List<String>>()
    private val registeredPinIcons = mutableSetOf<String>()
    private val offlineStyleRaw: String by lazy {
        context.assets.open("style.json").bufferedReader().use { it.readText() }
    }

    var failed by mutableStateOf(false)
    var mapReady by mutableStateOf(false); private set
    var cameraZoom by mutableDoubleStateOf(11.5); private set
    var cameraLat by mutableDoubleStateOf(vm.startupCenter.lat); private set
    var cameraBearing by mutableDoubleStateOf(0.0); private set
    var metersPerPixel by mutableDoubleStateOf(0.0); private set
    var activeCrs by mutableStateOf(MapCrs.WGS84); private set
    var altHint by mutableStateOf<AltHintState?>(null); private set
    var usingWithinMode by mutableStateOf(false); private set

    private var insets: ViewportInsets = ViewportInsets()
    private var disposed = false
    private var plotted: List<Track?> = emptyList()
    private var plottedPlan: Plan? = null
    private var plottedCrs: MapCrs = MapCrs.WGS84
    private var plottedPinsKey: Any? = null
    private var plottedCursor: Place? = null
    private var plottedNogosKey: Any? = null
    private var plottedRiskKey: Any? = null
    private var plottedFreehandKey: Any? = null
    private var plottedCuesKey: Any? = null
    private var plottedRidePreviewKey: Any? = null
    private var plottedRiderFix: RiderFix? = null
    private var plottedRiderCrs: MapCrs = MapCrs.WGS84
    private var plottedSplitAlongM: Double = -1.0
    private var draggedPinIndex = -1
    private var draggedPinPoint: Place? = null
    private var lastStyleKey: StyleKey? = null
    private var loadingStyleKey: StyleKey? = null
    private var fellBackOffline = false
    private var lastRecoveryRevision = -1
    private var lastShowBends = true
    private var styleLoadSeq = 0
    private var lastZoom = -1.0
    private var lastScaleZoom = -1.0
    private var lastCompassBearing = 999.0
    private var lastFocus = -1
    private var lastInChinaRegion: Boolean = true
    private var fitted = false
    private var userMovedCamera = false
    private var lastStartupCenter: Place? = null
    private var lastShowAlt: Boolean? = null
    private var lastShowHeat: Boolean? = null
    private var dimmed: Boolean? = null
    private var pendingSelection: Board? = null
    private var pendingEditing = false
    private var pendingPreview: Track? = null
    private var pendingFocus = 0
    private var cachedAltHintPoint: Place? = null
    private var cachedAltHintTrack: Track? = null
    private var cachedAltHintOther: Track? = null
    private var lastPointerWasMouse = false

    private val desktopAdapter = DesktopPointerAdapter(view, density, object : DesktopPointerAdapter.Host {
        override val initialized get() = vm.initialized
        override val editing get() = vm.editing
        override val canEdit get() = vm.canEdit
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
        override fun screenToWgs84(x: Float, y: Float): Place? = this@NativeMap.screenToWgs84(x, y)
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
            updatePinsSource(force = true)
        }
        override fun commitPinDrag(index: Int, point: Place) {
            draggedPinIndex = -1
            draggedPinPoint = null
            vm.movePin(index, point)
            updatePinsSource(force = true)
        }
        override fun beginLineDrag(point: Place) { vm.edit(point) }
        override fun moveLineDrag(point: Place) { vm.move(point) }
        override fun commitLineDrag() { vm.adopt() }
        override fun cancelLineDrag() { vm.cancel() }
        override fun onLeftAddPoint(point: Place) {
            if (vm.freehandMode) vm.addFreehandPoint(point) else vm.addPoint(point)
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
    }, acceptTouchAsMouse = { vm.desktopInputMode })

    init {
        view.onCreate(null)
        view.addOnDidFailLoadingMapListener { problem ->
            Log.w(TAG, "map load event: $problem")
            val key = loadingStyleKey
            if (style == null && key != null && key.online) {
                Log.w(TAG, "online style unavailable, falling back to offline style")
                fellBackOffline = true
                loadStyleInternal(key.copy(online = false), vm.currentMapStyleOptions(useWithin = false, inChinaRegion = lastInChinaRegion))
            } else if (style == null) {
                failed = true
                mapReady = true
            }
        }
        view.setOnTouchListener { _, ev ->
            val isMouse = ev.isFromSource(InputDevice.SOURCE_MOUSE) ||
                (ev.pointerCount > 0 && ev.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE)
            val desktopActive = isMouse || vm.desktopInputMode
            if (lastPointerWasMouse != isMouse) {
                lastPointerWasMouse = isMouse
            }
            // Disable MapLibre double-tap zoom whenever desktop mouse or emulator desktop mode is active.
            map?.uiSettings?.isDoubleTapGesturesEnabled = !desktopActive
            if (desktopActive) desktopAdapter.onTouchEvent(ev) else false
        }
        view.setOnGenericMotionListener { _, ev -> desktopAdapter.onGenericMotion(ev) }
        view.setOnHoverListener { _, ev -> desktopAdapter.onHoverEvent(ev) }
        view.getMapAsync { m ->
            if (disposed) return@getMapAsync
            map = m
            m.uiSettings.apply {
                isLogoEnabled = false
                isAttributionEnabled = false
                isCompassEnabled = false
                isTiltGesturesEnabled = true
                isRotateGesturesEnabled = true
                isZoomGesturesEnabled = true
                isScrollGesturesEnabled = true
                isDoubleTapGesturesEnabled = true
                isQuickZoomGesturesEnabled = false
            }
            m.setMinZoomPreference(2.0)
            m.setMaxZoomPreference(vm.basemap.maxZoom)

            m.addOnMapLongClickListener { p ->
                if (lastPointerWasMouse) return@addOnMapLongClickListener true
                if (vm.immersiveMap) {
                    vm.immersiveMap = false
                    return@addOnMapLongClickListener true
                }
                if (!vm.editing && vm.initialized) {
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
                            else -> vm.pending = SearchHit(wgs, "")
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
                            vm.data.plan.pins.isEmpty() -> vm.addPoint(wgs)
                            else -> vm.pending = SearchHit(wgs, "")
                        }
                    }
                }
                true
            }

            lastStartupCenter = vm.startupCenter
            lastInChinaRegion = MapStyles.isPointInChinaLabelZone(vm.startupCenter.lon, vm.startupCenter.lat)
            val startCrs = if (vm.onlineMap) vm.basemap.crs else MapCrs.WGS84
            activeCrs = startCrs
            val initDisplay = vm.startupCenter.toDisplay(startCrs)
            m.moveCamera(CameraUpdateFactory.newLatLngZoom(initDisplay.coord(), 11.5))
            syncCameraMetrics(force = true)

            m.addOnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) {
                    userMovedCamera = true
                    if (vm.followMode != FollowMode.FREE) vm.followMode = FollowMode.FREE
                }
                altHint = null
            }
            m.addOnCameraMoveListener {
                if (disposed) return@addOnCameraMoveListener
                syncCameraMetrics(force = false)
                if (vm.editing) sampleCrosshair()?.let(vm::move)
            }
            m.addOnCameraIdleListener {
                if (disposed) return@addOnCameraIdleListener
                syncCameraMetrics(force = true)
                updateRegionLabelsIfNeeded()
                updatePinsSource()
                dashes()
                updateAltHint()
            }
            m.addOnMapClickListener { point ->
                if (lastPointerWasMouse || vm.desktopInputMode) return@addOnMapClickListener true
                if (vm.immersiveMap) {
                    vm.immersiveMap = false
                    return@addOnMapClickListener true
                }
                val pos = m.projection.toScreenLocation(point)
                if (vm.editing) {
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
                    // 6) Blank tap in touch mode never drops accidental waypoints (use long-press or search).
                    if (vm.initialized && vm.data.plan.pins.isEmpty() && !vm.showSearch) {
                        vm.immersiveMap = !vm.immersiveMap
                        true
                    } else false
                }
            }

            reloadStyleIfNeeded()
        }
    }

    /** Canonical MapView-local pixel -> WGS-84 helper. Zero drift across all basemaps, rotation, and insets. */
    fun screenToWgs84(x: Float, y: Float): Place? {
        val m = map ?: return null
        val ll = m.projection.fromScreenLocation(PointF(x, y))
        return Place(ll.longitude, ll.latitude).fromDisplay(activeCrs)
    }

    /** Canonical WGS-84 -> MapView-local pixel helper. */
    fun wgs84ToScreen(p: Place): PointF? {
        val m = map ?: return null
        return m.projection.toScreenLocation(p.toDisplay(activeCrs).coord())
    }

    /** Returns pixel round-trip error for a MapView-local point (verification invariant: < 1.0 px). */
    fun roundTripPixelError(x: Float, y: Float): Float? {
        val wgs = screenToWgs84(x, y) ?: return null
        val back = wgs84ToScreen(wgs) ?: return null
        return hypot(back.x - x, back.y - y)
    }

    /** Exact crosshair coordinate corresponding to screen center (view.width/2, view.height/2). */
    fun sampleCrosshair(): Place? =
        if (view.width > 0 && view.height > 0) screenToWgs84(view.width / 2f, view.height / 2f)
        else target()

    fun setTestCamera(lon: Double, lat: Double, zoom: Double, bearing: Double) {
        val m = map ?: return
        val disp = Place(lon, lat).toDisplay(activeCrs)
        m.moveCamera(
            CameraUpdateFactory.newCameraPosition(
                CameraPosition.Builder().target(disp.coord()).zoom(zoom).bearing(bearing).build()
            )
        )
        syncCameraMetrics(force = true)
    }

    internal fun handleShortcut(shortcut: DesktopShortcut) {
        val m = map
        val panStep = 140f * density
        when (shortcut) {
            DesktopShortcut.UNDO -> vm.undo()
            DesktopShortcut.REDO -> vm.redo()
            DesktopShortcut.RESET_NORTH -> resetNorth()
            DesktopShortcut.RESET_PITCH -> resetPitch()
            DesktopShortcut.TOGGLE_FULLSCREEN -> vm.immersiveMap = !vm.immersiveMap
            DesktopShortcut.TOGGLE_FREEHAND -> vm.toggleFreehand()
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

    private fun loadBaseStyleText(name: String): String =
        baseStyleCache.getOrPut(name) {
            context.assets.open("styles/$name.json").bufferedReader().use { it.readText() }
        }

    private fun currentBaseStyleName(basemap: BasemapId): String? = when (basemap) {
        BasemapId.OSM -> "liberty"
        BasemapId.CYCLOSM -> "bright"
        BasemapId.STRAVA_HEATMAP -> "positron"
        BasemapId.ESRI_SAT -> "bright"
        BasemapId.AMAP_ROAD, BasemapId.CUSTOM -> null
    }

    private fun currentStyleKey(): StyleKey = StyleKey(
        basemap = vm.basemap,
        dark = vm.dark,
        online = vm.onlineMap,
        customUrl = vm.customTileUrl,
        heatmapUrl = vm.heatmapTileUrl,
        showContours = vm.showContours,
        useWithin = usingWithinMode
    )

    private fun updateRegionLabelsIfNeeded() {
        val s = style ?: return
        if (usingWithinMode || !vm.onlineMap) return
        val baseName = currentBaseStyleName(vm.basemap) ?: return
        val wgs = target() ?: return
        val inChina = MapStyles.isPointInChinaLabelZone(wgs.lon, wgs.lat)
        if (inChina == lastInChinaRegion) return
        lastInChinaRegion = inChina
        val exprJson = MapStyles.localizedNameExpressionForRegion(inChina).toString()
        val expr = Expression.raw(exprJson)
        val ids = baseSymbolIdsCache.getOrPut(baseName) {
            MapStyles.localizedSymbolLayerIds(loadBaseStyleText(baseName))
        }
        for (id in ids) {
            (s.getLayer(id) as? SymbolLayer)?.setProperties(textField(expr))
        }
    }

    fun ensureOnlineStyleIfNeeded() {
        val m = map ?: return
        if (disposed) return
        val key = currentStyleKey()
        val recovering = (fellBackOffline || lastStyleKey?.online == false) && key.online && vm.mapStyleRevision != lastRecoveryRevision
        if (recovering) {
            lastRecoveryRevision = vm.mapStyleRevision
            m.setMaxZoomPreference(key.basemap.maxZoom)
            loadStyleInternal(
                key,
                vm.currentMapStyleOptions(useWithin = key.useWithin, inChinaRegion = lastInChinaRegion)
            )
        } else {
            reloadStyleIfNeeded()
        }
    }

    private fun reloadStyleIfNeeded() {
        val m = map ?: return
        if (disposed) return
        val key = currentStyleKey()
        val recovering = fellBackOffline && key.online && vm.mapStyleRevision != lastRecoveryRevision
        if (!recovering && key == lastStyleKey && style != null) return
        if (!recovering && key == loadingStyleKey) return
        if (recovering) lastRecoveryRevision = vm.mapStyleRevision
        m.setMaxZoomPreference(if (key.online) key.basemap.maxZoom else 18.0)
        loadStyleInternal(
            key,
            vm.currentMapStyleOptions(useWithin = key.useWithin, inChinaRegion = lastInChinaRegion)
        )
    }

    private fun ensurePinBitmap(s: Style, iconName: String) {
        if (iconName in registeredPinIcons) return
        val sz: Int
        val bmp: Bitmap
        when {
            iconName == "pin-bend" -> {
                sz = (22 * density).roundToInt().coerceAtLeast(24)
                bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
                val cv = Canvas(bmp)
                val r = sz / 2f
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                p.color = if (vm.dark) 0xfff3f4f6.toInt() else 0xff0f172a.toInt()
                cv.drawCircle(r, r, r * 0.90f, p)
                p.color = if (vm.dark) 0xff16181c.toInt() else 0xffffffff.toInt()
                cv.drawCircle(r, r, r * 0.72f, p)
                p.color = 0xff059669.toInt()
                cv.drawCircle(r, r, r * 0.46f, p)
            }
            iconName == "pin-cursor" -> {
                sz = (20 * density).roundToInt().coerceAtLeast(20)
                bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
                val cv = Canvas(bmp)
                val r = sz / 2f
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                p.color = 0xffffffff.toInt()
                cv.drawCircle(r, r, r * 0.90f, p)
                p.color = 0xff059669.toInt()
                cv.drawCircle(r, r, r * 0.60f, p)
            }
            iconName == "rider-dot" -> {
                sz = (24 * density).roundToInt().coerceAtLeast(24)
                bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
                val cv = Canvas(bmp)
                val r = sz / 2f
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                p.color = 0x552563eb
                cv.drawCircle(r, r, r * 0.96f, p)
                p.color = 0xffffffff.toInt()
                cv.drawCircle(r, r, r * 0.68f, p)
                p.color = 0xff2563eb.toInt()
                cv.drawCircle(r, r, r * 0.48f, p)
            }
            iconName == "rider-arrow" -> {
                sz = (34 * density).roundToInt().coerceAtLeast(34)
                bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
                val cv = Canvas(bmp)
                val r = sz / 2f
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                // Forward direction wedge pointing North (rotated by map bearing expression).
                val cone = android.graphics.Path().apply {
                    moveTo(r, r * 0.08f)
                    lineTo(r * 1.48f, r * 0.86f)
                    lineTo(r * 0.52f, r * 0.86f)
                    close()
                }
                p.color = 0xffffffff.toInt()
                cv.drawPath(cone, p)
                p.color = 0xff2563eb.toInt()
                val inner = android.graphics.Path().apply {
                    moveTo(r, r * 0.22f)
                    lineTo(r * 1.34f, r * 0.82f)
                    lineTo(r * 0.66f, r * 0.82f)
                    close()
                }
                cv.drawPath(inner, p)
                p.color = 0xffffffff.toInt()
                cv.drawCircle(r, r, r * 0.48f, p)
                p.color = 0xff2563eb.toInt()
                cv.drawCircle(r, r, r * 0.34f, p)
            }
            iconName.startsWith("cue-") -> {
                val kind = CueKind.fromWireId(iconName.removePrefix("cue-"))
                sz = (24 * density).roundToInt().coerceAtLeast(26)
                bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
                val cv = Canvas(bmp)
                val r = sz / 2f
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                p.color = 0xffffffff.toInt()
                cv.drawCircle(r, r, r * 0.92f, p)
                p.color = android.graphics.Color.parseColor(kind.colorHex)
                cv.drawCircle(r, r, r * 0.76f, p)
                p.color = 0xffffffff.toInt()
                p.textAlign = Paint.Align.CENTER
                p.typeface = Typeface.DEFAULT_BOLD
                p.textSize = sz * 0.42f
                val baseY = r - (p.descent() + p.ascent()) / 2f
                cv.drawText(kind.label.take(1), r, baseY, p)
            }
            else -> {
                sz = (28 * density).roundToInt().coerceAtLeast(32)
                bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
                val cv = Canvas(bmp)
                val r = sz / 2f
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                p.color = 0xffffffff.toInt()
                cv.drawCircle(r, r, r * 0.92f, p)
                val (fillColor, label) = when {
                    iconName == "pin-start" -> 0xff059669.toInt() to "起"
                    iconName == "pin-end" -> 0xffc23750.toInt() to "终"
                    else -> 0xff27619c.toInt() to iconName.removePrefix("pin-via-")
                }
                p.color = fillColor
                cv.drawCircle(r, r, r * 0.78f, p)
                p.color = 0xffffffff.toInt()
                p.textAlign = Paint.Align.CENTER
                p.typeface = Typeface.DEFAULT_BOLD
                p.textSize = sz * (if (label.length >= 2) 0.36f else 0.44f)
                val baseY = r - (p.descent() + p.ascent()) / 2f
                cv.drawText(label, r, baseY, p)
            }
        }
        s.addImage(iconName, bmp)
        registeredPinIcons.add(iconName)
    }

    private fun shouldShowBends(): Boolean = vm.editing || cameraZoom >= 11.0

    private fun updatePinsSource(force: Boolean = false) {
        val s = style ?: return
        val pins = vm.data.plan.pins
        val crs = activeCrs
        val showBends = shouldShowBends()
        lastShowBends = showBends
        val key = listOf(pins, crs, draggedPinIndex to draggedPinPoint, showBends)
        if (!force && key == plottedPinsKey) return
        plottedPinsKey = key
        var viaNum = 0
        for (i in pins.indices) {
            if (pins[i].shape && !showBends) continue
            val icon = when {
                pins[i].shape -> "pin-bend"
                i == 0 -> "pin-start"
                i == pins.lastIndex -> "pin-end"
                else -> "pin-via-${++viaNum}"
            }
            ensurePinBitmap(s, icon)
        }
        s.getSourceAs<GeoJsonSource>("pins-src")
            ?.setGeoJson(MapStyles.buildPinsGeoJson(pins, crs, draggedPinIndex, draggedPinPoint, showBends))
    }

    fun updateCursorMarker(point: Place?) {
        val s = style ?: return
        if (point == plottedCursor) return
        plottedCursor = point
        ensurePinBitmap(s, "pin-cursor")
        s.getSourceAs<GeoJsonSource>("cursor-src")
            ?.setGeoJson(MapStyles.buildCursorGeoJson(point, activeCrs))
    }

    fun updateRiderOverlay(fix: RiderFix?, force: Boolean = false) {
        val s = style ?: return
        val crs = activeCrs
        if (!force && fix == plottedRiderFix && crs == plottedRiderCrs) return
        plottedRiderFix = fix
        plottedRiderCrs = crs
        if (fix != null) {
            ensurePinBitmap(s, "rider-dot")
            ensurePinBitmap(s, "rider-arrow")
        }
        s.getSourceAs<GeoJsonSource>("rider-acc-src")
            ?.setGeoJson(MapStyles.buildRiderAccuracyGeoJson(fix, crs))
        s.getSourceAs<GeoJsonSource>("rider-src")
            ?.setGeoJson(MapStyles.buildRiderGeoJson(fix, crs))
    }

    fun applyFollowCamera(fix: RiderFix, mode: FollowMode) {
        val m = map ?: return
        if (disposed || mode == FollowMode.FREE) return
        val display = Place(fix.lonWgs84, fix.latWgs84).toDisplay(activeCrs)
        val cur = m.cameraPosition
        val targetZoom = if (cur.zoom < 14.5) 15.5 else cur.zoom
        val targetBearing = when (mode) {
            FollowMode.FOLLOW_HEADING -> if ((fix.speedMps ?: 0f) >= 1.2f && fix.bearingDeg != null) fix.bearingDeg.toDouble() else cur.bearing
            FollowMode.FOLLOW_NORTH -> 0.0
            else -> cur.bearing
        }
        m.animateCamera(
            CameraUpdateFactory.newCameraPosition(
                CameraPosition.Builder()
                    .target(display.coord())
                    .zoom(targetZoom)
                    .bearing(targetBearing)
                    .padding(effectivePadding().let { doubleArrayOf(it.left.toDouble(), it.top.toDouble(), it.right.toDouble(), it.bottom.toDouble()) })
                    .build()
            ),
            260
        )
    }

    private fun updateOverlaySources(force: Boolean = false) {
        val s = style ?: return
        val crs = activeCrs
        val nogos = vm.data.plan.avoid
        val nogoKey = nogos to crs
        if (force || nogoKey != plottedNogosKey) {
            plottedNogosKey = nogoKey
            s.getSourceAs<GeoJsonSource>("nogos-src")?.setGeoJson(MapStyles.buildNogosGeoJson(nogos, crs))
        }
        val risk = vm.focusedRisk
        val riskTrack = vm.preview ?: vm.current
        val riskKey = Triple(risk?.id, riskTrack, crs)
        if (force || riskKey != plottedRiskKey) {
            plottedRiskKey = riskKey
            s.getSourceAs<GeoJsonSource>("risk-highlight-src")?.setGeoJson(MapStyles.buildRiskHighlightGeoJson(riskTrack, risk, crs))
        }
        val fh = if (vm.freehandMode) vm.freehandPoints else emptyList()
        val fhKey = fh to crs
        if (force || fhKey != plottedFreehandKey) {
            plottedFreehandKey = fhKey
            s.getSourceAs<GeoJsonSource>("freehand-src")?.setGeoJson(MapStyles.buildFreehandGeoJson(fh, crs))
        }
        val cues = vm.data.plan.cues
        val cuesKey = cues to crs
        if (force || cuesKey != plottedCuesKey) {
            plottedCuesKey = cuesKey
            for (cp in cues) ensurePinBitmap(s, "cue-${cp.kind.wireId}")
            s.getSourceAs<GeoJsonSource>("cues-src")?.setGeoJson(MapStyles.buildCuesGeoJson(cues, crs))
        }
        updateRidePreviewOverlay(s, crs, force)
    }

    fun refreshRidePreview() {
        val s = style ?: return
        updateRidePreviewOverlay(s, activeCrs, force = false)
    }

    private fun updateRidePreviewOverlay(s: Style, crs: MapCrs, force: Boolean) {
        val ride = vm.previewingRide
        val key = (ride?.id ?: "") to crs
        if (!force && plottedRidePreviewKey == key) return
        val wasEmpty = plottedRidePreviewKey == null || (plottedRidePreviewKey as? Pair<*, *>)?.first == ""
        plottedRidePreviewKey = key

        val srcId = "ride-preview-src"
        val haloId = "ride-preview-halo"
        val lineId = "ride-preview-line"
        if (s.getSource(srcId) == null) {
            s.addSource(GeoJsonSource(srcId))
            s.addLayer(
                org.maplibre.android.style.layers.LineLayer(haloId, srcId).withProperties(
                    org.maplibre.android.style.layers.PropertyFactory.lineColor("#FFFFFF"),
                    org.maplibre.android.style.layers.PropertyFactory.lineWidth(7.5f),
                    org.maplibre.android.style.layers.PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    org.maplibre.android.style.layers.PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    org.maplibre.android.style.layers.PropertyFactory.lineOpacity(0.92f)
                )
            )
            s.addLayer(
                org.maplibre.android.style.layers.LineLayer(lineId, srcId).withProperties(
                    org.maplibre.android.style.layers.PropertyFactory.lineColor("#0EA5E9"),
                    org.maplibre.android.style.layers.PropertyFactory.lineWidth(4.2f),
                    org.maplibre.android.style.layers.PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    org.maplibre.android.style.layers.PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
                )
            )
        }
        val pts = ride?.previewPolyline?.takeIf { it.isNotEmpty() }?.let { TrackParser.decodePolyline6(it) }.orEmpty()
        val fc = if (pts.size >= 2) {
            val linePts = pts.map { p -> val d = p.toDisplay(crs); Point.fromLngLat(d.lon, d.lat) }
            FeatureCollection.fromFeature(org.maplibre.geojson.Feature.fromGeometry(org.maplibre.geojson.LineString.fromLngLats(linePts)))
        } else {
            FeatureCollection.fromFeatures(emptyList())
        }
        s.getSourceAs<GeoJsonSource>(srcId)?.setGeoJson(fc)

        if (pts.size >= 2 && (wasEmpty || force)) {
            val m = map ?: return
            if (view.width > 0 && view.height > 0) {
                val bounds = LatLngBounds.Builder()
                pts.forEach { bounds.include(it.toDisplay(crs).coord()) }
                val pad = effectivePadding()
                m.animateCamera(CameraUpdateFactory.newLatLngBounds(bounds.build(), pad.left, pad.top, pad.right, pad.bottom), 360)
            }
        }
    }

    private fun loadStyleInternal(key: StyleKey, opts: MapStyleOptions) {
        val m = map ?: return
        if (disposed) return
        val seq = ++styleLoadSeq
        loadingStyleKey = key
        val nextCrs = if (key.online) key.basemap.crs else MapCrs.WGS84
        val previousCrs = activeCrs
        val preservedWgsCenter = m.cameraPosition.target?.let {
            Place(it.longitude, it.latitude).fromDisplay(previousCrs)
        }
        val preservedZoom = m.cameraPosition.zoom
        val preservedBearing = m.cameraPosition.bearing

        val useOfflineOsmCorridor = !key.online && vm.hasOfflineVectorStyle()
        val styleJson = runCatching {
            when {
                key.online -> MapStyles.buildStyleJson(opts, ::loadBaseStyleText)
                useOfflineOsmCorridor -> {
                    val osmText = vm.offlinePreparer.localOfflineStyleUri?.let { uriStr ->
                        runCatching { java.io.File(java.net.URI(uriStr)).readText() }.getOrNull()
                    }
                    if (osmText != null) {
                        vm.notifyOfflineMapFallbackOnce()
                        osmText
                    } else {
                        MapStyles.buildOfflineFallbackStyle(offlineStyleRaw, opts)
                    }
                }
                else -> MapStyles.buildOfflineFallbackStyle(offlineStyleRaw, opts)
            }
        }.getOrElse { err ->
            Log.e(TAG, "failed to build ${key.basemap.id} style json", err)
            if (key.online) return loadStyleInternal(key.copy(online = false), opts)
            offlineStyleRaw
        }

        val t0 = System.nanoTime()
        m.setStyle(Style.Builder().fromJson(styleJson)) { loaded ->
            if (disposed || seq != styleLoadSeq) return@setStyle
            style = loaded
            lastStyleKey = key
            loadingStyleKey = null
            if (key.online) {
                fellBackOffline = false
                lastRecoveryRevision = vm.mapStyleRevision
            }
            failed = false
            activeCrs = nextCrs
            lastShowAlt = null
            lastShowHeat = null
            dimmed = null
            plotted = emptyList()
            plottedPlan = null
            plottedCrs = nextCrs
            plottedPinsKey = null
            plottedCursor = null
            plottedNogosKey = null
            plottedRiskKey = null
            plottedFreehandKey = null
            plottedCuesKey = null
            plottedRidePreviewKey = null
            registeredPinIcons.clear()
            lastZoom = -1.0

            val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
            Log.i(
                TAG,
                "style loaded basemap=${key.basemap.id} online=${key.online} crs=$nextCrs within=${key.useWithin} ms=${"%.1f".format(elapsedMs)}"
            )

            if (previousCrs != nextCrs && preservedWgsCenter != null) {
                val movedCenter = preservedWgsCenter.toDisplay(nextCrs)
                m.moveCamera(
                    CameraUpdateFactory.newCameraPosition(
                        CameraPosition.Builder()
                            .target(movedCenter.coord())
                            .zoom(preservedZoom.coerceIn(2.0, if (key.online) key.basemap.maxZoom else 18.0))
                            .bearing(preservedBearing)
                            .build()
                    )
                )
            }

            syncCameraMetrics(force = true)
            applyLayerVisibility()
            val sel = pendingSelection ?: vm.data
            plotTracks(sel, pendingEditing, pendingPreview, pendingFocus)
            updatePinsSource(force = true)
            updateOverlaySources(force = true)
            updateRiderOverlay(vm.riderFix, force = true)
            view.post {
                if (!disposed && seq == styleLoadSeq) {
                    if (!fitted) fit()
                    syncCameraMetrics(force = true)
                    updateAltHint()
                    mapReady = true
                }
            }
        }
    }

    fun updateViewportInsets(newInsets: ViewportInsets) {
        if (insets == newInsets) return
        insets = newInsets
    }

    fun destroy() {
        disposed = true
        map = null
        style = null
        view.onDestroy()
    }

    private fun syncCameraMetrics(force: Boolean) {
        val m = map ?: return
        val cam = m.cameraPosition
        if (force || abs(cam.zoom - lastScaleZoom) >= 0.08) {
            lastScaleZoom = cam.zoom
            cameraZoom = cam.zoom
            val tgt = cam.target
            if (tgt != null) {
                val wgs = Place(tgt.longitude, tgt.latitude).fromDisplay(activeCrs)
                cameraLat = wgs.lat
                metersPerPixel = m.projection.getMetersPerPixelAtLatitude(tgt.latitude)
            }
        }
        val normBearing = MapViewport.normalizeBearing(cam.bearing)
        if (force || abs(normBearing - lastCompassBearing) >= 0.8) {
            lastCompassBearing = normBearing
            cameraBearing = normBearing
        }
        if (shouldShowBends() != lastShowBends) {
            updatePinsSource()
        }
    }

    /** Returns camera target in WGS-84. */
    fun target(): Place? = map?.cameraPosition?.target?.let {
        Place(it.longitude, it.latitude).fromDisplay(activeCrs)
    }

    fun visibleTiles(): List<String> {
        val b = map?.projection?.visibleRegion?.latLngBounds ?: return emptyList()
        val sw = Place(b.longitudeWest, b.latitudeSouth).fromDisplay(activeCrs)
        val ne = Place(b.longitudeEast, b.latitudeNorth).fromDisplay(activeCrs)
        return viewportTiles(sw.lon, sw.lat, ne.lon, ne.lat)
    }

    fun zoom(by: Double) {
        userMovedCamera = true
        map?.animateCamera(CameraUpdateFactory.zoomBy(by), 180)
    }

    fun resetNorth() {
        val m = map ?: return
        val cur = m.cameraPosition
        m.animateCamera(
            CameraUpdateFactory.newCameraPosition(CameraPosition.Builder(cur).bearing(0.0).build()),
            260
        )
    }

    fun resetPitch() {
        val m = map ?: return
        val cur = m.cameraPosition
        m.animateCamera(
            CameraUpdateFactory.newCameraPosition(CameraPosition.Builder(cur).tilt(0.0).build()),
            220
        )
    }

    private fun effectivePadding(): CameraPadding =
        MapViewport.computeCameraPadding(view.width, view.height, density, insets)

    fun fit() {
        val m = map ?: return
        if (view.width <= 0 || view.height <= 0) return
        val vertices = vm.current?.let { it.nodes + (vm.data.other ?: vm.data.amap)?.line?.nodes.orEmpty() }
            ?: vm.data.plan.points
        if (vertices.isEmpty()) {
            val disp = vm.startupCenter.toDisplay(activeCrs)
            m.moveCamera(CameraUpdateFactory.newLatLngZoom(disp.coord(), 11.5))
            syncCameraMetrics(force = true)
            fitted = true
            return
        }
        if (vertices.size == 1) {
            center(vertices.first())
            fitted = true
            return
        }
        val bounds = LatLngBounds.Builder()
        vertices.forEach { bounds.include(it.toDisplay(activeCrs).coord()) }
        val pad = effectivePadding()
        m.moveCamera(CameraUpdateFactory.newLatLngBounds(bounds.build(), pad.left, pad.top, pad.right, pad.bottom))
        syncCameraMetrics(force = true)
        fitted = true
    }

    fun center(p: Place, zoomLevel: Double? = null) {
        val m = map ?: return
        val disp = p.toDisplay(activeCrs)
        val maxZ = if (vm.onlineMap) vm.basemap.maxZoom else 18.0
        val targetZoom = (zoomLevel ?: max(14.5, m.cameraPosition.zoom)).coerceIn(2.0, maxZ)
        // Always keep persistent camera padding at 0 so gesture/crosshair/picking share one exact frame.
        m.moveCamera(CameraUpdateFactory.newLatLngZoom(disp.coord(), targetZoom))
        if (view.width > 0 && view.height > 0) {
            val pad = effectivePadding()
            val safeCenterX = (pad.left + (view.width - pad.right)) / 2f
            val safeCenterY = (pad.top + (view.height - pad.bottom)) / 2f
            val dx = view.width / 2f - safeCenterX
            val dy = view.height / 2f - safeCenterY
            val shifted = m.projection.fromScreenLocation(PointF(view.width / 2f + dx, view.height / 2f + dy))
            m.moveCamera(CameraUpdateFactory.newLatLngZoom(shifted, targetZoom))
        }
        syncCameraMetrics(force = true)
    }

    fun ensureVisible(p: Place) {
        val m = map ?: return
        if (disposed || view.width <= 0 || view.height <= 0) return
        val pos = wgs84ToScreen(p) ?: return
        if (MapViewport.isPointInSafeProfileView(pos.x, pos.y, view.width, view.height, insets)) return
        val pad = effectivePadding()
        val safeCenterX = (pad.left + (view.width - pad.right)) / 2f
        val safeCenterY = (pad.top + (view.height - pad.bottom)) / 2f
        val nextCenter = m.projection.fromScreenLocation(
            PointF(view.width / 2f + (pos.x - safeCenterX), view.height / 2f + (pos.y - safeCenterY))
        )
        m.easeCamera(CameraUpdateFactory.newLatLng(nextCenter), 160)
    }

    fun moveToStartup(p: Place) {
        val m = map ?: return
        if (disposed || userMovedCamera || vm.data.plan.pins.isNotEmpty() || lastStartupCenter == p) return
        lastStartupCenter = p
        lastInChinaRegion = MapStyles.isPointInChinaLabelZone(p.lon, p.lat)
        m.moveCamera(CameraUpdateFactory.newLatLngZoom(p.toDisplay(activeCrs).coord(), 11.5))
        syncCameraMetrics(force = true)
        updateRegionLabelsIfNeeded()
    }

    fun recenterStartup(p: Place) {
        if (disposed) return
        userMovedCamera = false
        lastStartupCenter = p
        lastInChinaRegion = MapStyles.isPointInChinaLabelZone(p.lon, p.lat)
        map?.moveCamera(CameraUpdateFactory.newLatLngZoom(p.toDisplay(activeCrs).coord(), 11.5))
        syncCameraMetrics(force = true)
        updateRegionLabelsIfNeeded()
    }

    private fun updateAltHint() {
        val current = vm.current
        val other = (vm.data.other ?: vm.data.amap)?.line
        if (vm.editing || vm.immersiveMap || !vm.showAlternatives || current == null || other == null) {
            altHint = null
            return
        }
        if (cachedAltHintTrack !== current || cachedAltHintOther !== other) {
            cachedAltHintTrack = current
            cachedAltHintOther = other
            cachedAltHintPoint = (1..38).map { other.at(it / 39.0) }.maxByOrNull { p ->
                current.nodes.minOf { p.distance(it) }
            }
        }
        val pt = cachedAltHintPoint ?: run { altHint = null; return }
        val sc = wgs84ToScreen(pt) ?: run { altHint = null; return }
        if (sc.x in 0f..view.width.toFloat() && sc.y in (112f * density)..(view.height - 32f * density)) {
            altHint = AltHintState(label = delta(current, other), xPx = sc.x, yPx = sc.y)
        } else {
            altHint = null
        }
    }

    private fun applyLayerVisibility() {
        val s = style ?: return
        val showAlt = vm.showAlternatives
        if (lastShowAlt != showAlt) {
            lastShowAlt = showAlt
            val v = if (showAlt) Property.VISIBLE else Property.NONE
            s.getLayer("alternative-halo")?.setProperties(visibility(v))
            s.getLayer("alternative-line")?.setProperties(visibility(v))
        }
        val showHeat = vm.showHeatmap
        if (lastShowHeat != showHeat) {
            lastShowHeat = showHeat
            val v = if (showHeat) Property.VISIBLE else Property.NONE
            s.getLayer("custom-heatmap-layer")?.setProperties(visibility(v))
        }
    }

    private fun dashes(force: Boolean = false) {
        val s = style ?: return
        val t = plotted.firstOrNull()
        val zoom = map?.cameraPosition?.zoom ?: return
        if (!force && abs(lastZoom - zoom) < 0.5) return
        lastZoom = zoom
        val source = s.getSourceAs<GeoJsonSource>("dash") ?: return
        if (t == null) {
            source.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
            return
        }
        val crs = activeCrs
        val pixel = 78271.51696 * cos(Math.toRadians(t.nodes.first().lat)) / 2.0.pow(zoom)
        val span = max(pixel * 15, t.meters / 1200)
        val parts = mutableListOf<List<Point>>()
        var s0 = 0.0
        var i = 1
        fun coord(p: Place): Point {
            val d = p.toDisplay(crs)
            return Point.fromLngLat(d.lon, d.lat)
        }
        while (s0 < t.meters) {
            val s1 = min(t.meters, s0 + .5 * span)
            val part = mutableListOf(coord(t.at(s0 / t.meters)))
            while (i < t.nodes.size && t.along[i] < s1) {
                if (t.along[i] > s0) part.add(coord(t.nodes[i]))
                i++
            }
            part.add(coord(t.at(s1 / t.meters)))
            parts.add(part)
            s0 += span
        }
        source.setGeoJson(MultiLineString.fromLngLats(parts))
    }

    fun plot(selection: Board, editing: Boolean, preview: Track?, focus: Int) {
        pendingSelection = selection
        pendingEditing = editing
        pendingPreview = preview
        pendingFocus = focus
        reloadStyleIfNeeded()
        plotTracks(selection, editing, preview, focus)
        updatePinsSource()
        updateOverlaySources()
    }

    private fun plotTracks(selection: Board, editing: Boolean, preview: Track?, focus: Int) {
        val s = style ?: return
        applyLayerVisibility()
        if (dimmed != editing) {
            dimmed = editing
            val op = if (editing) 0.35f else 0.98f
            s.getLayer("route-halo")?.setProperties(lineOpacity(if (editing) 0.35f else 0.94f))
            s.getLayer("route-line")?.setProperties(lineOpacity(op))
        }
        val crs = activeCrs
        val crsChanged = plottedCrs != crs
        val altTrack = if (editing) null else (selection.other ?: selection.amap)?.line
        val splitAlong = if (!editing && vm.rideProgress.status != RideStatus.IDLE && vm.rideProgress.alongM > 1.0) {
            vm.rideProgress.alongM
        } else 0.0
        val lines = listOf(altTrack, selection.route, preview)
        val names = listOf("alternative", "route", "preview")
        for (i in lines.indices) {
            val track = lines[i]
            val sameTrack = !crsChanged && plotted.size == 3 && plotted[i] === track &&
                (i != 1 || (plottedPlan == selection.plan && abs(plottedSplitAlongM - splitAlong) < 1.0))
            if (sameTrack) continue
            val source = s.getSourceAs<GeoJsonSource>(names[i]) ?: continue
            if (track == null) {
                source.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
                if (i == 1) {
                    s.getSourceAs<GeoJsonSource>("route-ridden")?.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
                }
            } else if (i == 1) {
                if (splitAlong > 1.0) {
                    val (ridden, remaining) = RouteProgressEngine.splitTrackAtAlong(track, splitAlong)
                    val remColor = RoutePalette.colorForStrategy(selection.plan.mode)
                    s.getSourceAs<GeoJsonSource>("route-ridden")?.setGeoJson(MapStyles.buildSimpleLineGeoJson(ridden, crs))
                    source.setGeoJson(MapStyles.buildSimpleLineGeoJson(remaining, crs, remColor))
                } else {
                    s.getSourceAs<GeoJsonSource>("route-ridden")?.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
                    source.setGeoJson(MapStyles.buildRouteSegmentsGeoJson(selection.plan, track, crs))
                }
            } else {
                val pts = track.nodes.map {
                    val d = it.toDisplay(crs)
                    Point.fromLngLat(d.lon, d.lat)
                }
                source.setGeoJson(LineString.fromLngLats(pts))
            }
        }
        val dashChanged = crsChanged || plotted.firstOrNull() !== lines.first()
        plotted = lines
        plottedPlan = selection.plan
        plottedCrs = crs
        plottedSplitAlongM = splitAlong
        if (dashChanged) dashes(true)
        if (lastFocus != focus) {
            lastFocus = focus
            if (!editing) fit()
        } else if (!fitted) {
            fitted = true
            if (!editing && !userMovedCamera) fit()
        }
        updateAltHint()
    }
}
