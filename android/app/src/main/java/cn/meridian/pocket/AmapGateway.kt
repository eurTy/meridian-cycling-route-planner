package cn.meridian.pocket

import com.google.gson.*
import java.util.concurrent.CancellationException
import kotlin.math.*

data class Address(val title:String,val subtitle:String="")
data class SearchHit(val point:Place,val label:String,val detail:String="")
data class Review(val candidate:Track?,val same:Int,val avoided:Int,val unknown:Int) {
    val summary get()=listOfNotNull(if(same>0)"同向 $same" else null,if(avoided>0)"走向不同 $avoided" else null,
        if(unknown>0)"未判定 $unknown" else null).joinToString(" · ")
}
private fun JsonObject.word(vararg keys:String):String=
    keys.firstNotNullOfOrNull{get(it)?.takeIf{v->v.isJsonPrimitive}?.asString?.trim()?.takeIf(String::isNotEmpty)}.orEmpty()
fun administrativePlace(a:JsonObject):Address? {
    fun short(x:String)=when(x){
        "内蒙古自治区"->"内蒙古"; "广西壮族自治区"->"广西"; "新疆维吾尔自治区"->"新疆"
        "西藏自治区"->"西藏"; "宁夏回族自治区"->"宁夏";"香港特别行政区"->"香港";"澳门特别行政区"->"澳门"
        else->x.removeSuffix("省").removeSuffix("市")
    }
    val district=a.word("city_district","district","county")
    val local=a.word("township","village","suburb","neighbourhood","hamlet","locality")
        .ifEmpty{a["neighborhood"]?.takeIf{it.isJsonObject}?.asJsonObject?.word("name").orEmpty()}
    val levels=listOf(short(a.word("province","state","region","country")),short(a.word("city","municipality","town")),
        district,local).filter(String::isNotEmpty).distinct()
    if(levels.isEmpty())return null
    val upper=levels.dropLast(1)
    return Address(levels.last(),if(upper.size<=1)upper.joinToString("") else upper.first()+" · "+upper.drop(1).joinToString(" "))
}
fun bucket(p:Place):String {
    val degrees=75.0/111320
    val y=(p.lat/degrees).roundToLong()
    val x=(p.lon*cos(Math.toRadians(y*degrees))/degrees).roundToLong()
    return sha("$x:$y")
}

class Mainland(read:()->String){
    private val polygons by lazy {
        JsonParser.parseString(read()).asJsonObject.getAsJsonArray("coordinates").map { poly->
            poly.asJsonArray.map{ring->ring.asJsonArray.map { x->
                val pair=x.asJsonArray;Place(pair[0].asDouble,pair[1].asDouble)
            }}
        }
    }
    private fun inside(ring:List<Place>,p:Place):Boolean{
        var prior=ring.last()
        var result=false
        for(b in ring){
            if((prior.lat>p.lat)!=(b.lat>p.lat) && p.lon<(b.lon-prior.lon)*(p.lat-prior.lat)/(b.lat-prior.lat)+prior.lon)result=!result
            prior=b
        }
        return result
    }
    fun contains(p:Place)=p.lon in 72.0..138.0 && p.lat in 0.8..56.0 && polygons.any{ poly->
        inside(poly.first(),p)&&poly.drop(1).none{inside(it,p)}
    }
}

private const val amapHost="https://restapi.amap.com"
data class AmapHealth(val message:String="尚未检测",val lastSuccessAt:Long?=null)

private fun amapIssue(code:String) = when(code) {
    "10001" -> "Key 无效或过期"
    "10009" -> "Key 类型错误，请使用 Web 服务 Key"
    "10002","10012","10013" -> "服务未开通或无权限"
    "10005" -> "IP 不在白名单"
    "10003","10010","10044" -> "配额受限"
    "10004","10014","10015","10019","10020","10021" -> "请求频率受限"
    else -> "服务暂不可用"
}
internal object AmapCoordinates {
    private fun offset(lon:Double,lat:Double):Pair<Double,Double>{
        val x=lon-105;val y=lat-35
        val both=(20*sin(6*x*PI)+20*sin(2*x*PI))*2/3
        var dy=-100+2*x+3*y+.2*y*y+.1*x*y+.2*sqrt(abs(x))+both
        var dx=300+x+2*y+.1*x*x+.1*x*y+.1*sqrt(abs(x))+both
        dy+=(20*sin(y*PI)+40*sin(y/3*PI)+160*sin(y/12*PI)+320*sin(y*PI/30))*2/3
        dx+=(20*sin(x*PI)+40*sin(x/3*PI)+150*sin(x/12*PI)+300*sin(x/30*PI))*2/3
        val rad=lat*PI/180;val ecc=.006693421622965943
        val d=1-ecc*sin(rad).pow(2)
        return Pair(dx*180/(6378245/sqrt(d)*cos(rad)*PI),dy*180/(6378245*(1-ecc)/(d*sqrt(d))*PI))
    }
    fun request(p:Place):String {
        val (dx,dy)=offset(p.lon,p.lat)
        return String.format(java.util.Locale.US,"%.6f,%.6f",p.lon+dx,p.lat+dy)
    }
    fun response(raw:String):Place {
        val fields=raw.split(',')
        require(fields.size==2)
        val x=fields[0].toDouble();val y=fields[1].toDouble()
        require(x in 72.0..138.0 && y in 0.8..56.0)
        var lon=x;var lat=y
        repeat(5){ val (dx,dy)=offset(lon,lat);lon=x-dx;lat=y-dy }
        return Place(lon,lat)
    }
}

class AmapGateway(private val sender:Sender,private val secret:()->String,
                  private val domestic:(Place)->Boolean,private val clock:()->Long={System.nanoTime()/1000000},
                  private val onHealth:(AmapHealth)->Unit={}){
    private var nextBike=0L
    private var nextGeo=0L
    private val bikeLock=Any()
    private val geoLock=Any()
    private val issues=mutableMapOf<String,String>()
    private var lastSuccessAt:Long?=null
    @Synchronized fun resetHealth() {
        issues.clear()
        lastSuccessAt=null
        onHealth(AmapHealth())
    }

    @Synchronized private fun record(service:String,issue:String?,key:String?,ok:()->Boolean){
        if(!ok() || key!=secret())return
        if(issue==null){
            lastSuccessAt=System.currentTimeMillis()
            issues.remove(service)
        }else issues[service]=issue
        val message=issues.entries.groupBy({it.value},{it.key}).entries.joinToString("，"){
            it.value.joinToString("/")+" · "+it.key
        }
        onHealth(AmapHealth(message.ifEmpty{"服务正常"},lastSuccessAt))
    }
    private fun takeSlot(bike:Boolean,permit:()->Boolean){
        synchronized(if(bike)bikeLock else geoLock){
            val wait=(if(bike)nextBike else nextGeo)-clock()
            if(wait>0)Thread.sleep(wait.coerceAtMost(1050L))
            if(!permit())throw CancellationException()
            if(bike)nextBike=clock()+1050 else nextGeo=clock()+400
        }
    }
    private fun get(url:String,params:Map<String,String>,ok:()->Boolean,bike:Boolean=false):JsonObject {
        if(!ok())throw CancellationException()
        takeSlot(bike,ok)
        if(!ok())throw CancellationException()
        val amap=url.startsWith("$amapHost/")
        val service=when { bike->"骑行"; "keywords" in params->"搜索"; else->"地名" }
        val data=try {
            JsonParser.parseString(sender.send(Query(url,params),ok)).asJsonObject
        }catch(e:Exception){
            if(e is CancellationException || !ok())throw CancellationException()
            if(!amap)throw e
            val issue=when {
                e is WebError && e.status==429 -> "请求频率受限"
                e is java.io.InterruptedIOException -> "连接超时"
                else -> "连接或响应异常"
            }
            record(service,issue,params["key"],ok)
            throw java.io.IOException(issue)
        }
        if(amap){
            val code=data.word("infocode")
            val success=when (code) {
                "10000" -> data.word("status") in setOf("","1")
                "" -> data.word("status")=="1"
                else -> false
            }
            val issue=if(success)null else amapIssue(code)
            record(service,issue,params["key"],ok)
            if(issue!=null)throw java.io.IOException(issue)
        }
        return data
    }

    fun reverse(p:Place,ok:()->Boolean):Address?{
        if(!ok())return null
        val key=secret()
        if(key.isNotEmpty() && domestic(p)){
            val data=get("$amapHost/v3/geocode/regeo",mapOf("key" to key,"location" to AmapCoordinates.request(p),"extensions" to "base"),ok)
            return administrativePlace(data.getAsJsonObject("regeocode").getAsJsonObject("addressComponent"))
        }
        val data=get("https://photon.komoot.io/reverse",mapOf("lon" to p.lon.toString(),"lat" to p.lat.toString(),"limit" to "1"),ok)
        return data.getAsJsonArray("features").firstOrNull()?.asJsonObject?.getAsJsonObject("properties")?.let(::administrativePlace)
    }
    fun search(input:String,ok:()->Boolean):List<SearchHit> {
        if(!ok())return emptyList()
        val key=secret()
        if(key.isNotEmpty() && input.any{it.code in 0x3400..0x9fff}){
            val data=get("$amapHost/v5/place/text",mapOf("key" to key,"keywords" to input,"page_size" to "8"),ok)
            val results=data.getAsJsonArray("pois")?.mapNotNull {
                val a=it.asJsonObject
                val p=runCatching{AmapCoordinates.response(a.word("location"))}.getOrNull()
                if(p!=null && domestic(p)) SearchHit(p,a.word("name"),a.word("cityname")+" "+a.word("adname")) else null
            }.orEmpty()
            if(results.isNotEmpty())return results
        }
        val data=get("https://photon.komoot.io/api/",mapOf("q" to input,"limit" to "8"),ok)
        return data.getAsJsonArray("features").mapNotNull {
            val obj=it.asJsonObject
            val c=obj.getAsJsonObject("geometry").getAsJsonArray("coordinates")
            val a=obj.getAsJsonObject("properties")
            val p=Place(c[0].asDouble,c[1].asDouble)
            if(p.lon !in -180.0..180.0 || p.lat !in -85.0..85.0)null
            else SearchHit(p,a.word("name","street","city").ifBlank{p.pair()},a.word("country")+" "+a.word("city","district"))
        }
    }
    private fun bike(a:Place,b:Place,key:String,ok:()->Boolean):List<Place>?{
        val data=get("$amapHost/v5/direction/bicycling",mapOf("key" to key,
            "origin" to AmapCoordinates.request(a),"destination" to AmapCoordinates.request(b),
            "alternative_route" to "3","show_fields" to "polyline,cost,navi"),ok,true)
        return data.getAsJsonObject("route").getAsJsonArray("paths").firstNotNullOfOrNull{ path->
            runCatching {
                val nodes=ArrayList<Place>()
                for(step in path.asJsonObject.getAsJsonArray("steps")){
                    val s=step.asJsonObject
                    val info=s.word("instruction")+" "+s.word("road_name")
                    val type=s["navi"]?.takeIf{it.isJsonObject}?.asJsonObject?.word("walk_type").orEmpty().ifEmpty{s.word("walk_type")}
                    require(type !in setOf("20","30") && !Regex("推行|步行|下车|高速公路|轮渡|渡船|禁止骑行|非机动车禁行|台阶").containsMatchIn(info))
                    val poly=s.word("polyline").trim(';')
                    require(poly.isNotBlank())
                    poly.split(';').forEachIndexed {i,p->
                        val next=AmapCoordinates.response(p)
                        val gap=nodes.lastOrNull()?.distance(next)
                        if(i==0 && gap!=null)require(gap<=2)
                        if(gap==null||gap>.1)nodes.add(next)
                    }
                }
                require(nodes.size>=2 && nodes.first().distance(a)<180 && nodes.last().distance(b)<180)
                nodes
            }.getOrNull()
        }
    }

    fun review(plan:Plan,track:Track,permit:(List<Place>)->Boolean):Review?{
        val all=plan.points+track.nodes
        if(!permit(all)||!plan.points.all(domestic))return null
        val key=secret().ifBlank{return null}
        val ok={permit(all)}
        val combined=mutableListOf<Place>()
        var full=true
        val memo=mutableMapOf<Pair<Place,Place>,List<Place>?>()
        fun lookup(a:Place,b:Place):List<Place>? {
            if(!ok())throw CancellationException()
            if(!domestic(a)||!domestic(b))return null
            val pair=Pair(a,b)
            if(!memo.containsKey(pair))memo[pair]=bike(a,b,key,ok)
            return memo[pair]
        }
        for((a,b) in plan.points.zipWithNext()){
            val part=lookup(a,b)
            if(part==null || combined.isNotEmpty() && combined.last().distance(part.first())>2.0){full=false;break}
            combined.addAll(if(combined.isEmpty())part else part.drop(1))
        }
        if(!ok())return null
        val candidate=if(full&&combined.size>1 && permit(combined))runCatching{Track(combined,source=Provider.AMAP)}.getOrNull() else null
        var same=0;var avoided=0;var unknown=0
        for(s in track.spans.filter{it.kind=="bridge"||it.kind=="tunnel"}){
            val from=track.along[s.start];val to=track.along[s.end]
            val points=(1..5).map{track.at((from+(to-from)*it/6.0)/track.meters)}
            fun follows(line:List<Place>):Boolean{
                val h=match(line,points)
                return h.size==5 && h.all{it.error<=16} && h.last().along-h.first().along>(to-from)*.30
            }
            if(candidate!=null && follows(candidate.nodes)){same++;continue}
            if(!ok())return null
            if(to-from<30 || memo.size>=plan.pins.size+2){unknown++;continue}
            val a=track.at((from-120)/track.meters);val b=track.at((to+120)/track.meters)
            val near=lookup(a,b)
            when {near==null->unknown++;follows(near)->same++
                match(near,points).count{it.error>45}>=3->avoided++
                else->unknown++
            }
        }
        return Review(candidate,same,avoided,unknown)
    }
}
