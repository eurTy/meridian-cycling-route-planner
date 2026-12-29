package cn.meridian.pocket

import com.google.gson.JsonParser
import java.io.InterruptedIOException
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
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

private enum class Window(val uploadMs:Long,val routeMs:Long) {
    LOCAL_READY(4500,3000), ONLINE_ONLY(10000,10000)
}

/** Successful profile IDs only. The key is derived from the service and bundled BRF, never the route. */
interface ProfileIds {
    fun lookup(key: String): String?
    fun put(key: String, name: String?)
}

/** Shared by the user's initial GET, seam repairs and the optional comparison. */
internal class LegRequests {
    val count = AtomicInteger()
    var approved: OnlineCandidateCache.Segment? = null
}

internal class OnlineRoutingClient(
    private val web: Sender,
    private val script: (Strategy) -> String,
    private val hasLocal: (List<Place>) -> Boolean,
    private val policy: () -> Policy,
    private val connected: () -> Boolean,
    private val now: () -> Long,
    private val preferLocal: Boolean,
    private val profileIds: ProfileIds?
) {
    private val onlineCandidates = OnlineCandidateCache(now)
    private val networkSlots = Semaphore(2, true)
    fun clear() = onlineCandidates.clear()

    // A coalesced request waits outside the two network slots.
    private fun send(query: Query, permit: () -> Boolean): String {
        while (!networkSlots.tryAcquire(100L, TimeUnit.MILLISECONDS)) {
            if (!permit()) throw CancellationException()
        }
        try {
            if (!permit()) throw CancellationException()
            return web.send(query, permit)
        } finally {
            networkSlots.release()
        }
    }

    private val profiles=ConcurrentHashMap<String,FutureTask<String>>()
    private val cooldown=ConcurrentHashMap<String,Long>()
    private val warmed=AtomicBoolean()
    private class Budget:IOException()

    fun online(points:List<Place>)=policy().allows(points)&&connected()
    private fun window(points:List<Place>)=if(points.isNotEmpty() && hasLocal(points))
        Window.LOCAL_READY else Window.ONLINE_ONLY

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
                        onFailure(if (e.status == 429) "在线服务繁忙" else "在线服务暂不可用")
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
        if(modes.isEmpty())return emptyList()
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

    private data class Profile(val cacheKey:String,val id:String,val restored:Boolean=false)
    private fun upload(base:String,mode:Strategy,window:Window,permit:()->Boolean,batch:Any,
                       body:String=script(mode),hash:String=sha(body)):Profile {
        val key="$base/$hash"
        val saved=profileIds?.lookup(sha(key))
        if (saved != null && saved.matches(Regex("custom_[A-Za-z0-9_-]{1,128}"))) {
            if (!permit()) throw CancellationException()
            return Profile(key,saved,restored=true)
        }
        val job=FutureTask {
            if(!permit())throw CancellationException()
            val response=try {
                send(Query("$base/profile/custom_$hash",body=body,timeoutMs=window.uploadMs,batch=batch),permit)
            } catch(e:Exception) {
                if(!permit())throw CancellationException()
                throw e
            }
            if(!permit())throw CancellationException()
            val data=JsonParser.parseString(response).asJsonObject
            val name=data.get("profileid")?.asString
            if(name==null || !name.matches(Regex("custom_[A-Za-z0-9_-]{1,128}")) ||
                !data.get("error")?.takeUnless { it.isJsonNull }?.asString.isNullOrEmpty())throw IOException()
            profileIds?.put(sha(key),name)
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
        if (!permit()) return
        val window=window(points)
        if ((preferLocal && window == Window.LOCAL_READY) || !warmed.compareAndSet(false,true)) return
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
            val response=send(Query(base,params,timeoutMs=window.routeMs,batch=batch),ok)
            if(!ok())throw CancellationException()
            val track=parseBRouter(response,pts)
            val privateNogos=nogos.filter { policy().privateAt(listOf(it.point)) }
            if(privateNogos.isNotEmpty() && trackConflictsWithNogos(track.nodes, privateNogos)){
                throw IllegalStateException("路线经过隐私避让区，已切换本地")
            }
            return track
        }catch(e:WebError){
            if(e.status==400 || e.status==404) {
                profiles.remove(profile.cacheKey)
                profileIds?.put(sha(profile.cacheKey),null)
            }
            throw e
        }
    }

    fun route(fixed: Plan, covered: Boolean, requests: LegRequests,
              permit: () -> Boolean, onlyRequested: Boolean = false, compare: Boolean = false,
              onFailure: (String) -> Unit): ResultLine? {
        val budget = requests.count
        val window = if (covered) Window.LOCAL_READY else Window.ONLINE_ONLY
        val pts = fixed.points
        val nogos = fixed.avoid
        val modes = when {
            compare -> Strategy.entries
            onlyRequested -> listOf(fixed.mode)
            else -> listOf(Strategy.SHORT, fixed.mode).distinct()
        }
        val forbidden = AtomicReference<ForbiddenRoad?>()
        var overLimit = false
        val result = tryNodes(window, permit, onFailure) { base ->
            val gate=policy().let { it.copy(zones=it.zones?.toList()) }
            val allowed={ permit() && policy()==gate }
            val exclusions=nogos.map { it.point to it.radiusM }
            val points=pts.toList()
            val segment=OnlineCandidateCache.Segment(base,points,exclusions,gate)
            if (compare && requests.approved != segment) throw IOException("No matching foreground request")
            val available=onlineCandidates.available(segment)
            val order=listOf(Strategy.SHORT,Strategy.MAIN,Strategy.CLIMB)
            val found=mutableMapOf<Strategy,Track>()
            val pending=mutableMapOf<Strategy,Pair<String,OnlineCandidateCache.Key>>()
            // Other strategies may improve this choice, but never wait for or request them.
            for(mode in order) {
                if(mode !in modes && mode.param !in available)continue
                val body=try { script(mode) } catch(e:IOException) {
                    if(mode in modes)throw e
                    continue
                }
                val key=OnlineCandidateCache.Key(segment,sha(body),mode.param)
                val cached=onlineCandidates.lookup(key)
                if(cached!=null)found[mode]=cached
                else if(mode in modes)pending[mode]=body to key
            }
            val missingModes=pending.keys.toList()
            if (compare && fixed.mode !in found) throw Budget()
            val solved=parallel(missingModes){mode,batch->
                try {
                    val (body,key)=pending.getValue(mode)
                    val hash=key.scriptHash
                    onlineCandidates.candidate(key,window.uploadMs+window.routeMs,allowed) {
                        if(budget.get()>=6)throw Budget()
                        // Start this GET when its own profile is ready, independently of the other BRF.
                        fun request(profile: Profile): Track {
                            if(!allowed())throw CancellationException()
                            if(budget.incrementAndGet()>6)throw Budget()
                            return solveOnline(base,mode,profile,points,window,allowed,batch,nogos)
                        }
                        val profile=upload(base,mode,window,allowed,batch,body,hash)
                        try { request(profile) } catch (e: WebError) {
                            if (!profile.restored || (e.status != 400 && e.status != 404)) throw e
                            request(upload(base,mode,window,allowed,batch,body,hash))
                        }
                    }
                } catch (_: LegTooLong) {
                    null
                } catch (e: ForbiddenRoad) {
                    forbidden.compareAndSet(null,e)
                    null
                }
            }
            if(!allowed())throw CancellationException()
            solved.forEachIndexed { index,line -> if(line!=null)found[missingModes[index]]=line }
            val lines=order.mapNotNull(found::get)
            if (lines.isEmpty()) {
                forbidden.get()?.let { throw it }
                overLimit = true
                throw LegTooLong()
            }
            val pool=MeasuredRoutes(lines)
            val best=pool.select(fixed.mode)
            val other=pool.lines.firstOrNull { it.nodes!=best.nodes }
            // A newly obtained profile can also improve an earlier mode. Only return
            // modes actually solved against this node and this exact set of inputs.
            val partial=onlyRequested && found.size<order.size
            if (onlyRequested) requests.approved=segment
            val ranked=if(partial) emptyMap() else found.keys.associateWith(pool::select)
            ResultLine(Choice(fixed,best),other?.let { Choice(fixed,it) }, ranked=ranked,needsCompletion=partial)
        }
        if (result == null && permit()) {
            forbidden.get()?.let { throw it }
            if (overLimit) throw LegTooLong()
        }
        return result
    }

    fun preview(plan: Plan, legMode: Strategy, window: LocalWindow, target: Place,
                gate: () -> Boolean): Track? {
        val pts = window.points
        val nogos = plan.avoid
        val timeout=Window.ONLINE_ONLY
        return tryNodes(timeout,gate){base->
            val batch=Any()
            val profile=upload(base,legMode,timeout,gate,batch)
            val mid=solveOnline(base,legMode,profile,pts,timeout,gate,batch,nogos)
            window.splice(mid,target)
        }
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
    val signals=mutableSetOf<Int>()
    val messages=f.getAsJsonObject("properties")?.getAsJsonArray("messages")
    var cursor=0
    messages?.drop(1)?.forEach { item->
        val row=item.asJsonArray
        if(row.size()>9 && row[3].asDouble>0){
            val end=Place(row[0].asDouble/1e6,row[1].asDouble/1e6)
            val j=(cursor+1..nodes.lastIndex).firstOrNull{nodes[it].distance(end)<1.5}?:return@forEach
            for(i in cursor until j)tags[i]=row[9].asString
            if(row.size()>10 && row[10].isJsonPrimitive && hasTrafficSignal(row[10].asString))signals.add(j-1)
            cursor=j
        }
    }
    return roadTrack(nodes,tags,Provider.ONLINE,signalEdges=signals).also {require(it.complete)}
}
