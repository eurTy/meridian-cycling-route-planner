package cn.meridian.pocket

import android.content.Context
import android.graphics.PointF
import android.graphics.RectF
import android.util.Log
import androidx.compose.runtime.*
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.Style
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import org.maplibre.geojson.MultiLineString
import kotlin.math.*
import org.maplibre.android.style.layers.*
import org.maplibre.android.style.layers.PropertyFactory.*
import org.maplibre.android.style.sources.VectorSource

fun Place.coord() = LatLng(lat,lon)

class NativeMap(context: Context, private val vm: Planner) {
    // A TextureView can resize in Compose without blocking the UI thread on SurfaceView recreation.
    val view = MapView(context, MapLibreMapOptions.createFromAttributes(context).textureMode(true))
    private var style: Style? by mutableStateOf(null)
    private var map: MapLibreMap? = null
    var frame by mutableIntStateOf(0); private set
    private var disposed = false
    var failed by mutableStateOf(false)
    var mapReady by mutableStateOf(false); private set
    private val density = context.resources.displayMetrics.density
    private var plotted: List<Track?> = emptyList()
    private var lastZoom = -1.0
    private var lastFocus = -1
    private var fitted = false
    private var userMovedCamera = false
    private var lastStartupCenter: Place? = null

    init {
        view.onCreate(null)
        view.addOnDidFailLoadingMapListener { problem ->
            Log.e(TAG,"map: $problem")
            failed=true
            mapReady=true
        }
        view.getMapAsync { m ->
            if (disposed) return@getMapAsync
            map=m
            m.uiSettings.apply {
                isLogoEnabled=false
                isAttributionEnabled=false
                isCompassEnabled=false
                isTiltGesturesEnabled=false
                isRotateGesturesEnabled=false
            }
            m.setMinZoomPreference(2.0)
            m.setMaxZoomPreference(18.0)
            m.addOnMapLongClickListener { p->
                if(!vm.editing && vm.initialized)vm.pending=SearchHit(Place(p.longitude,p.latitude),"")
                true
            }
            lastStartupCenter=vm.startupCenter
            m.moveCamera(CameraUpdateFactory.newLatLngZoom(vm.startupCenter.coord(),11.5))
            m.addOnCameraMoveStartedListener { reason ->
                if(reason==MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) userMovedCamera=true
            }
            m.addOnCameraMoveListener { moved() }
            m.addOnCameraIdleListener { moved(); dashes();basemap() }
            m.addOnMapClickListener { point ->
                val pos=m.projection.toScreenLocation(point)
                if (vm.editing) {
                    m.animateCamera(CameraUpdateFactory.newLatLng(point),220)
                    true
                } else {
                    val idx=vm.data.plan.pins.indices.filter{vm.data.plan.pins[it].shape}.minByOrNull{
                        val hit=m.projection.toScreenLocation(vm.data.plan.pins[it].point.coord())
                        hypot(hit.x-pos.x,hit.y-pos.y)
                    }
                    if(idx!=null){
                        val hit=m.projection.toScreenLocation(vm.data.plan.pins[idx].point.coord())
                        if(hypot(hit.x-pos.x,hit.y-pos.y)<=26*density){
                            vm.selectedPin=idx;return@addOnMapClickListener true
                        }
                    }
                    val d=15*density
                    val box=RectF(pos.x-d,pos.y-d,pos.x+d,pos.y+d)
                    if (m.queryRenderedFeatures(box,"alternative-halo").isNotEmpty()) {
                        vm.swap()
                        true
                    } else false
                }
            }
            val src=context.assets.open("style.json").bufferedReader().use { it.readText() }
            m.setStyle(Style.Builder().fromJson(src)) {
                if (!disposed) {
                    style=it
                    basemap()
                    Log.i(TAG,"offline MapLibre style loaded")
                    view.post {
                        if (!disposed) {
                            fit()
                            moved()
                            mapReady=true
                        }
                    }
                }
            }
        }
    }

    fun destroy() {
        disposed=true
        map=null; style=null
        view.onDestroy()
    }
    private fun moved() {
        if (disposed) return
        frame++
        if(vm.editing) target()?.let(vm::move)
    }
    fun target(): Place? = map?.cameraPosition?.target?.let { Place(it.longitude,it.latitude) }
    fun screen(p: Place): PointF? = map?.projection?.toScreenLocation(p.coord())
    fun visibleTiles():List<String>{
        val b=map?.projection?.visibleRegion?.latLngBounds?:return emptyList()
        return viewportTiles(b.longitudeWest,b.latitudeSouth,b.longitudeEast,b.latitudeNorth)
    }
    fun zoom(by: Double) { map?.animateCamera(CameraUpdateFactory.zoomBy(by),180) }
    fun fit() {
        if(view.width<=0 || view.height<=0) return
        val vertices=vm.current?.let { it.nodes+(vm.data.other?:vm.data.amap)?.line?.nodes.orEmpty() }?:vm.data.plan.points
        if(vertices.isEmpty()){
            map?.moveCamera(CameraUpdateFactory.newLatLngZoom(vm.startupCenter.coord(),11.5))
            basemap()
            return
        }
        if(vertices.size==1){center(vertices.first());return}
        val bounds=LatLngBounds.Builder()
        vertices.forEach { bounds.include(it.coord()) }
        val pad=min(34*density,view.width*.12f).toInt()
        val top=min(80*density,view.height*.24f).toInt()
        val bottom=min(60*density,view.height*.17f).toInt()
        map?.moveCamera(CameraUpdateFactory.newLatLngBounds(bounds.build(),pad,top,pad,bottom))
        fitted=true
    }

    fun center(p:Place){map?.moveCamera(CameraUpdateFactory.newLatLngZoom(p.coord(),14.5))}
    fun moveToStartup(p:Place){
        val m=map ?: return
        if(disposed || userMovedCamera || vm.data.plan.pins.isNotEmpty() || lastStartupCenter==p) return
        lastStartupCenter=p
        m.moveCamera(CameraUpdateFactory.newLatLngZoom(p.coord(),11.5))
        basemap()
    }
    fun recenterStartup(p:Place){
        if(disposed) return
        userMovedCamera=false
        lastStartupCenter=p
        map?.moveCamera(CameraUpdateFactory.newLatLngZoom(p.coord(),11.5))
        basemap()
    }
    private var maps=false
    private var global=false
    private fun basemap(reconnect:Boolean=false){
        val s=style?:return
        val c=target()?:return
        val outside=c.lat !in 28.64..28.72 || c.lon !in 115.835..115.934 || (map?.cameraPosition?.zoom?:12.0)<11
        if(outside==global && !reconnect)return
        val ids=listOf("landcover","water","waterway","transportation")
        if(global){
            ids.forEach{s.removeLayer("world-$it")}
            s.removeSource("world")
        }
        if(outside){
            s.addSource(VectorSource("world","https://tiles.openfreemap.org/planet"))
            for(id in ids.take(2)){
                val color=if(id=="water")"#96d6ec" else "#e1f0d4"
                val layer=FillLayer("world-$id","world").withSourceLayer(id).withProperties(fillColor(color))
                s.addLayerBelow(layer,"park")
            }
            for(id in ids.drop(2)){
                val layer=LineLayer("world-$id","world").withSourceLayer(id).withProperties(
                    lineWidth(1.5f),lineColor(if(id=="waterway")"#9cd9ee" else "#d4b771"))
                s.addLayerBelow(layer,"park")
            }
        }
        global=outside
        repaint(force=true)
    }
    private var night=false
    private var painted:Boolean?=null
    private var dimmed:Boolean?=null
    private fun repaint(force:Boolean=false){
        val s=style?:return
        if(!force && painted==night)return
        painted=night
        fun tone(day:String,dark:String)=if(night)dark else day
        s.getLayer("paper")?.setProperties(backgroundColor(tone("#fcf9ef","#151e26")))
        for((id,a,b) in listOf(
            Triple("park","#e1f0d4","#203e35"),Triple("shops","#f6eddf","#2a2b30"),
            Triple("campus","#f8e6e2","#362b36"),Triple("water","#96d6ec","#164761"),
            Triple("river","#9cd9ee","#17465c"),Triple("rail","#c0bcb4","#737883"),
            Triple("road-case","#dfded8","#222d36"),Triple("road","#fffeff","#435261"),
            Triple("under","#f1dac0","#3e4549"),Triple("secondary-case","#e0c795","#26303a"),
            Triple("secondary","#fff6cf","#646556"),Triple("primary-case","#cfaa6c","#34383e"),
            Triple("primary","#ffe18d","#887552"),Triple("alternative-line","#445f74","#b1cae4"),
            Triple("preview-line","#007963","#71efbd"),Triple("route-line","#f45d22","#ff995e"),
            Triple("route-halo","#ffffff","#0c131a"),Triple("preview-halo","#ffffff","#0c131a"),
            Triple("alternative-halo","#ffffff","#0c131a"),Triple("world-water","#96d6ec","#164761"),
            Triple("world-landcover","#e1f0d4","#203e35"),Triple("world-waterway","#9cd9ee","#164761"),
            Triple("world-transportation","#d4b771","#8b8d84"))){
            val layer=s.getLayer(id)?:continue
            if(layer is FillLayer)layer.setProperties(fillColor(tone(a,b)))
            if(layer is LineLayer)layer.setProperties(lineColor(tone(a,b)))
        }
    }

    private fun dashes(force: Boolean = false) {
        val s=style ?: return
        val t=plotted.firstOrNull()
        val zoom=map?.cameraPosition?.zoom ?: return
        if(!force && abs(lastZoom-zoom)<0.25) return
        lastZoom=zoom
        val source=s.getSourceAs<GeoJsonSource>("dash") ?: return
        if (t==null) {
            source.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
            return
        }
        // A continuous halo remains hit-testable even inside the dash gaps.
        val pixel=78271.51696 * cos(Math.toRadians(t.nodes.first().lat)) / 2.0.pow(zoom)
        val span=max(pixel * 15, t.meters / 1200)
        val parts=mutableListOf<List<Point>>()
        var s0=0.0
        var i=1
        fun coord(p:Place)=Point.fromLngLat(p.lon,p.lat)
        while(s0<t.meters) {
            val s1=min(t.meters,s0 + .5*span)
            val part=mutableListOf(coord(t.at(s0/t.meters)))
            while(i<t.nodes.size && t.along[i]<s1) {
                if(t.along[i]>s0) part.add(coord(t.nodes[i]))
                i++
            }
            part.add(coord(t.at(s1/t.meters)))
            parts.add(part)
            s0+=span
        }
        source.setGeoJson(MultiLineString.fromLngLats(parts))
    }

    fun plot(selection: Board, editing: Boolean, preview: Track?, focus: Int) {
        val s=style ?: return
        night=vm.dark
        if(maps!=vm.onlineMap){maps=vm.onlineMap;basemap(reconnect=maps)}
        repaint()
        if(dimmed!=editing){
            dimmed=editing
            for(id in listOf("route-halo","route-line"))s.getLayer(id)?.setProperties(lineOpacity(if(editing).35f else 1f))
        }
        val lines=listOf(if(editing)null else (selection.other?:selection.amap)?.line,selection.route,preview)
        val names=listOf("alternative","route","preview")
        for(i in lines.indices) {
            val track=lines[i]
            if (plotted.size==3 && plotted[i]===track) continue
            val source = s.getSourceAs<GeoJsonSource>(names[i]) ?: continue
            if(track==null) source.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
            else source.setGeoJson(LineString.fromLngLats(track.nodes.map { Point.fromLngLat(it.lon,it.lat) }))
        }
        val changed = plotted.firstOrNull() !== lines.first()
        plotted=lines
        if(changed) dashes(true)
        if (!fitted || lastFocus!=focus) {
            lastFocus=focus
            if(!editing) fit()
        }
    }
}
