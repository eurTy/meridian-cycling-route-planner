package cn.meridian.pocket

import android.graphics.Bitmap
import android.util.Log
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.sources.VectorSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.LineString
import org.maplibre.geojson.MultiLineString
import org.maplibre.geojson.Point
import kotlin.math.*

private data class TileCaption(val name:String,val position:Place,val size:Int,val priority:Int)
private data class CaptionSet(
    val rendered:List<TileCaption> = emptyList(), val extra:List<TileCaption> = emptyList()
)

internal fun mapLabelKey(text:String) = text.filterNot(Char::isWhitespace).lowercase()

private fun captions(features:List<Feature>,china:Boolean,road:Boolean,bounds:org.maplibre.android.geometry.LatLngBounds,
                     within:Boolean,rendered:Boolean=false):List<TileCaption> {
    val labels = features.mapNotNull { feature ->
        val properties=feature.properties() ?: return@mapNotNull null
        val coordinate=when(val geometry=feature.geometry()){
            is Point -> geometry
            is LineString -> geometry.coordinates().let{it.getOrNull(it.size/2)}
            is MultiLineString -> geometry.coordinates().maxByOrNull{it.size}?.let{it.getOrNull(it.size/2)}
            else -> null
        } ?: return@mapNotNull null
        val x=coordinate.longitude()
        val y=coordinate.latitude()
        if(y !in bounds.latitudeSouth..bounds.latitudeNorth ||
            !(x in bounds.longitudeWest..bounds.longitudeEast || x+360 in bounds.longitudeWest..bounds.longitudeEast ||
                x-360 in bounds.longitudeWest..bounds.longitudeEast))return@mapNotNull null
        val domestic=if(within)MapStyles.isPointInChinaLabelZone(x,y) else china
        val props=MapStyles.nameFields(domestic).associateWith { key -> properties[key]?.takeIf { it.isJsonPrimitive }?.asString }
        val name=MapStyles.resolveLocalizedFeatureName(props,domestic)
        if(name.isBlank() || !rendered && name.length>18)return@mapNotNull null
        val rank=when(properties["class"]?.takeIf{it.isJsonPrimitive}?.asString){
            "country","state" -> 0
            "city","town" -> 1
            "suburb","quarter","borough" -> 2
            "village","neighbourhood" -> 3
            "primary","trunk"->4
            else->if(road)5 else 3
        }
        TileCaption(name,Place(x,y),if(road)10 else 15-rank,rank)
    }
    return if(rendered)labels.distinct() else labels.sortedBy{it.priority}.distinctBy{mapLabelKey(it.name)}.take(if(road)72 else 48)
}

@Composable
private fun tileCaptions(vm:Planner,native:NativeMap):CaptionSet {
    val style=native.style
    var labels by remember(style,native.labelGeneration) { mutableStateOf(CaptionSet()) }
    LaunchedEffect(style,native.labelGeneration,native.cameraMoving,vm.mapVisible) {
        if(native.cameraMoving || !vm.mapVisible)return@LaunchedEffect
        val source=style?.getSourceAs<VectorSource>("openmaptiles") ?: return@LaunchedEffect
        val map=native.map ?: return@LaunchedEffect
        val china=native.target()?.let{MapStyles.isPointInChinaLabelZone(it.lon,it.lat)} ?: true
        val within=native.usingWithinMode
        val names=style.layers.filterIsInstance<org.maplibre.android.style.layers.SymbolLayer>()
            .filter{it.sourceLayer in setOf("place","transportation_name")}.map{it.id}.toTypedArray()
        val viewport=RectF(0f,0f,native.view.width.toFloat(),native.view.height.toFloat())
        val bounds=map.projection.visibleRegion.latLngBounds
        val zoom=native.cameraZoom
        for(wait in longArrayOf(210,600,1800,3500)){
            delay(wait)
            if(!vm.mapVisible || style!==native.style)return@LaunchedEffect
            val visible=if(names.isNotEmpty())map.queryRenderedFeatures(viewport,*names) else emptyList()
            val towns=source.querySourceFeatures(arrayOf("place"),null)
            val roads=if(zoom<10.5)emptyList() else source.querySourceFeatures(arrayOf("transportation_name"),
                Expression.any(Expression.eq(Expression.get("class"),"primary"),
                    Expression.eq(Expression.get("class"),"secondary"),
                    Expression.eq(Expression.get("class"),"trunk")))
            labels=withContext(Dispatchers.Default){
                val rendered=captions(visible,china,false,bounds,within,rendered=true)
                val extra=captions(towns,china,false,bounds,within)+captions(roads,china,true,bounds,within)
                val seen=rendered.mapTo(mutableSetOf()){mapLabelKey(it.name)}
                CaptionSet(rendered,extra.filter{seen.add(mapLabelKey(it.name))})
            }
            if(BuildConfig.DEBUG) {
                val pins=map.queryRenderedFeatures(viewport,"pins-layer").size
                val cues=map.queryRenderedFeatures(viewport,"cues-layer").size
                val cursor=map.queryRenderedFeatures(viewport,"cursor-layer").size
                Log.i(TAG,"labelCoverage native="+visible.size+" towns="+towns.size+
                    " roads="+roads.size+" projected="+labels.extra.size+" zoom="+zoom.toInt()+
                    " pins=$pins cues=$cues cursor=$cursor textures=${native.renderer.textureCount}")
            }
            if((labels.extra.isNotEmpty() || labels.rendered.isNotEmpty()) && wait>=600)break
        }
    }
    return labels
}

@Composable
internal fun ProjectedMapLabels(vm:Planner,native:NativeMap){
    val renderer=native.renderer
    val labels=tileCaptions(vm,native)
    val textPaint=remember { Paint(Paint.ANTI_ALIAS_FLAG).apply{
        typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
        textAlign=Paint.Align.CENTER
        strokeJoin=Paint.Join.ROUND
    } }
    val dark=vm.dark
    val ink=if(dark)0xffe4eef3.toInt() else 0xff334550.toInt()
    val halo=if(dark)0xff18212a.toInt() else 0xfff8fbf7.toInt()
    val plan=vm.data.plan
    val cues=plan.cues
    val places=vm.places
    val names by produceState<List<PinLabel>>(emptyList(),plan.pins,plan.cues,plan.portable,places){
        value=withContext(Dispatchers.Default){offlinePinLabels(plan,places)}
    }
    Canvas(Modifier.fillMaxSize()){
        if(native.disposed || native.style==null || native.cameraMoving || !vm.mapVisible)return@Canvas
        val pixels=drawContext.canvas.nativeCanvas
        val occupied=mutableListOf<RectF>()
        val drawn=mutableSetOf<String>()
        val dp=native.density
        val width=size.width
        val height=size.height
        val gap=3*dp
        for(box in native.labelObstacles.values)occupied.add(RectF(box.left-gap,box.top-gap,box.right+gap,box.bottom+gap))
        fun screen(point:Place):PointF?=native.wgs84ToScreen(point)?.takeIf{
            it.x in -32*dp..width+32*dp && it.y in -32*dp..height+32*dp
        }
        for(box in native.markerBounds())occupied.add(RectF(box.left,box.top,box.right,box.bottom))
        for(label in labels.rendered){
            drawn.add(mapLabelKey(label.name))
            val pos=screen(label.position) ?: continue
            textPaint.textSize=(label.size+1)*dp
            val halfWidth=textPaint.measureText(label.name)*.5f+6*dp
            val halfHeight=(label.size*.7f+4)*dp
            occupied.add(RectF(pos.x-halfWidth,pos.y-halfHeight,pos.x+halfWidth,pos.y+halfHeight))
        }
        fun reserve(rect:RectF):Boolean {
            if(rect.left<0 || rect.right>width || rect.top<0 || rect.bottom>height ||
                occupied.any { RectF.intersects(it,rect) })return false
            occupied.add(rect)
            return true
        }
        fun badge(at:Place,bitmap:Bitmap,above:Boolean,name:String){
            val key=mapLabelKey(name)
            if(!above && key in drawn)return
            val pos=screen(at) ?: return
            val x=(pos.x-bitmap.width/2f).coerceIn(0f,max(0f,width-bitmap.width))
            val y=pos.y-bitmap.height/2f
            val first=RectF(x,pos.y-17*dp-bitmap.height,x+bitmap.width,pos.y-17*dp)
            val second=RectF(x,pos.y+17*dp,x+bitmap.width,pos.y+17*dp+bitmap.height)
            val right=RectF(pos.x+17*dp,y,pos.x+17*dp+bitmap.width,y+bitmap.height)
            val left=RectF(pos.x-17*dp-bitmap.width,y,pos.x-17*dp,y+bitmap.height)
            val farAbove=RectF(first).apply{offset(0f,-28f*dp)}
            val farBelow=RectF(second).apply{offset(0f,28f*dp)}
            val order=if(above)listOf(right,left,first,second,farAbove,farBelow) else listOf(second,first,right,left)
            fun shifted(rect:RectF):RectF? {
                val limit=bitmap.width*.38f
                for(i in occupied.indices) {
                    val block=occupied[i]
                    if(!RectF.intersects(block,rect))continue
                    for(dx in floatArrayOf(block.left-rect.right-gap,block.right-rect.left+gap)){
                        if(abs(dx)>limit)continue
                        val slot=RectF(rect).apply{offset(dx,0f)}
                        if(reserve(slot))return slot
                    }
                }
                return null
            }
            val dest=order.firstOrNull { reserve(it) }
                ?: listOf(first,second,farAbove,farBelow).firstNotNullOfOrNull { shifted(it) } ?: return
            pixels.drawBitmap(bitmap,dest.left,dest.top,null)
            if(key.isNotEmpty())drawn.add(key)
        }
        // Route pins, cue markers and the elevation cursor are rendered by
        // MapLibre native symbol layers. The Compose canvas is reserved for
        // collision-aware labels and cue bubbles after the camera settles.
        if(!vm.editing){
            cues.forEach { cue -> renderer.bubbleImages[cue.id]?.let{badge(cue.point,it,true,cue.text)} }
            renderer.offlineLabels.forEach{(at,image)->badge(at,image,false,names.firstOrNull { it.at==at }?.name.orEmpty())}
        }
        fun caption(pos:PointF,text:String,font:Int){
            val key=mapLabelKey(text)
            if(key in drawn)return
            textPaint.textSize=font*dp
            val rx=textPaint.measureText(text)/2f+8*dp
            val ry=(font*.75f+5)*dp
            if(!reserve(RectF(pos.x-rx,pos.y-ry,pos.x+rx,pos.y+ry)))return
            drawn.add(key)
            val baseline=pos.y-(textPaint.ascent()+textPaint.descent())/2
            textPaint.style=Paint.Style.STROKE
            textPaint.strokeWidth=2.5f*dp
            textPaint.color=halo
            pixels.drawText(text,pos.x,baseline,textPaint)
            textPaint.style=Paint.Style.FILL
            textPaint.color=ink
            pixels.drawText(text,pos.x,baseline,textPaint)
        }
        if(renderer.offlineLabels.isEmpty() && !vm.editing){
            for(name in names)screen(name.at)?.let {caption(PointF(it.x,it.y+33*dp),name.name,12)}
        }
        val before=drawn.size
        for(label in labels.extra) {
            if(drawn.size-before>=36)break
            val pos=screen(label.position) ?: continue
            caption(pos,label.name,label.size)
        }
    }
}
