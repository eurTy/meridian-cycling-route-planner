package cn.meridian.pocket

import android.app.Application
import android.net.*
import android.provider.Settings
import android.database.ContentObserver
import android.os.*
import android.util.Log
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import java.io.File
import java.util.ArrayDeque
import java.util.concurrent.*
import okhttp3.OkHttpClient
import okhttp3.CacheControl
import okhttp3.Cache

const val TAG="Meridian"
class Planner(private val app:Application):AndroidViewModel(app){
    private val ui=Handler(Looper.getMainLooper())
    private val storage=Executors.newSingleThreadExecutor()
    private val stages=Executors.newFixedThreadPool(3)
    private val history=ArrayDeque<Board>()
    private val store=Repository(app)
    private val prefs=Preferences(app)
    private val root=OfflineAssets.root(app)
    private val engine=Engine(root)
    private val web=Transport{Log.i(TAG,it)}
    private val cm=app.getSystemService(ConnectivityManager::class.java)
    private fun flight()=Settings.Global.getInt(app.contentResolver,Settings.Global.AIRPLANE_MODE_ON,0)==1
    private fun available()=!flight() && cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)==true
    private val mainland=Mainland{app.assets.open("mainland.json").bufferedReader().use{it.readText()}}
    @Volatile private var key=""
    @Volatile private var epoch=0L
    @Volatile private var disposed=false
    @Volatile private var effective=Policy(true,null)
    @Volatile private var tilesReady=false
    @Volatile private var webMaps=false
    private var extra:Future<*>?=null
    private var geo:Future<*>?=null
    private var searchJob:Future<*>?=null
    @Volatile private var networkPause=false
    @Volatile private var canTransfer=false
    @Volatile private var canWarm=false
    val library=RoadLibrary(app){canTransfer && !disposed}
    private var lastNamed:List<Pair<Double,Double>>?=null
    var amapHealth by mutableStateOf(AmapHealth());private set
    var missing by mutableStateOf(listOf<String>());private set
    var incoming by mutableStateOf<Board?>(null);private set
    var opening by mutableStateOf(false);private set
    var importFailure by mutableStateOf("");private set
    var copies by mutableStateOf(listOf<File>());private set
    var showCopies by mutableStateOf(false)
    private var openId=0
    val mapClient=OkHttpClient.Builder().followRedirects(false)
        .cache(Cache(File(app.cacheDir,"map-areas"),96L*1024*1024))
        .addInterceptor { chain->
            val req=chain.request()
            if(disposed || req.url.host!="tiles.openfreemap.org" || !req.url.isHttps)
                throw java.io.IOException("离线地图")
            if(!webMaps || !available())chain.proceed(req.newBuilder().cacheControl(CacheControl.FORCE_CACHE).build())
            else chain.proceed(req)
        }.addNetworkInterceptor { chain->
            if(!webMaps || disposed || !available())throw java.io.IOException("离线地图")
            chain.proceed(chain.request())
        }.build()
    private fun covered(pts:List<Place>)=tilesReady && library.store.covers(pts)
    private val coordinator=RoutingCoordinator(web,{s->app.assets.open("profiles2/cycling-"+s.script+".brf").bufferedReader().use{it.readText()}},
        ::covered,{effective},{!networkPause && available()},installed=library.store::installed)
    private val provider=AmapGateway(web,{key},mainland::contains,onHealth={h->ui.post{if(!disposed)amapHealth=h}})
    var policy by mutableStateOf(effective);private set
    var initialized by mutableStateOf(false);private set
    var readyTiles by mutableStateOf(false);private set
    var hasKey by mutableStateOf(false);private set
    var dark by mutableStateOf(prefs.dark);private set
    var network by mutableStateOf(available());private set
    var onlineMap by mutableStateOf(false);private set
    var data by mutableStateOf(Board(Plan(emptyList())));private set
    val current get()=data.route
    var preview by mutableStateOf<Track?>(null);private set
    var editing by mutableStateOf(false);private set
    var working by mutableStateOf(false);private set
    var message by mutableStateOf<String?>(null)
    var canUndo by mutableStateOf(false);private set
    var center by mutableStateOf<Place?>(null);private set
    var startupCenter by mutableStateOf(SHANGHAI_CENTER);private set
    var startupLocationReady by mutableStateOf(false);private set
    var recenterRequest by mutableIntStateOf(0);private set
    private var ipLocated=false
    var about by mutableStateOf(false)
    var sharing by mutableStateOf(false)
    var showPins by mutableStateOf(false)
    var showSearch by mutableStateOf(false)
    var selectedPin by mutableIntStateOf(-1)
    var pending by mutableStateOf<SearchHit?>(null)
    var results by mutableStateOf<List<SearchHit>>(emptyList())
    var searching by mutableStateOf(false)
    var focusRequest by mutableIntStateOf(0)
    var places by mutableStateOf<Map<String,Address>>(emptyMap());private set
    var review by mutableStateOf("");private set
    var failure by mutableStateOf("");private set
    var amapLive by mutableStateOf(false);private set
    private var targetPlan:Plan?=null
    private var lastDispatch=0L
    private var privateSolve=false
    private var waiting=false
    private var searchId=0L
    val privateMode get()=privateSolve || policy.privateAt(data.plan.points+listOfNotNull(center)) || current?.let{ policy.privateAt(it.nodes) }==true
    val readOnly get()=data.plan.portable?.readOnly
    val canEdit get()=readOnly==null && (current?.meters?:0.0)<=250000
    val canDownload get()=network && !policy.strict && !privateMode && !opening && !data.isolated
    val status get()=when{
        !initialized -> "准备中"
        privateMode -> "隐私本地"
        !network || policy.strict || data.isolated -> "本地离线"
        amapLive -> "在线 · 高德实时"
        failure.isNotBlank() -> "本地离线"
        else -> "在线"
    }
    private fun refreshMap(){
        networkPause=opening || data.isolated
        val allow=network && initialized && !networkPause && !policy.strict && policy.zones?.isEmpty()==true
        canWarm=initialized && canDownload
        canTransfer=canWarm
        if(!canTransfer)library.stop()
        webMaps=allow
        if(!allow)mapClient.dispatcher.cancelAll()
        onlineMap=allow
    }
    private val flightObserver=object:ContentObserver(ui){
        override fun onChange(selfChange:Boolean){updateConnection()}
    }
    private val listener=object:ConnectivityManager.NetworkCallback(){
        override fun onLost(network:Network)=changed()
        override fun onAvailable(network:Network)=changed()
        override fun onCapabilitiesChanged(network:Network,caps:NetworkCapabilities)=changed()
        private fun changed(){ui.post { updateConnection() }}
    }
    private fun updateConnection(){
        if(disposed)return
        val was=network
        network=available()
        if(!network){amapLive=false;web.stop()}
        refreshMap()
        if(!was && network && initialized && !working && !editing)enrich()
    }
    init {
        app.contentResolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.AIRPLANE_MODE_ON),false,flightObserver)
        cm.registerDefaultNetworkCallback(listener)
        storage.execute{
            val p=prefs.readPolicy()
            val problem=runCatching{key=prefs.readKey()}.isFailure
            val draft=runCatching { store.read() }
            ui.post {
                if(disposed)return@post
                effective=p;policy=p;hasKey=key.isNotEmpty()
                initialized=true
                val saved=draft.getOrNull()
                val droppedDemo=saved!=null && saved.plan.isBuiltInDemo()
                data=if(saved!=null && !droppedDemo) saved else Board(Plan(emptyList()))
                if(droppedDemo){
                    snapshot()
                    Log.i(TAG,"dropped built-in demo draft on startup")
                }
                focusRequest++
                refreshMap()
                if(problem)message="无法读取已保存的 Key，请重新设置"
                if(draft.isFailure)message="草稿无法读取，请新建路线"
                Log.i(TAG,"draft restored="+(current!=null)+" pins="+data.plan.pins.size)
                if(current!=null && !opening && !data.isolated)enrich()
                locateStartupIfNeeded(isLaunch=true)
            }
            val installed=runCatching{
                OfflineAssets.prepare(app)
                library.store.scan()
            }.isSuccess
            tilesReady=installed
            ui.post{
                if(disposed)return@post
                library.sync()
                readyTiles=installed
                if(!installed)message="本地路网校验失败"
                if(!opening && !data.isolated && !working && installed){
                    if(current==null && draft.isSuccess && data.plan.pins.size>=2)compute(data.plan,false)
                    else if(canWarm){
                        val points=data.plan.points+current?.nodes.orEmpty()
                        stages.submit { coordinator.prewarm(points){canWarm && !disposed} }
                    }
                }
            }
        }
    }
    private fun locateStartupIfNeeded(isLaunch:Boolean=false){
        val shouldLocate=!ipLocated && data.plan.pins.isEmpty() && !opening && !data.isolated && network && !policy.strict && policy.zones?.isEmpty()==true
        if(!shouldLocate){
            if(isLaunch){
                startupLocationReady=true
                Log.i(TAG,"startup location=default(${startupCenter.lon},${startupCenter.lat}) reason=skip")
            }
            return
        }
        stages.submit {
            val permit={ !disposed && !policy.strict && policy.zones?.isEmpty()==true && available() && data.plan.pins.isEmpty() }
            val resolved=fetchStartupLocation(web, permit)
            ui.post {
                if(disposed)return@post
                if(resolved!=null && data.plan.pins.isEmpty()){
                    ipLocated=true
                    startupCenter=resolved
                    Log.i(TAG,"startup location=ip(${resolved.lon},${resolved.lat})")
                }else if(isLaunch){
                    Log.i(TAG,"startup location=default(${startupCenter.lon},${startupCenter.lat}) reason=fallback")
                }
                if(isLaunch)startupLocationReady=true
            }
        }
    }
    private fun alive(v:Long)=v==epoch&&!disposed
    private fun after(v:Long,action:()->Unit){ui.post{if(alive(v))action()}}
    private fun snapshot(){
        val b=data
        if(!disposed)storage.execute{
            runCatching{store.save(b)}.onFailure { ui.post {message="草稿保存失败，请先导出"} }
        }
    }
    private fun remember(){
        if(history.size>=20)history.removeFirst()
        history.addLast(data)
        canUndo=true
    }
    fun toggleTheme(){dark=!dark;prefs.dark=dark}
    fun updatePolicy(value:Policy,secret:String?){
        val needsRestart=working
        invalidate()
        effective=Policy(true,null);policy=effective;refreshMap()
        val id=epoch
        working=true
        storage.execute {
            val ok=runCatching {prefs.write(value,secret);key=prefs.readKey()}.isSuccess
            after(id){
                if(ok && secret!=null)provider.resetHealth()
                if(ok){effective=value;policy=value;hasKey=key.isNotBlank();about=false}
                else message="设置保存失败，已强制本地"
                working=false;refreshMap()
                Log.i(TAG,"policy saved=$ok strict="+policy.strict+" zones="+policy.zones?.size)
                if(ok && !data.isolated && data.plan.pins.size>=2 && (needsRestart || current==null || current?.source!=Provider.LOCAL && (privateMode||policy.strict))) compute(data.plan,false)
                else enrich()
            }
        }
    }
    fun cancelSearch(){
        searchId++;searchJob?.cancel(true);searching=false;showSearch=false;results=emptyList()
    }
    private fun invalidate(keepWarm:Boolean=false){
        epoch++;engine.cancel()
        if(!keepWarm)canWarm=false
        web.stop(keepWarm=keepWarm);cancelSearch()
        missing=emptyList()
        geo?.cancel(true);extra?.cancel(true)
        ui.removeCallbacks(dispatch)
        working=false;waiting=false
        center=null;editing=false;preview=null;targetPlan=null
        review="";amapLive=false;failure="";message=null;privateSolve=false
        selectedPin=-1;pending=null
    }
    private fun <T> run(label:String,task:(Long)->T,accept:(T)->Unit){
        working=true
        val version=epoch
        engine.submit(job={id->
            val t=SystemClock.elapsedRealtime()
            task(id).also {Log.i(TAG,"$label id=$id elapsedMs="+(SystemClock.elapsedRealtime()-t))}
        }) { id,result->
            after(version){
                if(!engine.valid(id))return@after
                working=false
                result.onSuccess(accept).onFailure {e->
                    if(label=="preview")preview=null
                    Log.w(TAG,"$label failed type="+e.javaClass.simpleName)
                    if(e is MissingSegmentException){
                        missing=e.requiredTiles
                        message="缺少路网 "+missing.take(2).joinToString("、")+(if(missing.size>2)" 等" else "")
                        return@onFailure
                    }
                    message=if(e is IllegalStateException || e is IllegalArgumentException)
                        e.message?.takeIf{it.length<100 && it.any { c->c.code in 0x3400..0x9fff }}?:"未找到匹配道路，请移动路点"
                        else "求解未完成，请检查路网或网络"
                }
            }
        }
    }
    private fun local(id:Long):LocalSolve={s,p->
        engine.guard(id)
        val line=library.store.withRoads {engine.solve(id,s,null,p)}
        require(match(line.nodes,p).all{it.error<180}){"请将路点移近可骑道路"}
        line
    }
    private fun compute(plan:Plan,saveUndo:Boolean=true,keepOld:Boolean=false,fit:Boolean=true){
        val before=data
        val isolated=before.isolated && plan.pins.isNotEmpty() && plan!==Plan.demo
        val hidden=policy.privateAt(plan.points)
        invalidate(!isolated && !hidden && !policy.strict)
        privateSolve=hidden
        if(saveUndo)remember()
        if(!keepOld){
            data=Board(plan,isolated=isolated)
            snapshot()
        }
        refreshMap()
        if(fit)focusRequest++
        if(plan.pins.size<2){places=emptyMap();lastNamed=null;return}
        val version=epoch
        run("route",{ id->
            coordinator.route(plan,local(id)){alive(version)&&engine.valid(id)}
        }){ result->
            val c=result.primary
            val prior=if(keepOld && saveUndo)before.route?.let{Choice(before.plan,it)} else null
            data=Board(c.plan,c.line,prior ?: result.alternate,isolated=isolated)
            network=available()
            refreshMap()
            failure=result.fallback
            val snapMax=match(c.line.nodes, c.plan.visible.map { it.point }).maxOfOrNull { it.error } ?: 0.0
            if(plan.pins.size>c.plan.pins.size)message="已移除原路折返点"
            else if(snapMax>=1000.0)message="接道偏移 %.1f km，建议重新选点".format(snapMax/1000.0)
            else if(snapMax>=250.0)message="接道偏移 %.0f m，请核对起终点".format(snapMax)
            if(fit)focusRequest++
            Log.i(TAG,"ready source="+c.line.source+" mode="+plan.strategyLabel()+" fallback="+failure+" points="+c.line.nodes.size+" bends="+c.plan.pins.count{it.shape})
            snapshot()
            enrich()
            if(prior==null && plan.pins==Plan.demo.pins && tilesReady && c.line.source==Provider.LOCAL){
                engine.submit(job={id->library.store.withRoads{engine.route(id,plan.mode,Demo.detour)}}) {id,other->
                    after(version){
                        if(!engine.valid(id)||data.route!==c.line)return@after
                        other.getOrNull()?.let{
                            data=data.copy(other=Choice(Plan.alternate.copy(title=plan.title,mode=plan.mode),it))
                            snapshot()
                        }
                    }
                }
            }
        }
    }
    fun retry(){if(canEdit)compute(data.plan,false,keepOld=current!=null)}
    fun reset(){
        showPins=false
        compute(Plan(emptyList(),mode=data.plan.mode))
        recenterRequest++
        locateStartupIfNeeded()
    }
    fun demo(){showPins=false;compute(Plan.demo)}
    fun rename(name:String){
        if(readOnly!=null)return
        val title=name.trim().take(48).ifBlank{"我的骑行路线"}
        data=data.copy(plan=data.plan.copy(title=title));snapshot()
    }
    fun strategy(mode:Strategy) {
        if(canEdit && !editing && (mode!=data.plan.mode || data.plan.isMixedStrategy))
            compute(data.plan.copy(mode=mode, legModes=null))
    }
    fun legStrategy(legIndex:Int, mode:Strategy) {
        if(!canEdit || editing) return
        val next=data.plan.withLegMode(legIndex, mode)
        if(next!=data.plan) compute(next)
    }
    private fun keepLegModesOnInsert(plan:Plan, newPins:List<Pin>, insertedIndex:Int, action:Int):List<Strategy>? {
        if(!plan.isMixedStrategy) return null
        val oldModes=plan.effectiveLegModes()
        val visiblePos=newPins.subList(0, insertedIndex+1).count { !it.shape } - 1
        val next=oldModes.toMutableList()
        when(action){
            1 -> {
                val at=(visiblePos-1).coerceIn(0, next.lastIndex)
                next.add(at+1, next[at])
            }
            3 -> next.add(plan.mode)
        }
        val newLegCount=(newPins.count { !it.shape }-1).coerceAtLeast(0)
        return next.takeIf { it.size==newLegCount && it.distinct().size>1 }
    }
    fun place(action:Int){
        if(!canEdit){pending=null;message="请先新建可编辑路线";return}
        val hit=pending?:return
        val pin=Pin(hit.point,label=hit.label)
        val plan=data.plan
        val pins=plan.pins.toMutableList()
        var insertedAt=pins.lastIndex
        when{
            pins.isEmpty()->{ pins.add(pin); insertedAt=0 }
            action==0->{ pins[0]=pin; insertedAt=0 }
            action==1 && pins.size>=2->{
                val line=current
                val index=if(line!=null){
                    val pos=match(line.nodes,listOf(pin.point)).first().along
                    match(line.nodes,plan.points).indexOfFirst{it.along>pos}.let{if(it<0)pins.lastIndex else it.coerceIn(1,pins.lastIndex)}
                }else pins.lastIndex
                pins.add(index,pin)
                insertedAt=index
            }
            action==2 && pins.size>=2 -> { pins[pins.lastIndex]=pin; insertedAt=pins.lastIndex }
            else->{ pins.add(pin); insertedAt=pins.lastIndex }
        }
        if(pins.zipWithNext().any{(a,b)->a.point.distance(b.point)<2}){pending=null;message="路点过近";return}
        val title=if(plan==Plan.demo)"我的骑行路线" else plan.title
        val nextModes=keepLegModesOnInsert(plan, pins, insertedAt, action)
        showPins=false;compute(plan.copy(pins=pins,title=title,legModes=nextModes))
    }
    fun changePin(i:Int,promote:Boolean){
        if(!canEdit)return
        val oldPlan=data.plan
        val pins=oldPlan.pins.toMutableList()
        if(i !in pins.indices)return
        val wasShape=pins[i].shape
        val visibleBefore=pins.subList(0,i).count { !it.shape }
        if(promote)pins[i]=pins[i].copy(shape=false) else pins.removeAt(i)
        while(pins.firstOrNull()?.shape==true)pins.removeAt(0)
        while(pins.lastOrNull()?.shape==true)pins.removeAt(pins.lastIndex)
        var nextModes:List<Strategy>?=null
        if(oldPlan.isMixedStrategy){
            val modes=oldPlan.effectiveLegModes().toMutableList()
            if(promote && wasShape){
                val leg=(visibleBefore-1).coerceIn(0, modes.lastIndex)
                modes.add(leg+1, modes[leg])
            } else if(!promote && !wasShape && modes.size>1){
                val dropIdx=visibleBefore.coerceIn(0, modes.lastIndex)
                modes.removeAt(dropIdx)
            }
            val newLegCount=(pins.count { !it.shape }-1).coerceAtLeast(0)
            nextModes=modes.takeIf { it.size==newLegCount && it.distinct().size>1 }
        }
        showPins=false
        compute(oldPlan.copy(pins=pins, legModes=nextModes))
    }
    fun swap(choice:Choice?=data.other?:data.amap){
        if(readOnly!=null || choice==null || editing || working)return
        invalidate();remember()
        data=data.choose(choice.copy(plan=choice.plan.copy(title=data.plan.title)))
        showPins=false;focusRequest++;refreshMap();snapshot()
        Log.i(TAG,"swap source="+current?.source)
        enrich()
    }
    fun undo(){
        if(history.isEmpty()||editing)return
        invalidate()
        data=history.removeLast();canUndo=history.isNotEmpty();focusRequest++;refreshMap()
        snapshot()
        if(current==null && data.plan.pins.size>=2)retry() else enrich()
        Log.i(TAG,"undo")
    }
    fun edit(point:Place){
        if(!canEdit||working||current==null||editing)return
        invalidate()
        editing=true;move(point)
    }
    fun move(point:Place){
        if(!editing || center?.distance(point)?.let{it<1}==true)return
        center=point;working=true;message=null;missing=emptyList();refreshMap()
        if(!waiting) {
            waiting=true
            val delay=if(covered(data.plan.points+point)||privateMode||policy.strict)170L else 350L
            ui.postDelayed(dispatch,(lastDispatch+delay-SystemClock.uptimeMillis()).coerceAtLeast(0L))
        }
    }
    private val dispatch=Runnable {
        waiting=false
        val point=center?:return@Runnable
        val line=current?:return@Runnable
        val plan=data.plan
        val version=epoch
        lastDispatch=SystemClock.uptimeMillis()
        web.stop()
        run("preview",{id->
            val edited=plan.insertBend(line,point)
            val result=coordinator.preview(line,plan,point,local(id)){alive(version)&&engine.valid(id)}
            require(match(result.nodes,listOf(point)).first().error<180){"请将准星移近道路"}
            edited to result
        }){(plan2,track)->
            if(editing && center==point){
                preview=track;targetPlan=plan2
                Log.i(TAG,"preview ready "+track.km+" km")
            }else working=waiting
        }
    }
    fun cancel(){
        invalidate()
        refreshMap()
        Log.i(TAG,"edit cancel")
        enrich()
    }
    fun adopt(){
        val next=targetPlan?:return
        if(!editing||waiting||working||preview?.via!=center)return
        Log.i(TAG,"adopt recompute")
        compute(next,keepOld=true,fit=false)
    }
    fun listCopies(){
        storage.execute {
            val list=store.copies()
            ui.post{if(!disposed){copies=list;showCopies=true}}
        }
    }
    fun openBook(uri:Uri)=readBook{
        require(uri.scheme=="content" && uri.authority!=app.packageName+".files"){"请选择文件管理器中的路书"}
        app.contentResolver.openInputStream(uri)?.use(Portable::read)?:error("文件读取失败")
    }
    fun importGpx(uri:Uri)=readBook{
        require(uri.scheme=="content" && uri.authority!=app.packageName+".files"){"请选择文件管理器中的 GPX 文件"}
        val gpx=app.contentResolver.openInputStream(uri)?.use(RouteFiles::parseGpx)?:error("文件读取失败")
        val nodes=gpx.nodes
        val breaks=mutableListOf<Int>()
        var span=0.0
        for(i in 1 until nodes.size){
            span+=nodes[i-1].distance(nodes[i])
            if(span>=200000.0 && i<nodes.lastIndex){
                breaks.add(i)
                span=0.0
            }
        }
        val track=Track(nodes,verifiedBreaks=breaks.ifEmpty{null})
        val plan=Plan(listOf(Pin(nodes.first(),label="起点"),Pin(nodes.last(),label="终点")),gpx.title,data.plan.mode)
        Board(plan,track,isolated=true)
    }
    fun openCopy(copy:File){
        if(copy !in copies)return
        readBook{DraftCodec.decode(copy.readBytes())}
    }
    private fun readBook(load:()->Board){
        if(committing)return
        val token=++openId
        invalidate()
        opening=true;incoming=null;importFailure=""
        showCopies=false;showPins=false;about=false;sharing=false;library.visible=false
        refreshMap()
        storage.execute{
            val result=runCatching(load)
            ui.post{
                if(!disposed && token==openId){
                    result.onSuccess {
                        incoming=it
                        Log.i(TAG,"book verified pins="+it.plan.pins.size+" points="+it.route?.nodes?.size+" bends="+it.plan.pins.count{p->p.shape}+" alternatives="+listOfNotNull(it.other,it.amap).size)
                    }.onFailure {
                        importFailure=if(it is IllegalArgumentException && it.message?.contains(Regex("[一-龥]"))==true)
                            it.message!!.take(90) else "路书无法读取，原规划已保留"
                    }
                }
            }
        }
    }
    var committing by mutableStateOf(false);private set
    fun dismissBook(){
        if(committing)return
        openId++;opening=false;incoming=null;importFailure="";refreshMap()
    }
    fun acceptBook(){
        if(committing)return
        val next=incoming?.copy(isolated=true)?:return
        val before=data
        committing=true
        storage.execute{
            val ok=runCatching{store.activate(before,next)}.isSuccess
            ui.post{
                if(!disposed){
                    committing=false
                    if(ok){
                        remember();data=next;places=emptyMap();lastNamed=null
                        focusRequest++;dismissBook()
                        Log.i(TAG,"book opened local=true mode="+data.plan.mode+" elev="+current?.complete)
                    }else{
                        incoming=null;importFailure="保存空间不足或写入失败，当前规划未改变"
                    }
                }
            }
        }
    }
    fun enableBookNetwork(){
        if(readOnly!=null)return
        data=data.copy(isolated=false)
        refreshMap();snapshot()
    }
    fun importTile(uri:Uri)=library.importFrom(uri)
    fun benchmark(){
        if(editing||working||current==null)return
        about=false;invalidate()
        run("lab",{library.store.withRoads{Bench.measure(engine,it)}}){message="离线测试完成，结果已写入 Meridian 日志"}
    }

    private fun enrich(){
        if(opening || data.isolated || readOnly!=null)return
        extra?.cancel(true);geo?.cancel(true)
        val state=data
        val line=state.route?:return
        val plan=state.plan
        val v=epoch
        val all=plan.points+line.nodes
        val active={alive(v) && !Thread.currentThread().isInterrupted}
        val sensitive=privateSolve
        val allow={active() && !sensitive && coordinator.online(all)}
        if(allow() && key.isNotEmpty() && line.source!=Provider.AMAP){
            extra=stages.submit {
                try{
                    val r=provider.review(plan,line){allow() && effective.allows(it)}?:return@submit
                    if(!allow())return@submit
                    after(v){
                        if(data.route!==line || !allow())return@after
                        review=r.summary
                        amapLive=r.candidate!=null || r.same+r.avoided>0
                        if(r.candidate!=null){
                            data=data.copy(amap=Choice(plan,r.candidate))
                            snapshot()
                        }
                        Log.i(TAG,"review same="+r.same+" other="+r.avoided+" alt="+(r.candidate!=null))
                    }
                }catch(e:Exception){
                    if(active())after(v){ review="高德暂不可用";amapLive=false }
                }
            }
        }
        val locations=plan.visible.map{it.point.lon to it.point.lat}
        if(lastNamed==locations)return
        geo=stages.submit {
            val seen=mutableSetOf<String>()
            for(p in plan.visible.map{it.point}){
                if(!active())break
                val cell=bucket(p)
                if(!seen.add(cell))continue
                runCatching {
                    val cached=store.find(p)
                    val value=cached?:provider.reverse(p,allow)?:return@runCatching
                    if(!active())return@runCatching
                    if(cached==null && allow())store.persist(p,value)
                    Log.i(TAG,"administrative name "+if(cached==null)"stored" else "cache hit")
                    after(v){ if(data.route===line)places=places+(cell to value) }
                }
            }
            if(active())after(v){ if(data.route===line)lastNamed=locations }
        }
    }
    fun search(text:String){
        val query=text.trim()
        if(query.isEmpty())return
        val id=++searchId
        searchJob?.cancel(true)
        val q=query.split(Regex("[,，\\s]+")).mapNotNull{it.toDoubleOrNull()}
        val local=if(q.size==2){
            val (a,b)=q
            listOfNotNull(when{
                a in -180.0..180.0 && b in -85.0..85.0->Place(a,b)
                b in -180.0..180.0 && a in -85.0..85.0->Place(b,a)
                else->null
            }).map{SearchHit(it,it.pair(),"WGS-84")}
        }else DemoNames.all.filter{it.label.contains(query)}
        if(q.size==2 || privateMode || !coordinator.online(data.plan.points+current?.nodes.orEmpty()) || local.isNotEmpty()){
            results=local;searching=false;return
        }
        searching=true;results=emptyList()
        val v=epoch
        val pts=data.plan.points+current?.nodes.orEmpty()
        searchJob=stages.submit {
            val hits=runCatching {provider.search(query){alive(v)&& !Thread.currentThread().isInterrupted &&coordinator.online(pts)}}.getOrDefault(emptyList())
            after(v){ if(id==searchId){results=hits;searching=false} }
        }
    }
    override fun onCleared() {
        disposed=true
        invalidate()
        app.contentResolver.unregisterContentObserver(flightObserver)
        cm.unregisterNetworkCallback(listener)
        ui.removeCallbacksAndMessages(null)
        library.close()
        mapClient.dispatcher.cancelAll();engine.close();stages.shutdownNow()
        storage.execute {store.close()};storage.shutdown()
    }
}
object DemoNames {
    val all=listOf(
        SearchHit(Place(115.852,28.700),"红谷滩区"), SearchHit(Place(115.902,28.700),"东湖区"),
        SearchHit(Place(115.900,28.666),"南昌市"),SearchHit(Place(115.885,28.65),"西湖区"),
        SearchHit(Place(115.863,28.668),"赣江"),SearchHit(Place(115.846,28.643),"朝阳大桥"),
        SearchHit(Place(115.929,28.717),"青山湖"),SearchHit(Place(115.882,28.686),"滕王阁"))
}
