package cn.meridian.pocket

import android.content.Context
import android.graphics.PointF
import android.graphics.RectF
import android.util.Log
import androidx.compose.runtime.*
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.textField
import org.maplibre.android.style.layers.PropertyFactory.visibility
import org.maplibre.android.style.layers.SymbolLayer
import kotlin.math.*
import kotlinx.coroutines.*
import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap

fun Place.coord() = LatLng(lat, lon)

private data class StyleKey(
    val basemap: BasemapId,
    val dark: Boolean,
    val online: Boolean,
    val customUrl: String,
    val heatmapUrl: String,
    val showContours: Boolean,
    val hillshade:Boolean,
    val useWithin: Boolean
)

class NativeMap(private val context: Context, internal val vm: Planner) {
    // SurfaceView hardware overlay avoids TextureView GPU readback stalls during Compose pan/zoom.
    val view = MapView(context, MapLibreMapOptions.createFromAttributes(context).textureMode(false)
        .localIdeographFontFamilyEnabled(true).localIdeographFontFamily("sans-serif"))
    internal var style: Style? by mutableStateOf(null)
    internal var map: MapLibreMap? = null
    internal val density = context.resources.displayMetrics.density
    private val baseStyleCache = ConcurrentHashMap<String, String>()
    private val baseSymbolIdsCache = ConcurrentHashMap<String, List<String>>()

    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    internal val renderer=MapRenderer(this,vm,scope)
    private val contours=MapContours(this,vm,scope)
    private var styleJob:Job?=null
    private var fitJob:Job?=null
    private var awaitingTrack:Track?=null
    private var progressVersion:Long?=null
    private var reportedStart=-1L
    fun expectProgressFrame(line:Track?, version:Long) {
        progressVersion=version.takeIf { line!=null && line===vm.progressLine && reportedStart!=vm.routeStartedAt }
    }
    private var frameStart=0L
    private var frameQuery=0L
    private var logged=java.lang.ref.WeakReference<Track>(null)
    private var awaitingVersion=0L
    internal var labelGeneration by mutableIntStateOf(0)
    internal var cameraMoving by mutableStateOf(false)
    internal val labelObstacles=mutableStateMapOf<String, androidx.compose.ui.geometry.Rect>()
    private val offlineStyleRaw: String by lazy {
        context.assets.open("style.json").bufferedReader().use { it.readText() }
    }

    var failed by mutableStateOf(false)
    var baseMissing by mutableStateOf(false); private set
    var offlineDisplay by mutableStateOf(false); private set
    var mapReady by mutableStateOf(false); private set
    var cameraZoom by mutableDoubleStateOf(11.5); private set
    var cameraLat by mutableDoubleStateOf(vm.startupCenter.lat); private set
    var cameraBearing by mutableDoubleStateOf(0.0); private set
    var tilted by mutableStateOf(false); private set
    var metersPerPixel by mutableDoubleStateOf(0.0); private set
    var activeCrs by mutableStateOf(MapCrs.WGS84); private set
    internal var placingWithCrosshair by mutableStateOf(false)
    var usingWithinMode by mutableStateOf(false); private set

    private var insets: ViewportInsets = ViewportInsets()
    internal var disposed = false
    internal var draggedPinIndex by mutableIntStateOf(-1)
    internal var draggedPinPoint by mutableStateOf<Place?>(null)
    private var lastStyleKey: StyleKey? = null
    private var loadingStyleKey: StyleKey? = null
    private var fellBackOffline = false
    private var lastRecoveryRevision = -1
    private var styleLoadSeq = 0
    private var lastScaleZoom = -1.0
    private var lastCompassBearing = 999.0
    private var lastFocus = -1
    private var lastInChinaRegion: Boolean = true
    private var fitted = false
    internal var userMovedCamera = false
    private var lastStartupCenter: Place? = null
    private var pitchLimit = -1.0
    init {
        view.onCreate(null)
        view.addOnStyleImageMissingListener { id ->
            if (!disposed) renderer.restoreSymbol(id)
        }
        view.addOnDidFailLoadingMapListener { _ ->
            Log.w(TAG, "map load error")
            val key = loadingStyleKey
            if (style == null && key != null && key.online) {
                Log.w(TAG, "online style unavailable, falling back to offline style")
                fellBackOffline = true
                lastRecoveryRevision=vm.mapStyleRevision
                loadStyleInternal(key.copy(online = false), vm.currentMapStyleOptions(useWithin = false, inChinaRegion = lastInChinaRegion))
            } else if (style == null) {
                failed = true
                mapReady = true
            }
        }

        view.addOnDidFinishRenderingFrameListener { _,_,_ ->
            if (disposed || !vm.mapVisible) return@addOnDidFinishRenderingFrameListener
            progressVersion?.let { expected ->
                if(vm.progressLine==null) progressVersion=null
                else if(map?.queryRenderedFeatures(RectF(0f,0f,view.width.toFloat(),view.height.toFloat()),"preview-line")?.any {
                    it.hasProperty("renderId") && it.getNumberProperty("renderId")?.toLong()==expected
                }==true) {
                    reportedStart=vm.routeStartedAt
                    progressVersion=null
                    Log.i(TAG,"firstLegFrame elapsedMs="+(SystemClock.elapsedRealtime()-reportedStart))
                }
            }
            val line=awaitingTrack ?: return@addOnDidFinishRenderingFrameListener
            if(!vm.mapVisible || line!==vm.current || disposed) return@addOnDidFinishRenderingFrameListener
            val now=SystemClock.elapsedRealtime()
            if(now-frameQuery<32)return@addOnDidFinishRenderingFrameListener
            frameQuery=now
            val bounds=RectF(0f,0f,view.width.toFloat(),view.height.toFloat())
            if(map?.queryRenderedFeatures(bounds,"route-line")?.any {
                it.hasProperty("renderId") && it.getNumberProperty("renderId")?.toLong()==awaitingVersion
            }==true){
                awaitingTrack=null
                logged=java.lang.ref.WeakReference(line)
                Log.i(TAG,"routeFrame elapsedMs=${now-frameStart} uptimeMs=$now points=${line.nodes.size}")
            }
        }
        view.getMapAsync { m ->
            if (disposed) return@getMapAsync
            map = m
            detectMarkerRenderer()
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
            bindGestures(vm,m)
            lastStartupCenter = vm.startupCenter
            lastInChinaRegion = MapStyles.isPointInChinaLabelZone(vm.startupCenter.lon, vm.startupCenter.lat)
            val startCrs = if (vm.onlineMap) vm.basemap.crs else MapCrs.WGS84
            activeCrs = startCrs
            val initDisplay = vm.startupCenter.toDisplay(startCrs)
            m.moveCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder()
                .target(initDisplay.coord()).zoom(11.5).tilt(vm.mapTilt.coerceAtMost(maxMapPitch(11.5))).build()))
            syncCameraMetrics(force = true)

            m.addOnCameraMoveStartedListener { reason ->
                cameraMoving = true
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) {
                    userMovedCamera = true
                    fitJob?.cancel()
                }
            }
            m.addOnCameraMoveListener {
                if (disposed) return@addOnCameraMoveListener
                syncCameraMetrics(force = false)
                if (vm.editing) sampleCrosshair()?.let(vm::move)
            }
            m.addOnCameraIdleListener {
                if (disposed) return@addOnCameraIdleListener
                cameraMoving = false
                syncCameraMetrics(force = true)

                updateRegionLabelsIfNeeded()
                labelGeneration++
                renderer.zoomSettled()
                contours.refresh()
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
        hillshade = vm.hillshade,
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
        val ids=baseSymbolIdsCache[baseName] ?: return
        for (id in ids) {
            (s.getLayer(id) as? SymbolLayer)?.setProperties(textField(expr))
        }
    }

    internal fun shouldShowBends()=vm.mapEditing && vm.tab==AppTab.MAP
    internal fun updatePinsSource()=renderer.pins()
    fun updateCursorMarker(point:Place?)=renderer.cursor(point)
    fun refreshRidePreview()=renderer.refreshRidePreview()
    internal fun expectRouteFrame(line:Track?,since:Long,version:Long){
        awaitingVersion=version
        frameStart=since
        frameQuery=0
        awaitingTrack=line?.takeUnless { it===logged.get() }
    }

    fun plot(selection:Board,editing:Boolean,preview:Track?,focus:Int){
        ensureOnlineStyleIfNeeded()
        if(style==null)return
        renderer.plot(selection,editing,preview)
        if(vm.mapVisible && vm.showContours)contours.refresh()
        if(!editing && (lastFocus!=focus || !fitted && !userMovedCamera)){
            lastFocus=focus
            fit()
        }
    }

    fun ensureOnlineStyleIfNeeded()=reloadStyleIfNeeded()
    fun retryBasemap() {
        lastStyleKey = null
        fellBackOffline = false
        reloadStyleIfNeeded()
    }

    internal fun reportCoverage(active:Style, visible:Boolean) {
        val key=lastStyleKey ?: return
        if(disposed || style!==active || loadingStyleKey!=null)return
        if(!visible && key.online && vm.hasCachedOfflineMapForCurrentRoute()){
            fellBackOffline=true
            lastRecoveryRevision=vm.mapStyleRevision
            loadStyleInternal(key.copy(online=false),vm.currentMapStyleOptions())
            return
        }
        baseMissing=!visible
        if(visible && !key.online)vm.notifyOfflineMapFallbackOnce()
    }
    private fun reloadStyleIfNeeded() {
        val m = map ?: return
        if (disposed) return
        val key = currentStyleKey()
        if(fellBackOffline && key.online && vm.mapStyleRevision==lastRecoveryRevision &&
            (key.copy(online=false)==lastStyleKey || key.copy(online=false)==loadingStyleKey))return
        val recovering = fellBackOffline && key.online && vm.mapStyleRevision != lastRecoveryRevision
        if (!recovering && key == lastStyleKey && loadingStyleKey==null && style != null) return
        if (!recovering && key == loadingStyleKey) return
        if (recovering) lastRecoveryRevision = vm.mapStyleRevision
        m.setMaxZoomPreference(if (key.online) key.basemap.maxZoom else 18.0)
        loadStyleInternal(
            key,
            vm.currentMapStyleOptions(useWithin = key.useWithin, inChinaRegion = lastInChinaRegion)
        )
    }
    private fun loadStyleInternal(key: StyleKey, opts: MapStyleOptions) {
        val m = map ?: return
        if (disposed) return
        val seq = ++styleLoadSeq
        loadingStyleKey = key
        val nextCrs = if (key.online) key.basemap.crs else MapCrs.WGS84

        val cache=vm.offlinePreparer
        styleJob?.cancel()
        contours.clear()
        styleJob=scope.launch {
            val cached=if(key.online)null else withContext(Dispatchers.IO){cache.localOfflineStyleUri}
            val styleJson=try {
                withContext(Dispatchers.Default) {
                    when {
                        key.online-> {
                            val json=MapStyles.buildStyleJson(opts,::loadBaseStyleText)
                            currentBaseStyleName(key.basemap)?.let { name ->
                                baseSymbolIdsCache.getOrPut(name){ MapStyles.localizedSymbolLayerIds(loadBaseStyleText(name)) }
                            }
                            json
                        }
                        cached!=null -> runCatching {
                            MapStyles.restoreOfflineVectors(java.io.File(java.net.URI(cached)).readText(),opts)
                        }.getOrElse {MapStyles.buildOfflineFallbackStyle(offlineStyleRaw,opts)}
                        else->MapStyles.buildOfflineFallbackStyle(offlineStyleRaw,opts)
                    }
                }
            } catch(e: CancellationException){throw e}
            catch(e: Exception){
                if(key.online){
                    fellBackOffline=true
                    lastRecoveryRevision=vm.mapStyleRevision
                    loadStyleInternal(key.copy(online=false),opts)
                    return@launch
                }
                MapStyles.buildOfflineFallbackStyle("""{"version":8,"sources":{},"layers":[]}""",opts)
            }
            if(disposed || seq!=styleLoadSeq)return@launch
            baseMissing=false
            offlineDisplay=!key.online
            style=null
            awaitingTrack=null
            renderer.clear()
            val previousCrs = activeCrs
            val camera = m.cameraPosition
            val preservedWgsCenter = camera.target?.let {
                Place(it.longitude, it.latitude).fromDisplay(previousCrs)
            }
            val t0 = System.nanoTime()
            m.setStyle(Style.Builder().fromJson(styleJson)) { loaded ->
                if (disposed || seq != styleLoadSeq) return@setStyle
                style = loaded
                renderer.bindOverlay(loaded)
                if (tilted) updateBuildings()
                labelGeneration++
                lastStyleKey = key
                loadingStyleKey = null
                if (key.online) {
                    fellBackOffline = false
                    lastRecoveryRevision = vm.mapStyleRevision
                }
                failed = false

                activeCrs=nextCrs
                val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
                Log.i(
                    TAG,
                    "style loaded basemap=${key.basemap.id} online=${key.online} crs=$nextCrs within=${key.useWithin} ms=${"%.1f".format(elapsedMs)}"
                )

                if (previousCrs != nextCrs && preservedWgsCenter != null) {
                    val movedCenter = preservedWgsCenter.toDisplay(nextCrs)
                    m.moveCamera(
                        CameraUpdateFactory.newCameraPosition(
                            CameraPosition.Builder(camera)
                                .target(movedCenter.coord())
                                .zoom(camera.zoom.coerceIn(2.0, if (key.online) key.basemap.maxZoom else 18.0))
                                .build()
                        )
                    )
                }
                syncCameraMetrics(force=true)
                plot(vm.data,vm.editing,vm.preview,vm.focusRequest)
                updateCursorMarker(vm.profileCursor?.let{(vm.preview ?: vm.current)?.at(it)})
                view.post {
                    if(!disposed && seq==styleLoadSeq) {
                        if(!fitted && !userMovedCamera)fit()
                        contours.refresh()
                        mapReady=true
                    }
                }
            }
        }
    }

    fun updateViewportInsets(newInsets:ViewportInsets) {
        if(insets==newInsets)return
        insets=newInsets
        if(!userMovedCamera && !vm.editing && vm.current!=null && vm.previewingRide==null && vm.tab==AppTab.MAP)fit()
        else metersPerPixel = scaleResolution()
    }
    fun destroy() {
        disposed = true
        scope.cancel()
        map = null
        style = null
        view.onDestroy()
    }

    internal fun syncCameraMetrics(force: Boolean) {
        val m = map ?: return
        val cam = m.cameraPosition
        val limit = maxMapPitch(cam.zoom)
        if (abs(limit - pitchLimit) >= .1 || force && limit != pitchLimit) {
            pitchLimit = limit
            m.setMaxPitchPreference(limit)
        }
        vm.mapTilt = cam.tilt.coerceAtMost(limit)
        val perspective = isPerspective(vm.mapTilt)
        if (tilted != perspective) { tilted = perspective; updateBuildings() }
        if (force || abs(cam.zoom - lastScaleZoom) >= 0.08) {
            lastScaleZoom = cam.zoom
            cameraZoom = cam.zoom
            val tgt = cam.target
            if (tgt != null) {
                val wgs = Place(tgt.longitude, tgt.latitude).fromDisplay(activeCrs)
                cameraLat = wgs.lat
                metersPerPixel = scaleResolution()
            }
        }
        val normBearing = MapViewport.normalizeBearing(cam.bearing)
        if (force || abs(normBearing - lastCompassBearing) >= 0.8) {
            lastCompassBearing = normBearing
            cameraBearing = normBearing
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
            CameraUpdateFactory.newCameraPosition(CameraPosition.Builder(cur).bearing(0.0).tilt(0.0).build()),
            260
        )
    }

    private fun updateBuildings() {
        style?.getLayer(BUILDINGS_3D)?.setProperties(visibility(if (tilted) Property.VISIBLE else Property.NONE))
    }

    fun togglePerspective() = changePitch(if (tilted) 0.0 else PERSPECTIVE_PITCH)
    fun resetPitch() = changePitch(0.0)
    private fun changePitch(angle: Double) {
        val m = map ?: return
        fitJob?.cancel()
        userMovedCamera = true
        m.easeCamera(CameraUpdateFactory.tiltTo(angle.coerceAtMost(maxMapPitch(m.cameraPosition.zoom))), 280)
    }

    internal fun effectivePadding(): CameraPadding =
        MapViewport.computeCameraPadding(view.width, view.height, density, insets)

    fun fit() {
        if(map==null || view.width<=0 || view.height<=0)return
        val alt=if(vm.showAlternatives)(vm.data.other ?: vm.data.amap)?.line else null
        fitPoints(vm.current?.nodes ?: vm.data.plan.points,alt?.nodes.orEmpty())
    }

    internal fun fitPoints(vertices:List<Place>,extra:List<Place> = emptyList()){
        val m=map ?: return
        val crs=activeCrs
        fitJob?.cancel()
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

        fitJob=scope.launch {
            val bounds=renderer.bounds(vertices,extra,crs)
            if(disposed || crs!=activeCrs || view.width==0 || view.height==0)return@launch
            val pad=effectivePadding()
            val camera=m.cameraPosition
            m.moveCamera(CameraUpdateFactory.newLatLngBounds(bounds,camera.bearing,camera.tilt,pad.left,pad.top,pad.right,pad.bottom))
            syncCameraMetrics(force=true)
            fitted=true
        }
    }

    fun center(p: Place, zoomLevel: Double? = null) {
        val m = map ?: return
        fitJob?.cancel()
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

}
