package cn.meridian.pocket

import com.google.gson.JsonParser
import java.io.InterruptedIOException
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

const val PUBLIC_NODE="https://brouter.de/brouter"
val SHANGHAI_CENTER=Place(121.4737,31.2304)

fun parseStartupLocation(json:String):Place?=runCatching {
    val obj=JsonParser.parseString(json).asJsonObject
    if(obj.has("success") && obj.get("success")?.asBoolean!=true) return null
    fun num(key:String):Double? {
        val el=obj.get(key) ?: return null
        return when {
            el.isJsonPrimitive && el.asJsonPrimitive.isNumber -> el.asDouble
            el.isJsonPrimitive && el.asJsonPrimitive.isString -> el.asString.trim().toDoubleOrNull()
            else -> null
        }
    }
    val lon=num("longitude") ?: num("lon") ?: return null
    val lat=num("latitude") ?: num("lat") ?: return null
    if(!lon.isFinite() || !lat.isFinite() || kotlin.math.abs(lon)>180.0 || kotlin.math.abs(lat)>85.05 || (lon==0.0 && lat==0.0)) return null
    Place(kotlin.math.round(lon*100.0)/100.0, kotlin.math.round(lat*100.0)/100.0)
}.getOrNull()

private val STARTUP_IP_ENDPOINTS = listOf(
    "https://ipwho.is/" to mapOf("fields" to "success,longitude,latitude"),
    "https://api.ip.sb/geoip" to emptyMap(),
    "https://get.geojs.io/v1/ip/geo.json" to emptyMap()
)

fun fetchStartupLocation(web:Sender, permitted:()->Boolean):Place? {
    for ((url, params) in STARTUP_IP_ENDPOINTS) {
        if(!permitted()) return null
        val hit = runCatching {
            val raw=web.send(Query(url, params, timeoutMs=2500), permitted)
            if(!permitted()) return null
            parseStartupLocation(raw)
        }.getOrNull()
        if(hit != null) return hit
    }
    return null
}
data class Zone(val center:Place,val meters:Double) {
    fun valid()=center.lon in -180.0..180.0 && center.lat in -90.0..90.0 && meters in 1.0..200000.0
}
data class Policy(val strict:Boolean=false,val zones:List<Zone>?=emptyList(),val backup:String="") {
    fun privateAt(points:List<Place>):Boolean = zones==null || zones.any { z->
        !z.valid() || points.any{it.distance(z.center)<=z.meters}
    }
    fun allows(points:List<Place>)=!strict && !privateAt(points)
}
fun validNode(url:String):Boolean=runCatching {
    val u=url.toHttpUrl()
    u.isHttps && u.username.isEmpty() && u.password.isEmpty() && u.query==null && u.fragment==null
}.getOrDefault(false)

data class Query(val base:String,val params:Map<String,String> = emptyMap(),val body:String?=null,
                 val timeoutMs:Long=3000,val batch:Any?=null) {
    override fun toString()="Query(timeoutMs=$timeoutMs)"
}
class MissingSegmentException(val requiredTiles:List<String>) :
    IOException("缺少本地路网 " + requiredTiles.take(3).joinToString("、") +
        if(requiredTiles.size>3)" 等 ${requiredTiles.size} 块" else "")
class WebError(val status:Int,val retrySeconds:Long=90):IOException()
private class WarmBatch
fun interface Sender {
    fun send(request:Query,permitted:()->Boolean):String
    fun cancelBatch(batch:Any) {}
}
class Transport(private val event:(String)->Unit={}):Sender {
    private val client=OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .callTimeout(3,TimeUnit.SECONDS).retryOnConnectionFailure(false).build()
    fun stop(keepWarm:Boolean=false) {
        if(!keepWarm)client.dispatcher.cancelAll()
        else client.dispatcher.runningCalls().filterNot { it.request().tag() is WarmBatch }.forEach { it.cancel() }
    }
    override fun cancelBatch(batch:Any) {
        client.dispatcher.runningCalls().filter { it.request().tag()===batch }.forEach { it.cancel() }
    }
    override fun send(request:Query,permitted:()->Boolean):String {
        if(!permitted())throw CancellationException()
        val kind=when{
            request.body!=null->"brf"
            "lonlats" in request.params->"brouter"
            "origin" in request.params->"amap-bike"
            "keywords" in request.params || "q" in request.params->"search"
            else->"geocode"
        }
        val started=System.nanoTime()
        var status="cancel"
        return try {
            val body=execute(request,permitted)
            status="ok"
            body
        }catch(e:Exception){
            status=if(e is WebError)e.status.toString() else e.javaClass.simpleName
            throw e
        }finally{
            val node=if(kind=="brouter"||kind=="brf"){
                if(request.base==PUBLIC_NODE || request.base.startsWith("$PUBLIC_NODE/"))" primary" else " backup"
            }else ""
            event("request="+kind+" result="+status+" elapsedMs="+(System.nanoTime()-started)/1000000+
                " timeoutMs="+request.timeoutMs+node)
        }
    }
    private fun execute(request:Query,permitted:()->Boolean):String {
        val url=request.base.toHttpUrl().newBuilder().apply {
            request.params.forEach { (k,v)->addQueryParameter(k,v) }
        }.build()
        check(url.isHttps)
        val req=Request.Builder().url(url).tag(request.batch).header("User-Agent","Meridian-Android/0.3 (cycling planner)").apply {
            request.body?.let { post(it.toRequestBody("text/plain; charset=utf-8".toMediaType())) }
        }.build()
        val http=client.newBuilder().callTimeout(request.timeoutMs,TimeUnit.MILLISECONDS).addInterceptor { chain->
            if(!permitted())throw IOException("local only")
            chain.proceed(chain.request())
        }.build()
        val call=http.newCall(req)
        try {
            call.execute().use { r->
                if(!r.isSuccessful) throw WebError(r.code,r.header("Retry-After")?.toLongOrNull()?:90)
                val body=r.body?:throw IOException()
                val source=body.source()
                if(source.request(12L*1024*1024))throw IOException()
                return body.string()
            }
        }catch(e:IOException){
            if(call.isCanceled() && e !is InterruptedIOException)throw CancellationException()
            throw e
        }
    }
}

fun sha(value:String)=java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
    .joinToString(""){"%02x".format(it)}
fun Place.pair()=String.format(java.util.Locale.US,"%.6f,%.6f",lon,lat)
typealias LocalSolve = (Strategy,List<Place>)->Track
typealias LocalSolveWithNogos = (Strategy,List<Place>,List<AvoidPoint>)->Track
data class ResultLine(val primary:Choice,val alternate:Choice?=null,val fallback:String="")

private enum class Window(val uploadMs:Long,val routeMs:Long) {
    LOCAL_READY(4500,3000), ONLINE_ONLY(10000,10000)
}

class RoutingCoordinator(
    private val web:Sender,private val script:(Strategy)->String,
    private val hasLocal:(List<Place>)->Boolean,private val policy:()->Policy,
    private val connected:()->Boolean,private val now:()->Long=System::currentTimeMillis,
    private val installed:()->Map<String,Long> = {emptyMap()}
) {
    private val profiles=ConcurrentHashMap<String,FutureTask<String>>()
    private val cooldown=ConcurrentHashMap<String,Long>()
    private val warmed=AtomicBoolean()
    private class Budget:IOException()

    fun online(points:List<Place>)=policy().allows(points)&&connected()
    private fun window(points:List<Place>)=if(points.isNotEmpty() && hasLocal(points))
        Window.LOCAL_READY else Window.ONLINE_ONLY

    private fun missing(points:List<Place>):Nothing {
        val required=requiredTiles(points)
        val ready=installed()
        throw MissingSegmentException(required.filterNot(ready::containsKey).ifEmpty { required })
    }

    private fun <T:Any> tryNodes(window:Window,permit:()->Boolean,
                                 onFailure:(String)->Unit={},attempt:(String)->T):T? {
        val nodes=listOf(PUBLIC_NODE,policy().backup.trimEnd('/')).filter(::validNode).distinct()
        for(base in nodes) {
            if(!permit())break
            val quickKey="$base#quick"
            if((cooldown[base]?:0)>now() || window==Window.LOCAL_READY && (cooldown[quickKey]?:0)>now()){
                onFailure("节点冷却")
                continue
            }
            try {
                return attempt(base)
            } catch(e:Exception) {
                if(!permit())break
                when(e){
                    is Budget -> {onFailure("在线额度");break}
                    is WebError -> {
                        if(e.status in setOf(403,429))
                            cooldown[base]=now()+1000*e.retrySeconds.coerceIn(1,3600)
                        onFailure("HTTP "+e.status)
                    }
                    is InterruptedIOException -> {
                        cooldown[if(window==Window.LOCAL_READY)quickKey else base]=now()+90000
                        onFailure("在线超时")
                    }
                    else -> onFailure("节点不可用")
                }
            }
        }
        return null
    }

    private fun <T> parallel(modes:List<Strategy>,batch:Any=Any(),task:(Strategy,Any)->T):List<T> {
        if(modes.size==1)return listOf(task(modes.single(),batch))
        return runBlocking {
            modes.map { mode -> async(Dispatchers.IO) {
                try {
                    runInterruptible { task(mode,batch) }
                } catch(e:Exception) {
                    web.cancelBatch(batch)
                    throw e
                }
            }}.awaitAll()
        }
    }

    private data class Profile(val cacheKey:String,val id:String)
    private fun upload(base:String,mode:Strategy,window:Window,permit:()->Boolean,batch:Any):Profile {
        val body=script(mode)
        val hash=sha(body)
        val key="$base/$hash"
        val job=FutureTask {
            if(!permit())throw CancellationException()
            val response=try {
                web.send(Query("$base/profile/custom_$hash",body=body,timeoutMs=window.uploadMs,batch=batch),permit)
            } catch(e:Exception) {
                if(!permit())throw CancellationException()
                throw e
            }
            if(!permit())throw CancellationException()
            val data=JsonParser.parseString(response).asJsonObject
            val name=data.get("profileid")?.asString
            if(name==null || !name.matches(Regex("custom_[A-Za-z0-9_-]{1,128}")) ||
                !data.get("error")?.takeUnless { it.isJsonNull }?.asString.isNullOrEmpty())throw IOException()
            name
        }
        while(permit()) {
            val flight=profiles.putIfAbsent(key,job) ?: job
            if(flight===job)job.run()
            try {
                return Profile(key,flight.get())
            }catch(e:ExecutionException){
                profiles.remove(key,flight)
                if(flight!==job && e.cause is CancellationException)continue
                throw e.cause ?: e
            }
        }
        throw CancellationException()
    }

    fun prewarm(points:List<Place>, live:()->Boolean) {
        val permit={live() && online(points)}
        if(!permit() || !warmed.compareAndSet(false,true))return
        val window=window(points)
        tryNodes(window,permit){ base->
            parallel(listOf(Strategy.SHORT,Strategy.MAIN),WarmBatch()){mode,batch->upload(base,mode,window,permit,batch)}
        }
    }

    private fun solveOnline(base:String,mode:Strategy,profile:Profile,pts:List<Place>,
                            window:Window,ok:()->Boolean,batch:Any,nogos:List<AvoidPoint> = emptyList()):Track {
        val params=mutableMapOf("lonlats" to pts.joinToString("|"){it.pair()},"profile" to profile.id,
            "format" to "geojson","alternativeidx" to "0","profile:processUnusedTags" to "1")
        mode.param?.let {params["profile:roadplan_strategy"]=it}
        val publicNogos=nogos.filter { !policy().privateAt(listOf(it.point)) }
        val nogoStr=formatNogosParam(pts, publicNogos)
        if(nogoStr.isNotEmpty()) params["nogos"]=nogoStr
        if(!ok())throw CancellationException()
        try {
            val response=web.send(Query(base,params,timeoutMs=window.routeMs,batch=batch),ok)
            if(!ok())throw CancellationException()
            val track=parseBRouter(response,pts)
            val privateNogos=nogos.filter { policy().privateAt(listOf(it.point)) }
            if(privateNogos.isNotEmpty() && trackConflictsWithNogos(track.nodes, privateNogos)){
                throw IllegalStateException("路线经过隐私避让区，已切换本地")
            }
            return track
        }catch(e:WebError){
            if(e.status==400 || e.status==404)profiles.remove(profile.cacheKey)
            throw e
        }
    }

    private fun choose(plan:Plan,first:Track,next:Track?):ResultLine {
        val better=if(next!=null && chooseStrategy(plan.mode,first.metric(),listOf(next.metric()))==1)next else first
        val other=if(better===first)next else first
        return ResultLine(Choice(plan,better),other?.takeIf {it.nodes!=better.nodes}?.let{Choice(plan,it)})
    }

    private fun stitchTracks(parts:List<Track>, fallbackSource:Provider):Track {
        val nodes=mutableListOf<Place>()
        val unknown=mutableSetOf<Int>()
        val spans=mutableListOf<Span>()
        val cuts=mutableListOf<Int>()
        val risks=mutableListOf<RouteRisk>()
        for(t in parts){
            val shift=nodes.lastIndex.coerceAtLeast(0)
            val distOffset=if(nodes.isEmpty()) 0.0 else nodes.zipWithNext().sumOf { (a,b) -> a.distance(b) }
            if(nodes.isNotEmpty()){
                val prev=nodes.last()
                val start=t.nodes.first()
                require(prev.distance(start)<=2.0){"分段轨迹接点偏差过大"}
                if(start.height!=prev.height) nodes[shift]=prev.copy(height=null)
                cuts.add(shift)
            }
            val skip=if(nodes.isEmpty()) 0 else 1
            nodes.addAll(t.nodes.drop(skip))
            t.verifiedBreaks.orEmpty().mapTo(cuts){ it+shift }
            t.unknownEdges.mapTo(unknown){ it+shift }
            t.spans.mapTo(spans){ it.copy(start=it.start+shift, end=it.end+shift) }
            t.risks.mapTo(risks){ r->
                r.copy(
                    id="${r.kind}_${risks.size}",
                    startIdx=r.startIdx+shift,
                    endIdx=r.endIdx+shift,
                    startDistM=r.startDistM+distOffset,
                    endDistM=r.endDistM+distOffset
                )
            }
        }
        val sources=parts.map { it.source }.distinct()
        val chosen=if(sources.size==1) sources.single() else if(Provider.AMAP in sources) Provider.AMAP else fallbackSource
        return Track(nodes, unknownEdges=unknown, source=chosen, spans=spans, verifiedBreaks=cuts.ifEmpty { null }, risks=risks)
    }

    private fun routeLeg(initial:Plan,local:LocalSolveWithNogos,live:()->Boolean,budget:java.util.concurrent.atomic.AtomicInteger):ResultLine {
        require(initial.pins.size>=2)
        val nogos=initial.avoid
        var plan=initial
        var fallback=""
        var localOnly=!online(initial.points)
        val modes=listOf(Strategy.SHORT,initial.mode).distinct()
        while(true){
            if(!live())throw CancellationException()
            val fixed=plan
            val pts=fixed.points
            val permit={live() && online(initial.points) && online(pts)}
            val window=window(pts)
            val onlineResult=if(localOnly) null else tryNodes(window,permit,{fallback=it}){ base->
                if(budget.get()+modes.size>6)throw Budget()
                val scripts=modes.distinctBy{it.script}
                val uploaded=parallel(scripts){mode,batch->upload(base,mode,window,permit,batch)}
                val prepared=scripts.map{it.script}.zip(uploaded).toMap()
                if(!permit())throw CancellationException()
                budget.addAndGet(modes.size)
                val lines=parallel(modes){mode,batch->
                    solveOnline(base,mode,prepared.getValue(mode.script),pts,window,permit,batch,nogos)
                }
                choose(fixed,lines.first(),lines.getOrNull(1))
            }
            if(!live())throw CancellationException()
            val result=onlineResult ?: run {
                localOnly=true
                if(!hasLocal(pts))missing(pts)
                val first=local(Strategy.SHORT,pts,nogos)
                if(!live())throw CancellationException()
                val next=if(fixed.mode!=Strategy.SHORT)local(fixed.mode,pts,nogos) else null
                choose(fixed,first,next).copy(fallback=fallback)
            }
            if(!live())throw CancellationException()
            val line=result.primary.line
            if(!localOnly && (!permit() || !online(line.nodes))){localOnly=true;continue}
            val clean=fixed.withoutRetraces(line)
            if(clean==fixed){
                val alt=result.alternate?.takeIf{ (localOnly || online(it.line.nodes)) && it.plan.withoutRetraces(it.line)==it.plan }
                return result.copy(alternate=alt)
            }
            check(clean.pins.size<fixed.pins.size){"改道未能收敛"}
            plan=clean
        }
    }

    fun route(initial:Plan,local:LocalSolve,live:()->Boolean):ResultLine =
        routeWithNogos(initial,{s,p,_->local(s,p)},live)

    fun routeWithNogos(initial:Plan,local:LocalSolveWithNogos,live:()->Boolean):ResultLine {
        require(initial.pins.size>=2)
        val budget=java.util.concurrent.atomic.AtomicInteger(0)
        if(!initial.isMixedStrategy && initial.directLegs.isEmpty()) return routeLeg(initial,local,live,budget)
        val visibleIndices=initial.pins.indices.filterNot { initial.pins[it].shape }
        val legResults=mutableListOf<ResultLine>()
        val keptPins=mutableListOf<Pin>()
        val legModes=mutableListOf<Strategy>()
        var fallback=""
        for(i in 0 until visibleIndices.lastIndex){
            val from=visibleIndices[i]
            val to=visibleIndices[i+1]
            val legMode=initial.modeOf(i)
            val subPlan=Plan(initial.pins.subList(from,to+1).toList(), initial.title, legMode, avoid=initial.avoid)
            val solved=if(i in initial.directLegs){
                val direct=directTrack(subPlan.points)
                ResultLine(Choice(subPlan,direct))
            }else{
                routeLeg(subPlan,local,live,budget)
            }
            if(solved.fallback.isNotEmpty() && fallback.isEmpty()) fallback=solved.fallback
            legResults.add(solved)
            legModes.add(legMode)
            val skip=if(keptPins.isEmpty()) 0 else 1
            keptPins.addAll(solved.primary.plan.pins.drop(skip))
        }
        val mergedMode=if(legModes.distinct().size==1) legModes.first() else initial.mode
        val mergedLegModes=if(legModes.distinct().size==1) null else legModes
        val finalPlan=initial.copy(pins=keptPins, mode=mergedMode, legModes=mergedLegModes)
        val primaryTrack=stitchTracks(legResults.map { it.primary.line }, Provider.LOCAL)
        val altTrack=if(legResults.any { it.alternate!=null }) {
            stitchTracks(legResults.map { (it.alternate ?: it.primary).line }, Provider.LOCAL)
                .takeIf { it.nodes!=primaryTrack.nodes }
        } else null
        return ResultLine(Choice(finalPlan,primaryTrack), altTrack?.let { Choice(finalPlan,it) }, fallback)
    }

    fun preview(track:Track,plan:Plan,target:Place,local:LocalSolve,live:()->Boolean):Track =
        previewWithNogos(track,plan,target,{s,p,_->local(s,p)},live)

    fun previewWithNogos(track:Track,plan:Plan,target:Place,local:LocalSolveWithNogos,live:()->Boolean):Track {
        val legMode=plan.modeAt(track,target)
        val edited=plan.insertBend(track,target)
        val window=LocalWindow.forTarget(track,edited,target)
        val pts=window.points
        val nogos=plan.avoid
        if(!live())throw CancellationException()
        if(hasLocal(pts)){
            val mid=local(legMode,pts,nogos)
            if(!live())throw CancellationException()
            return window.splice(mid,target)
        }
        val inputs=edited.points+pts+target+track.nodes
        val gate={live() && online(inputs)}
        val timeout=Window.ONLINE_ONLY
        val result=tryNodes(timeout,gate){base->
            val batch=Any()
            val profile=upload(base,legMode,timeout,gate,batch)
            val mid=solveOnline(base,legMode,profile,pts,timeout,gate,batch,nogos)
            window.splice(mid,target)
        }
        if(!live())throw CancellationException()
        if(result==null || !gate() || !online(result.nodes))missing(pts)
        return result
    }
}

fun parseBRouter(text:String,requested:List<Place>):Track {
    val f=JsonParser.parseString(text).asJsonObject.getAsJsonArray("features").first().asJsonObject
    val geo=f.getAsJsonObject("geometry")
    require(geo.get("type").asString=="LineString")
    val nodes=geo.getAsJsonArray("coordinates").map {
        val a=it.asJsonArray
        require(a.size()>=3 && !a[2].isJsonNull)
        Place(a[0].asDouble,a[1].asDouble,a[2].asDouble.also {z->require(z in -500.0..9000.0)})
    }
    require(nodes.size>=2 && nodes.first().distance(requested.first())<=180 && nodes.last().distance(requested.last())<=180)
    require(match(nodes,requested).all{it.error<=180})
    val tags=MutableList(nodes.lastIndex){""}
    val messages=f.getAsJsonObject("properties")?.getAsJsonArray("messages")
    var cursor=0
    messages?.drop(1)?.forEach { item->
        val row=item.asJsonArray
        if(row.size()>9 && row[3].asDouble>0){
            val end=Place(row[0].asDouble/1e6,row[1].asDouble/1e6)
            val j=(cursor+1..nodes.lastIndex).firstOrNull{nodes[it].distance(end)<1.5}?:return@forEach
            for(i in cursor until j)tags[i]=row[9].asString
            cursor=j
        }
    }
    return roadTrack(nodes,tags,Provider.ONLINE).also {require(it.complete)}
}
