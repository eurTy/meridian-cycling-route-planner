package cn.meridian.pocket

import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.*
import okhttp3.Request
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.MultiLineString
import org.maplibre.geojson.Point
import kotlin.math.*

internal data class ContourArea(val z:Int,val x0:Int,val y0:Int,val x1:Int,val y1:Int,val step:Int)

internal fun contourArea(zoom:Double,west:Double,south:Double,east:Double,north:Double):ContourArea? {
    if(zoom<10 || east<west || south>north)return null
    for(z in (zoom.toInt()-1).coerceAtMost(13) downTo 7){
        val world=1 shl z
        fun x(lon:Double)=((lon+180)/360*world).toInt().coerceIn(0,world-1)
        fun y(lat:Double)=((1-asinh(tan(Math.toRadians(lat.coerceIn(-85.0,85.0))))/PI)*world/2).toInt().coerceIn(0,world-1)
        val area=ContourArea(z,x(west),y(north),x(east),y(south),when{
            zoom<12->200
            zoom<14->100
            else->50
        })
        if((area.x1-area.x0+1)*(area.y1-area.y0+1)<=12)return area
    }
    return null
}

internal class MapContours(private val native:NativeMap,private val vm:Planner,private val scope:CoroutineScope){
    private val cache=LruCache<String,FloatArray>(16)
    private var area:ContourArea?=null
    private var job:Job?=null

    fun clear(){
        job?.cancel()
        area=null
    }

    fun refresh(){
        val style=native.style ?: return
        if(!vm.onlineMap || !vm.showContours || !vm.mapVisible || style.getSource("terrain-contours")==null) {
            clear()
            return
        }
        val b=native.map?.projection?.visibleRegion?.latLngBounds ?: return
        val next=contourArea(native.cameraZoom,b.longitudeWest,b.latitudeSouth,b.longitudeEast,b.latitudeNorth)
        if(next==area)return
        clear()
        if(next==null)return
        area=next
        job=scope.launch {
            delay(300)
            try {
                val width=(next.x1-next.x0+1)*256
                val height=(next.y1-next.y0+1)*256
                val grid=FloatArray(width*height){Float.NaN}
                var complete=true
                for(y in next.y0..next.y1)for(x in next.x0..next.x1){
                    ensureActive()
                    if(!vm.onlineMap || !vm.showContours || !vm.mapVisible){area=null;return@launch}
                    val tile=withContext(Dispatchers.IO){load(next.z,x,y)}
                    if(tile==null){complete=false;continue}
                    val at=(y-next.y0)*width*256+(x-next.x0)*256
                    for(i in 0..255)tile.copyInto(grid,at+i*width,i*256,(i+1)*256)
                }
                val lines=withContext(Dispatchers.Default){
                    val world=256.0*(1 shl next.z)
                    val paths=traceContours(grid,width,height,next.step)
                    val coords=paths.map { line -> line.map { p ->
                        val lon=(next.x0*256+p.x+.5)/world*360-180
                        val lat=Math.toDegrees(atan(sinh(PI*(1-2*(next.y0*256+p.y+.5)/world))))
                        Point.fromLngLat(lon,lat)
                    } }
                    MultiLineString.fromLngLats(coords).toJson()
                }
                if(native.style===style && vm.showContours && vm.onlineMap)
                    style.getSourceAs<GeoJsonSource>("terrain-contours")?.setGeoJson(lines)
                if(!complete)area=null
            }catch(e:CancellationException){throw e}
            catch(e:Exception){area=null}
        }
    }

    private fun load(z:Int,x:Int,y:Int):FloatArray? {
        val url=MapStyles.TERRARIUM_DEM.replace("{z}","$z").replace("{x}","$x").replace("{y}","$y")
        cache.get(url)?.let{return it}
        return runCatching {
            vm.mapClient.newCall(Request.Builder().url(url).build()).execute().use { response->
                if(!response.isSuccessful)return null
                val image=BitmapFactory.decodeStream(response.body?.byteStream()) ?: return null
                if(image.width!=256 || image.height!=256){image.recycle();return null}
                val pixels=IntArray(256*256)
                image.getPixels(pixels,0,256,0,0,256,256)
                image.recycle()
                FloatArray(pixels.size){i->
                    val zM=(pixels[i] and 0xffffff)/256f-32768f
                    if(zM in -450f..9000f) zM else Float.NaN
                }.also { cache.put(url,it) }
            }
        }.getOrNull()
    }
}

internal data class ContourPoint(val x:Double,val y:Double)

/** Trace a joined DEM, then remove isolated speckles using geometry only (independent of elevation). */
internal fun traceContours(grid:FloatArray,width:Int,height:Int,step:Int):List<List<ContourPoint>> {
    require(grid.size==width*height && step>0)
    val stride=2
    val paths=mutableListOf<List<ContourPoint>>()
    data class Edge(val point:ContourPoint,val neighbors:MutableList<Long> = mutableListOf())
    val edges=mutableMapOf<Long,Edge>()
    val crossings=LongArray(4)
    for(y in 0 until height-stride step stride) for(x in 0 until width-stride step stride) {
        val i=y*width+x
        val a=grid[i]
        val b=grid[i+stride]
        val c=grid[i+stride*width+stride]
        val d=grid[i+stride*width]
        val low=min(min(a,b),min(c,d))
        val high=max(max(a,b),max(c,d))
        if(!low.isFinite() || !high.isFinite() || high-low>4*step)continue
        var level=(floor(low/step).toInt()+1)*step
        while(level<=high) {
            if(edges.size>100_000)return emptyList()
            var n=0
            fun edge(z:Float,other:Float,ox:Int,oy:Int,vertical:Boolean){
                if((z>=level)==(other>=level))return
                val key= (level.toLong() shl 32) or (((oy*width+ox)*2L)+if(vertical)1L else 0L)
                val offset=stride*(level-z).toDouble()/(other-z)
                edges.getOrPut(key){Edge(if(vertical)ContourPoint(ox.toDouble(),oy+offset) else ContourPoint(ox+offset,oy.toDouble()))}
                crossings[n++]=key
            }
            edge(a,b,x,y,false)
            edge(b,c,x+stride,y,true)
            edge(d,c,x,y+stride,false)
            edge(a,d,x,y,true)
            val rotate=if(n==4 && ((a+b+c+d)/4>=level)!=(a>=level))1 else 0
            for(k in 0 until n-1 step 2){
                val p=crossings[(k+rotate)%n]
                val q=crossings[(k+1+rotate)%n]
                edges.getValue(p).neighbors.add(q)
                edges.getValue(q).neighbors.add(p)
            }
            level+=step
        }
    }
    fun walk(first:Long) {
        val path=mutableListOf<ContourPoint>()
        var next=first
        var prior:Long?=null
        while(true){
            val item=edges.remove(next) ?: break
            path.add(item.point)
            val follow=item.neighbors.firstOrNull{it!=prior} ?: break
            if(follow==first){path.add(path.first());break}
            prior=next
            next=follow
        }
        if(path.size<10)return
        val span=max(path.maxOf{it.x}-path.minOf{it.x},path.maxOf{it.y}-path.minOf{it.y})
        if(span>=if(path.first()==path.last())32 else 18)paths.add(path)
    }
    for(start in edges.keys.toList())if(edges[start]?.neighbors?.size==1)walk(start)
    while(edges.isNotEmpty())walk(edges.keys.first())
    return paths
}
