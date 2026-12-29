package cn.meridian.pocket

import android.util.Log
import android.graphics.Bitmap
import androidx.compose.runtime.*
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.lineOpacity
import org.maplibre.android.style.layers.PropertyFactory.visibility
import org.maplibre.android.style.sources.GeoJsonSource

import kotlinx.coroutines.*
import java.lang.ref.WeakReference
import org.maplibre.android.geometry.LatLngBounds

internal class MapRenderer(
    private val native:NativeMap, private val vm:Planner, private val scope:CoroutineScope
) {
    private var nextVersion=0L
    private val atlas=MapMarkerAtlas(vm,native.density)
    private var textureMarkers: MapMarkerTextures? = null
    val textureCount get() = textureMarkers?.count ?: 0
    private var cursorPoint: Place? = null
    private val keys=mutableMapOf<String,Any?>()
    private val jobs=mutableMapOf<String,Job>()
    private val style get()=native.style
    private val activeCrs get()=native.activeCrs
    var bubbleImages by mutableStateOf(emptyMap<String,Bitmap>())
    var offlineLabels by mutableStateOf(emptyList<Pair<Place,Bitmap>>())
    fun bindOverlay(style:Style) {
        for (name in listOf("pin-start", "pin-end", "pin-cursor")) atlas.register(style, name)
        for (id in listOf("cue-bubbles","offline-pin-text"))
            style.getLayer(id)?.setProperties(visibility(Property.NONE))
        for(id in listOf("cues-layer","pins-layer","cursor-layer"))
            style.getLayer(id)?.setProperties(visibility(Property.VISIBLE))
    }
    fun restoreSymbol(name:String) {
        style?.let { atlas.restore(it, name) }
    }
    fun enableTextureMarkers() {
        if (textureMarkers != null) return
        Log.i(TAG, "SwiftShader native marker textures")
        textureMarkers = MapMarkerTextures(native)
        val s = style ?: return
        for (id in listOf("pins-src","cues-src","cursor-src")) {
            jobs.remove(id)?.cancel()
            keys.remove(id)
            s.getSourceAs<GeoJsonSource>(id)?.setGeoJson(MapStyles.emptyFeatureCollection().toString())
        }
        plot(vm.data, vm.editing, vm.preview)
        cursor(cursorPoint)
    }
    private var dimmed:Boolean?=null
    private var lastShowAlt:Boolean?=null
    private var lastShowHeat:Boolean?=null
    private var overview=false

    private class Framing(line:List<Place>,alt:List<Place>,val crs:MapCrs,val box:LatLngBounds) {
        val geometry=WeakReference(line)
        val alternative=WeakReference(alt)
    }
    private var framing:Framing?=null
    suspend fun bounds(vertices:List<Place>,extra:List<Place>,crs:MapCrs):LatLngBounds {
        val prior=framing
        if(prior!=null && prior.crs==crs && prior.geometry.get()===vertices && prior.alternative.get()===extra)
            return prior.box
        val box=withContext(Dispatchers.Default) {
            val builder=LatLngBounds.Builder()
            for(p in vertices)builder.include(p.toDisplay(crs).coord())
            for(p in extra)builder.include(p.toDisplay(crs).coord())
            builder.build()
        }
        framing=Framing(vertices,extra,crs,box)
        return box
    }

    fun clear(){
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        keys.clear()
        atlas.reset()
        textureMarkers?.clear()
        lastShowAlt=null
        lastShowHeat=null
        dimmed=null
        bubbleImages=emptyMap()
        offlineLabels=emptyList()
    }

    private fun <T> submit(id:String,key:Any?,make:()->T,commit:(Style,T)->Unit) {
        val target=style ?: return
        if(keys.containsKey(id) && keys[id]==key)return
        keys[id]=key
        jobs[id]?.cancel()
        jobs[id]=scope.launch {
            try {
                val value=withContext(Dispatchers.Default){ make() }
                if(style===target && keys[id]==key)commit(target,value)
            } catch(e: CancellationException){throw e}
            catch(e:Exception){
                keys.remove(id)
                Log.w(TAG,"map source $id skipped: "+e.javaClass.simpleName)
            }
        }
    }

    private fun push(id:String,key:Any?,make:()->String) =
        submit(id,key,make){ s,data -> s.getSourceAs<GeoJsonSource>(id)?.setGeoJson(data) }

    fun pins(){
        val s=style ?: return
        val pins=vm.data.plan.pins
        val crs=activeCrs
        val showBends=native.shouldShowBends()
        val index=native.draggedPinIndex
        val point=native.draggedPinPoint
        val key=listOf(pins,index,point,showBends)
        if(keys["pins-src"]==key)return
        forEachPinIcon(pins,showBends) { _, icon -> atlas.register(s,icon) }
        textureMarkers?.let { textures ->
            val items=buildList {
                forEachPinIcon(pins,showBends) { i, icon ->
                    val at=if (i==index && point!=null) point else pins[i].point
                    add(at to atlas.image(icon))
                }
            }
            keys["pins-src"]=key
            textures.set("pins",items)
            return
        }
        push("pins-src",key){ MapStyles.buildPinsGeoJson(pins,crs,index,point,showBends) }
    }

    fun cursor(point:Place?){
        val s=style ?: return
        val crs=activeCrs
        cursorPoint=point
        if(point!=null) atlas.register(s,"pin-cursor")
        textureMarkers?.let { textures ->
            textures.set("cursor",listOfNotNull(point?.let { it to atlas.image("pin-cursor") }))
            return
        }
        push("cursor-src",point){ MapStyles.buildCursorGeoJson(point,crs) }
    }

    fun plot(selection:Board,editing:Boolean,preview:Track?){
        val s = style ?: return
        applyLayerVisibility()
        val prefix = vm.progressLine
        val dim = editing || prefix != null
        if (dimmed != dim) {
            dimmed = dim
            val op = if (dim) 0.35f else 0.98f
            s.getLayer("route-halo")?.setProperties(lineOpacity(if (dim) 0.35f else 0.94f))
            s.getLayer("route-line")?.setProperties(lineOpacity(op))
        }
        val crs = activeCrs

        val plan=selection.plan
        val line=selection.route
        val altTrack=if(dim || !vm.showAlternatives)null else (selection.other ?: selection.amap)?.line
        val low=native.cameraZoom<12.0
        overview=low
        fun lod(points:List<Place>)=if (low)overviewPoints(points) else points
        fun simple(name:String,track:Track?) {
            push(name,track to (low && (track?.nodes?.size ?: 0)>2000)) {
                MapStyles.buildSimpleLineGeoJson(lod(track?.nodes.orEmpty()),crs)
            }
        }
        simple("alternative",altTrack)
        val drawing = prefix ?: preview
        val renderId = ++nextVersion
        submit("preview", drawing to low, {
            MapStyles.buildSimpleLineGeoJson(lod(drawing?.nodes.orEmpty()), crs, renderId = renderId)
        }) { target, geo ->
            target.getSourceAs<GeoJsonSource>("preview")?.setGeoJson(geo)
            native.expectProgressFrame(prefix, renderId)
        }
        val mainKey=listOf(line,plan.mode,plan.legModes,if(plan.isMixedStrategy)plan.pins else null,
            low && (line?.nodes?.size ?: 0)>2000)
        val version=++nextVersion
        val started=android.os.SystemClock.elapsedRealtime()
        submit("route",mainKey,{
            if (line==null) MapStyles.buildSimpleLineGeoJson(emptyList(),crs)
            else MapStyles.buildRouteSegmentsGeoJson(plan,line,crs,low,version)
        }){ target,main ->
            target.getSourceAs<GeoJsonSource>("route")?.setGeoJson(main)
            native.expectRouteFrame(line,started,version)
        }
        pins()
        push("nogos-src",plan.avoid){MapStyles.buildNogosGeoJson(plan.avoid,crs)}
        val risk=vm.focusedRisk
        val riskTrack=if(risk!=null)preview ?: line else null
        push("risk-highlight-src",risk to riskTrack){MapStyles.buildRiskHighlightGeoJson(riskTrack,risk,crs)}
        val fh=if(vm.freehandMode)vm.freehandPoints else emptyList()
        push("freehand-src",fh){MapStyles.buildFreehandGeoJson(fh,crs)}
        val cues=plan.cues
        val dark=vm.dark
        if(s.getSource("offline-pin-names")!=null)offlineNames(plan,vm.places,dark)
        if(keys["cues-src"]!=cues) {
            for(cue in cues)atlas.register(s,"cue-${cue.kind.wireId}")
            val textures=textureMarkers
            if(textures!=null) {
                keys["cues-src"]=cues
                textures.set("cues",cues.map { it.point to atlas.image("cue-${it.kind.wireId}") })
            } else push("cues-src",cues){MapStyles.buildCuesGeoJson(cues,crs)}
        }
        submit("cue-labels",listOf(cues,line?.takeIf{cues.isNotEmpty()},dark), {
            atlas.cueBubbles(cues,line,dark)
        }){ _,bubbles ->
            bubbleImages=cues.mapIndexed { i,cue -> cue.id to bubbles[i] }.toMap()
        }
        refreshRidePreview()
    }

    private fun offlineNames(plan:Plan,places:Map<String,Address>,dark:Boolean){
        val id="offline-pin-names"
        submit(id,listOf(plan.pins,plan.portable?.regions,plan.cues,places,dark),{
            val names=offlinePinLabels(plan,places)
            names.map{it.at to atlas.pinLabel(it.name,dark)}
        }){ _,images ->
            offlineLabels=images
        }
    }

    fun zoomSettled(){
        textureMarkers?.refresh()
        if(overview!=(native.cameraZoom<12.0))plot(vm.data,vm.editing,vm.preview)
    }

    fun refreshRidePreview(){
        val s=style ?: return
        val ride=vm.previewingRide
        val crs=activeCrs
        if(ride==null && s.getSource("ride-preview-src")==null)return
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

        submit(srcId,ride?.id, {
            val pts=ride?.previewPolyline?.takeIf { it.isNotEmpty() }?.let { TrackParser.decodePolyline6(it) }.orEmpty()
            MapStyles.buildSimpleLineGeoJson(pts,crs) to pts
        }){target,(json,pts) ->
            target.getSourceAs<GeoJsonSource>(srcId)?.setGeoJson(json)
            if(pts.size>=2)native.fitPoints(pts)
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
}
