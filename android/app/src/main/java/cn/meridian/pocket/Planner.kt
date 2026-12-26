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
    private val redoStack=ArrayDeque<Board>()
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
    val library=RoadLibrary(
        context=app,
        allowed={ canTransfer && !disposed },
        relayProvider={
            val desktop=pairedDesktop
            val ep=syncLink.activeEndpoint
            if(desktop!=null && desktop.authToken.isNotBlank() && ep!=null && (linkState is LinkState.Online || linkState is LinkState.Syncing)){
                TileRelaySource(ep.first, ep.second, desktop.authToken, desktop.certSha256)
            } else null
        }
    )
    var offlineState by mutableStateOf(OfflineRouteState());private set
    val offlinePreparer:OfflinePreparer by lazy {
        OfflinePreparer(
            context=app,
            library=library,
            loadBaseStyleText={ name -> app.assets.open("styles/$name.json").bufferedReader().use { it.readText() } },
            onStateChanged={ st -> if(!disposed) offlineState=st }
        )
    }
    private var notifiedOfflineMapFallback=false
    private var lastNamed:List<Pair<Double,Double>>?=null
    var amapHealth by mutableStateOf(AmapHealth());private set
    var missing by mutableStateOf(listOf<String>());private set
    var incoming by mutableStateOf<Board?>(null);private set
    var opening by mutableStateOf(false);private set
    var importFailure by mutableStateOf("");private set
    var copies by mutableStateOf(listOf<File>());private set
    var showCopies by mutableStateOf(false)
    private var openId=0
    @Volatile private var customTileUrlRef=""
    @Volatile private var heatmapTileUrlRef=""
    val mapClient=OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(false)
        .cache(Cache(File(app.cacheDir,"map-areas"),96L*1024*1024))
        .addInterceptor { chain->
            val req=chain.request()
            if(disposed || !req.url.isHttps || !MapStyles.isAllowedMapRequest(req.url.host,req.url.encodedPath,customTileUrlRef,heatmapTileUrlRef))
                throw java.io.IOException("离线地图")
            val uaReq=req.newBuilder()
                .header("User-Agent","Meridian-Android/${BuildConfig.VERSION_NAME} (MapLibre-Native/11.11.0)")
            if(!webMaps || !available())chain.proceed(uaReq.cacheControl(CacheControl.FORCE_CACHE).build())
            else chain.proceed(uaReq.build())
        }.addNetworkInterceptor { chain->
            val req=chain.request()
            if(!webMaps || disposed || !available() || !req.url.isHttps || !MapStyles.isAllowedMapRequest(req.url.host,req.url.encodedPath,customTileUrlRef,heatmapTileUrlRef))
                throw java.io.IOException("离线地图")
            chain.proceed(req)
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
    var basemap by mutableStateOf(prefs.basemapId);private set
    var customTileUrl by mutableStateOf(prefs.customTileUrl.also { customTileUrlRef=it });private set
    var heatmapTileUrl by mutableStateOf(prefs.heatmapTileUrl.also { heatmapTileUrlRef=it });private set
    var showAlternatives by mutableStateOf(prefs.showAlternatives);private set
    var showContours by mutableStateOf(prefs.showContours);private set
    var showHeatmap by mutableStateOf(prefs.showHeatmap);private set
    var showLayersSheet by mutableStateOf(false)
    var immersiveMap by mutableStateOf(false)
    var mapStyleRevision by mutableIntStateOf(0);private set
    var network by mutableStateOf(available());private set
    var onlineMap by mutableStateOf(false);private set
    var data by mutableStateOf(Board(Plan(emptyList())));private set
    val current get()=data.route
    var preview by mutableStateOf<Track?>(null);private set
    var editing by mutableStateOf(false);private set
    var working by mutableStateOf(false);private set
    var message by mutableStateOf<String?>(null)
    var canUndo by mutableStateOf(false);private set
    var canRedo by mutableStateOf(false);private set
    var routeMenuPoint by mutableStateOf<Place?>(null)
    var pinMenuIndex by mutableIntStateOf(-1)
    var strategyScope by mutableStateOf(StrategyScope.ALL)
    var freehandMode by mutableStateOf(false);private set
    var freehandPoints by mutableStateOf<List<Place>>(emptyList());private set
    var focusedRisk by mutableStateOf<RouteRisk?>(null);private set
    var editingCue by mutableStateOf<CuePoint?>(null)
    var renamingTitle by mutableStateOf(false)
    var desktopInputMode by mutableStateOf(prefs.desktopInputMode);private set
    var autoPrewarmWifi by mutableStateOf(prefs.autoPrewarmWifi);private set
    var riderFix by mutableStateOf<RiderFix?>(null);private set
    var rideProgress by mutableStateOf(RideProgressState());private set
    var followMode by mutableStateOf(FollowMode.FREE)
    var rideTrackingActive by mutableStateOf(false);private set
    var locationStatus by mutableStateOf<String?>(null);private set
    private val progressEngine = RouteProgressEngine()
    private val rideLocation by lazy {
        RideLocationProvider(
            context = app,
            onFix = ::updateRiderFix,
            onStatusChanged = { msg -> locationStatus = msg }
        )
    }
    var pairedDesktop by mutableStateOf<PairedDesktop?>(null);private set
    var linkState by mutableStateOf<LinkState>(LinkState.Unpaired);private set
    var syncBusy by mutableStateOf(false);private set
    var syncNotice by mutableStateOf("");private set
    var myBooks by mutableStateOf<List<MeridianDb.BookRow>>(emptyList());private set
    var rides by mutableStateOf<List<MeridianDb.RideRow>>(emptyList());private set
    var showSyncSheet by mutableStateOf(false)
    var showMyBooks by mutableStateOf(false)
    var showRidesSheet by mutableStateOf(false)
    var previewingRide by mutableStateOf<MeridianDb.RideRow?>(null)
    var incomingHandoff by mutableStateOf<SyncHandoffEvent?>(null)
    val rideInbox:RideInbox by lazy {
        RideInbox(File(app.filesDir,"rides"), RepositoryRideStore(store))
    }
    private val syncLink:SyncLink by lazy {
        SyncLink(
            context=app,
            onStateChanged={ st ->
                if(!disposed){
                    val wasOnline=linkState is LinkState.Online
                    linkState=st
                    if(!wasOnline && st is LinkState.Online) syncPendingRidesNow()
                }
            },
            onEndpointVerified={ host, port ->
                if(!disposed){
                    val cur=pairedDesktop ?: return@SyncLink
                    if(cur.lastGoodHost!=host || cur.lastPort!=port){
                        val updated=cur.copy(lastGoodHost=host, lastPort=port)
                        pairedDesktop=updated
                        storage.execute { prefs.writePairedDesktop(updated) }
                    }
                }
            },
            onUnauthorized={
                if(!disposed){
                    val cur=pairedDesktop
                    if(cur!=null){
                        val cleared=cur.copy(authToken="")
                        pairedDesktop=cleared
                    }
                    storage.execute { prefs.writePairedDesktop(null) }
                    syncNotice=""
                    Log.w(TAG, "sync unauthorized; cleared authToken and entered NeedsRepair")
                }
            },
            onHandoff={ ev -> if(!disposed) incomingHandoff=ev },
            onIndexChanged={ if(!disposed) syncNow() }
        )
    }
    private val syncPushDebounce=Runnable { if(pairedDesktop!=null && !disposed && linkState is LinkState.Online) syncNow() }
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
    private var autoFetchedEpoch=-1L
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
        if(allow) notifiedOfflineMapFallback=false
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
        if(!was && network){
            if(onlineMap) mapStyleRevision++
            if(initialized && !working && !editing) enrich()
        }
    }
    init {
        app.contentResolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.AIRPLANE_MODE_ON),false,flightObserver)
        cm.registerDefaultNetworkCallback(listener)
        storage.execute{
            val p=prefs.readPolicy()
            val paired=runCatching { prefs.readPairedDesktop() }.getOrNull()
            val cachedCity=if(!p.strict && p.zones?.isEmpty()==true && available()) prefs.readCachedStartupCity() else null
            val problem=runCatching{key=prefs.readKey()}.isFailure
            val draft=runCatching { store.read() }
            val booksList=runCatching { store.listBooks() }.getOrDefault(emptyList())
            ui.post {
                if(disposed)return@post
                effective=p;policy=p;hasKey=key.isNotEmpty()
                myBooks=booksList
                if(paired!=null){
                    pairedDesktop=paired
                    startSyncRuntime(paired)
                }
                if(cachedCity!=null){
                    startupCenter=cachedCity
                    Log.i(TAG,"startup location=cached-ip(${cachedCity.lon},${cachedCity.lat})")
                }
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
                refreshRides()
                storage.execute { runCatching { rideInbox.pruneOldSyncedRawFiles() } }
            }
            val installed=runCatching{
                OfflineAssets.prepare(app)
                library.store.scan()
                if(!offlinePreparer.hasCachedOfflineStyle()) offlinePreparer.writeCanonicalOsmStyleFile()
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
                    storage.execute { runCatching { prefs.writeCachedStartupCity(resolved) } }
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
        if(!disposed && pairedDesktop!=null && b.route!=null && b.plan.portable?.readOnly==null){
            ui.removeCallbacks(syncPushDebounce)
            ui.postDelayed(syncPushDebounce, 1500L)
        }
    }
    fun onSyncForeground(){ syncLink.onForeground() }
    fun onSyncBackground(){ syncLink.onBackground() }
    private fun startSyncRuntime(desktop:PairedDesktop){
        syncLink.start(desktop)
    }
    private fun stopSyncRuntime(){
        syncLink.detachUnpaired()
    }
    fun refreshMyBooks(){
        storage.execute {
            val list=runCatching { store.listBooks() }.getOrDefault(emptyList())
            ui.post { if(!disposed) myBooks=list }
        }
    }
    fun pairWithUri(uri:String){
        val payload=SyncProtocol.parsePairingUri(uri) ?: run {
            syncNotice="连接码无效，请重新扫码"; return
        }
        syncBusy=true; syncNotice=""
        stages.submit {
            val res=runCatching {
                val devId=prefs.readOrCreateDeviceId()
                val model=android.os.Build.MODEL.orEmpty().ifBlank { "Meridian Android" }
                val paired=LanDirectTransport.pairWithDesktop(payload, devId, model)
                prefs.writePairedDesktop(paired)
                paired
            }
            ui.post {
                if(disposed)return@post
                syncBusy=false
                res.onSuccess { p ->
                    pairedDesktop=p
                    syncNotice=""
                    startSyncRuntime(p)
                    message="已连上「${p.name}」"
                    syncNow()
                }.onFailure { e ->
                    Log.w(TAG, "sync pairing failed: ${e.javaClass.simpleName} ${e.message}")
                    syncNotice="暂时连不上电脑，请确认在同一无线网络后重试"
                }
            }
        }
    }
    fun updateStaticSyncHost(host:String){
        val cur=pairedDesktop ?: return
        val updated=cur.copy(staticHost=host.trim())
        pairedDesktop=updated
        storage.execute { prefs.writePairedDesktop(updated) }
        if(cur.authToken.isNotBlank()) syncLink.updateDesktop(updated)
    }
    fun unpairDesktop(){
        stopSyncRuntime()
        pairedDesktop=null
        syncNotice=""
        storage.execute { prefs.writePairedDesktop(null) }
    }
    fun syncNow(){
        val desktop=pairedDesktop ?: return
        if(desktop.authToken.isBlank() || linkState is LinkState.NeedsRepair) return
        if(syncBusy) return
        syncBusy=true; syncNotice=""
        syncLink.notifySyncStart()
        val currentBoard=data
        stages.submit {
            val res=runCatching {
                // Save current editable routed plan into books table as pending before reconciling
                if(currentBoard.route!=null && currentBoard.plan.portable?.readOnly==null){
                    val bytes=Portable.write(currentBoard)
                    val loaded=PortableArchive.open(bytes.inputStream())
                    store.upsertBook(
                        documentId=loaded.documentId,
                        title=currentBoard.plan.title,
                        revision=loaded.revision,
                        manifestSha256=loaded.hash,
                        parentManifestSha256=loaded.parent,
                        distanceM=currentBoard.route.meters,
                        waypointCount=currentBoard.plan.visible.size,
                        bytes=bytes,
                        syncState="pending"
                    )
                }
                val transport=LanDirectTransport(desktop) { syncLink.activeEndpoint }
                val engine=SyncEngine(transport)
                engine.reconcile(object:LocalSyncStore {
                    override fun listLocalSummaries()=store.listSyncSummaries()
                    override fun readLocalBookBytes(documentId:String)=store.findBook(documentId)?.let { store.readBookBytes(it.filePath) }
                    override fun applyPulledBook(summary:SyncBookSummary, bytes:ByteArray){
                        val parsed=Portable.read(bytes.inputStream())
                        store.upsertBook(
                            documentId=summary.documentId,
                            title=parsed.plan.title,
                            revision=summary.revision,
                            manifestSha256=summary.manifestSha256,
                            parentManifestSha256=summary.parentManifestSha256,
                            distanceM=parsed.route?.meters ?: summary.distanceM,
                            waypointCount=parsed.plan.visible.size,
                            bytes=bytes,
                            syncState="synced",
                            updatedAtMs=summary.updatedAtMs
                        )
                    }
                    override fun markLocalSynced(documentId:String, remoteSummary:SyncBookSummary)=store.markBookSynced(documentId, remoteSummary)
                    override fun applyRemoteDelete(documentId:String)=store.softDeleteBook(documentId)
                    override fun preserveConflictBranch(local:SyncBookSummary, remote:SyncBookSummary, remoteBytes:ByteArray){
                        val parsed=Portable.read(remoteBytes.inputStream())
                        val branchId="${remote.documentId}_remote_r${remote.revision}"
                        store.upsertBook(
                            documentId=branchId,
                            title="${parsed.plan.title}（电脑版 r${remote.revision}）",
                            revision=remote.revision,
                            manifestSha256=remote.manifestSha256,
                            parentManifestSha256=remote.parentManifestSha256,
                            distanceM=parsed.route?.meters ?: remote.distanceM,
                            waypointCount=parsed.plan.visible.size,
                            bytes=remoteBytes,
                            syncState="conflict",
                            updatedAtMs=remote.updatedAtMs,
                            conflictOf=local.documentId
                        )
                    }
                })
            }
            ui.post {
                if(disposed)return@post
                syncBusy=false
                syncLink.notifySyncEnd()
                res.onSuccess { r ->
                    val updated=desktop.copy(lastSyncMs=System.currentTimeMillis())
                    pairedDesktop=updated
                    storage.execute { prefs.writePairedDesktop(updated) }
                    refreshMyBooks()
                    if(r.conflicts>0) message="同步完成，发现 ${r.conflicts} 份冲突分支已保留"
                    else if(r.pulled>0 || r.pushed>0) message="已同步（拉取 ${r.pulled} · 推送 ${r.pushed}）"
                }.onFailure { e ->
                    Log.w(TAG, "sync reconcile failed: ${e.javaClass.simpleName} ${e.message}")
                    if(e is SyncUnauthorizedException){
                        pairedDesktop=desktop.copy(authToken="")
                        storage.execute { prefs.writePairedDesktop(null) }
                    }
                }
            }
        }
    }
    fun acceptHandoff(){
        val ev=incomingHandoff ?: return
        incomingHandoff=null
        val desktop=pairedDesktop ?: return
        stages.submit {
            val res=runCatching {
                val local=store.findBook(ev.documentId)
                val bytes=if(local!=null && local.manifestSha256==ev.manifestSha256){
                    store.readBookBytes(local.filePath)
                } else {
                    LanDirectTransport(desktop) { syncLink.activeEndpoint }.downloadBook(ev.documentId, ev.manifestSha256).also { raw ->
                        val parsed=Portable.read(raw.inputStream())
                        store.upsertBook(
                            documentId=ev.documentId,
                            title=parsed.plan.title,
                            revision=ev.revision,
                            manifestSha256=ev.manifestSha256,
                            parentManifestSha256=parsed.plan.portable?.parentManifestSha256,
                            distanceM=parsed.route?.meters ?: 0.0,
                            waypointCount=parsed.plan.visible.size,
                            bytes=raw,
                            syncState="synced",
                            updatedAtMs=ev.updatedAtMs
                        )
                    }
                } ?: error("未找到分享的路线")
                Portable.read(bytes.inputStream())
            }
            ui.post {
                if(disposed)return@post
                res.onSuccess { board ->
                    remember(); data=board; places=emptyMap(); lastNamed=null
                    focusRequest++; refreshMap(); refreshMyBooks()
                    prewarmRouteTilesIfWifi(board.plan.points + board.route?.nodes.orEmpty())
                    message="已打开《${board.plan.title}》"
                }.onFailure { e ->
                    Log.w(TAG, "acceptHandoff failed: ${e.javaClass.simpleName} ${e.message}")
                    message="打开路线失败，请稍后重试"
                }
            }
        }
    }
    fun openMyBook(row:MeridianDb.BookRow){
        readBook {
            val raw=store.readBookBytes(row.filePath) ?: error("路线文件缺失")
            Portable.read(raw.inputStream())
        }
    }
    fun deleteMyBook(documentId:String){
        storage.execute {
            store.softDeleteBook(documentId)
            val list=store.listBooks()
            ui.post {
                if(!disposed){
                    myBooks=list
                    if(pairedDesktop!=null) syncNow()
                }
            }
        }
    }
    private fun remember(){
        if(history.size>=20)history.removeFirst()
        history.addLast(data)
        redoStack.clear()
        canUndo=true
        canRedo=false
    }
    fun toggleTheme(){dark=!dark;prefs.dark=dark}
    fun updateDesktopInputMode(value:Boolean){desktopInputMode=value;prefs.desktopInputMode=value}
    fun selectBasemap(id:BasemapId){
        basemap=id;prefs.basemapId=id;mapStyleRevision++
    }
    fun updateCustomTileUrl(url:String){
        val trimmed=url.trim()
        require(trimmed.isEmpty() || MapStyles.isValidHttpsXyzUrl(trimmed)){"请输入有效 HTTPS 地图地址"}
        customTileUrl=trimmed;customTileUrlRef=trimmed;prefs.customTileUrl=trimmed;mapStyleRevision++
    }
    fun updateHeatmapTileUrl(url:String){
        val trimmed=url.trim()
        require(trimmed.isEmpty() || MapStyles.isValidHttpsXyzUrl(trimmed)){"请输入有效 HTTPS 热图地址"}
        heatmapTileUrl=trimmed;heatmapTileUrlRef=trimmed;prefs.heatmapTileUrl=trimmed;mapStyleRevision++
    }
    fun updateShowAlternatives(value:Boolean){
        if(showAlternatives==value)return
        showAlternatives=value;prefs.showAlternatives=value;mapStyleRevision++
    }
    fun updateShowContours(value:Boolean){
        if(showContours==value)return
        showContours=value;prefs.showContours=value;mapStyleRevision++
    }
    fun updateShowHeatmap(value:Boolean){
        if(showHeatmap==value)return
        showHeatmap=value;prefs.showHeatmap=value;mapStyleRevision++
    }
    fun currentMapStyleOptions(useWithin:Boolean=false, inChinaRegion:Boolean=true)=MapStyleOptions(
        basemap=basemap,
        dark=dark,
        customTileUrl=customTileUrl,
        heatmapTileUrl=heatmapTileUrl,
        showHeatmap=showHeatmap,
        showContours=showContours,
        showAlternatives=showAlternatives,
        useWithinExpression=useWithin,
        inChinaRegion=inChinaRegion
    )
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
                if(ok){
                    effective=value;policy=value;hasKey=key.isNotBlank();about=false
                    if(value.strict || value.zones?.isNotEmpty()==true){
                        prefs.clearCachedStartupCity()
                        startupCenter=SHANGHAI_CENTER
                        ipLocated=false
                    }
                }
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
        if(library.autoMode || library.active=="prewarm")library.stop()
        offlinePreparer.pause()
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
                        val shouldAuto=label=="route" && canDownload && autoFetchedEpoch!=version
                        if(shouldAuto){
                            autoFetchedEpoch=version
                            message=null
                            val needed=e.requiredTiles
                            val protected=protectedTilesForEviction(data.plan.points)
                            offlineState=OfflineRouteState(OfflineStateKind.PREPARING, 0, computeOfflineRouteKey(data.plan.points))
                            library.ensureMissing(
                                tiles=needed,
                                protectedTiles=protected,
                                onProgressPct={ pct ->
                                    if(alive(version)){
                                        offlineState=OfflineRouteState(OfflineStateKind.PREPARING, pct, computeOfflineRouteKey(data.plan.points))
                                    }
                                },
                                onAllReady={
                                    if(alive(version) && missing.isNotEmpty()){
                                        missing=emptyList()
                                        retry()
                                    }
                                },
                                onFailed={ reason ->
                                    if(alive(version)){
                                        offlineState=OfflineRouteState(
                                            if(reason.contains("空间不足")) OfflineStateKind.LOW_SPACE else OfflineStateKind.DEGRADED,
                                            0,
                                            computeOfflineRouteKey(data.plan.points)
                                        )
                                        message=reason
                                    }
                                }
                            )
                        }else{
                            offlineState=OfflineRouteState(OfflineStateKind.NEEDS_WIFI, 0, computeOfflineRouteKey(data.plan.points))
                        }
                        return@onFailure
                    }
                    message=if(e is IllegalStateException || e is IllegalArgumentException)
                        e.message?.takeIf{it.length<100 && it.any { c->c.code in 0x3400..0x9fff }}?:"未找到匹配道路，请移动路点"
                        else "更新路线未完成，请稍后重试"
                }
            }
        }
    }
    private fun localWithNogos(id:Long):LocalSolveWithNogos={s,p,nogos->
        engine.guard(id)
        val line=library.store.withRoads {engine.solve(id,s,null,p,nogos)}
        library.store.touch(requiredTiles(p))
        require(match(line.nodes,p).all{it.error<180}){"请将路点移近可骑道路"}
        line
    }
    private fun compute(plan:Plan,saveUndo:Boolean=true,keepOld:Boolean=false,fit:Boolean=true){
        val before=data
        val isolated=before.isolated && plan.pins.isNotEmpty() && plan!==Plan.demo
        val hidden=policy.privateAt(plan.points)
        invalidate(!isolated && !hidden && !policy.strict)
        focusedRisk=null
        privateSolve=hidden
        if(saveUndo)remember()
        if(!keepOld){
            data=Board(plan,isolated=isolated)
            snapshot()
        }
        refreshMap()
        if(fit)focusRequest++
        if(plan.pins.size<2){
            places=emptyMap()
            lastNamed=null
            offlineState=OfflineRouteState(OfflineStateKind.IDLE)
            return
        }
        val version=epoch
        run("route",{ id->
            coordinator.routeWithNogos(plan,localWithNogos(id)){alive(version)&&engine.valid(id)}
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
            prewarmRouteTilesIfWifi(c.plan.points + c.line.nodes)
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
        if(!canEdit || editing) return
        if(strategyScope==StrategyScope.NEXT_LEG && data.plan.legCount>=1){
            legStrategy(data.plan.legCount-1, mode)
            return
        }
        if(mode!=data.plan.mode || data.plan.isMixedStrategy)
            compute(data.plan.copy(mode=mode, legModes=null))
    }
    fun reverseRoute(){
        if(!canEdit || editing || data.plan.pins.size<2)return
        compute(data.plan.reversed(), saveUndo=true, fit=false)
    }
    fun toggleFreehand(){
        if(!canEdit || editing)return
        if(freehandMode){
            if(freehandPoints.size>=2) finishFreehand() else cancelFreehand()
            return
        }
        freehandMode=true
        freehandPoints=listOfNotNull(data.plan.visible.lastOrNull()?.point)
    }
    fun addFreehandPoint(point:Place){
        if(!freehandMode)return
        if(freehandPoints.lastOrNull()?.distance(point)?.let { it<2.0 }==true)return
        freehandPoints=freehandPoints+point
    }
    fun cancelFreehand(){
        freehandMode=false
        freehandPoints=emptyList()
        message=null
    }
    fun finishFreehand(){
        val pts=freehandPoints
        freehandMode=false
        freehandPoints=emptyList()
        if(pts.size<2){ message=null; return }
        val plan=data.plan
        val startsFromLast=plan.visible.isNotEmpty() && plan.visible.last().point.distance(pts.first())<2.0
        val newPins=plan.pins.toMutableList()
        val newDirect=plan.directLegs.toMutableSet()
        val startIdx=if(startsFromLast) 1 else 0
        for(i in startIdx until pts.size){
            val legIdx=(newPins.count { !it.shape }-1).coerceAtLeast(0)
            if(newPins.isNotEmpty()) newDirect.add(legIdx)
            newPins.add(Pin(pts[i]))
        }
        val title=if(plan==Plan.demo) "我的骑行路线" else plan.title
        compute(plan.copy(pins=newPins, title=title, directLegs=newDirect), saveUndo=true, fit=false)
    }
    fun addAvoidPoint(point:Place, label:String=""){
        if(!canEdit || editing)return
        val existing=data.plan.avoid
        if(existing.any { it.point.distance(point)<25.0 }){
            message="此处已有避让点"
            return
        }
        val next=existing+AvoidPoint(point=point, radiusM=AvoidPoint.DEFAULT_NOGO_RADIUS_M, label=label.ifBlank { "150m 避让" })
        if(data.plan.pins.size>=2){
            compute(data.plan.copy(avoid=next), saveUndo=true, fit=false)
        }else{
            remember()
            data=data.copy(plan=data.plan.copy(avoid=next))
            snapshot()
        }
        message="已添加 150 m 避让区"
    }
    fun removeAvoidPoint(id:String){
        if(!canEdit || editing)return
        val next=data.plan.avoid.filterNot { it.id==id }
        if(next.size==data.plan.avoid.size)return
        if(data.plan.pins.size>=2) compute(data.plan.copy(avoid=next), saveUndo=true, fit=false)
        else { remember(); data=data.copy(plan=data.plan.copy(avoid=next)); snapshot() }
    }
    fun clearAvoidPoints(){
        if(!canEdit || editing || data.plan.avoid.isEmpty())return
        if(data.plan.pins.size>=2) compute(data.plan.copy(avoid=emptyList()), saveUndo=true, fit=false)
        else { remember(); data=data.copy(plan=data.plan.copy(avoid=emptyList())); snapshot() }
    }
    fun saveCue(cue:CuePoint){
        if(!canEdit)return
        val currentList=data.plan.cues
        val idx=currentList.indexOfFirst { it.id==cue.id }
        val next=if(idx>=0) currentList.toMutableList().apply { set(idx, cue) } else currentList+cue
        remember()
        data=data.copy(plan=data.plan.copy(cues=next))
        snapshot()
    }
    fun removeCue(id:String){
        if(!canEdit)return
        val next=data.plan.cues.filterNot { it.id==id }
        if(next.size==data.plan.cues.size)return
        remember()
        data=data.copy(plan=data.plan.copy(cues=next))
        snapshot()
    }
    fun focusRisk(risk:RouteRisk?){ focusedRisk=risk }
    fun dismissRisk(risk:RouteRisk){
        val next=data.plan.dismissedRisks+risk.dismissKey
        if(focusedRisk?.id==risk.id) focusedRisk=null
        data=data.copy(plan=data.plan.copy(dismissedRisks=next))
        snapshot()
    }
    fun restoreDismissedRisks(){
        if(data.plan.dismissedRisks.isEmpty())return
        data=data.copy(plan=data.plan.copy(dismissedRisks=emptySet()))
        snapshot()
    }
    fun updateAutoPrewarmWifi(enabled:Boolean){
        autoPrewarmWifi=enabled
        prefs.autoPrewarmWifi=enabled
        if(enabled && data.plan.pins.size>=2){
            prewarmRouteTilesIfWifi(data.plan.points + current?.nodes.orEmpty())
        }
    }
    private fun isUnmeteredNetwork():Boolean {
        if(flight()) return false
        val net=cm.activeNetwork ?: return false
        val caps=cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
            !cm.isActiveNetworkMetered
    }
    private fun protectedTilesForEviction(currentPoints:List<Place>):Set<String> {
        val out=LinkedHashSet<String>()
        runCatching { out.addAll(requiredTiles(currentPoints)) }
        for(row in myBooks.take(3)){
            runCatching {
                val raw=store.readBookBytes(row.filePath) ?: return@runCatching
                val board=Portable.read(raw.inputStream())
                val pts=board.plan.points + board.route?.nodes.orEmpty()
                if(pts.isNotEmpty()) out.addAll(requiredTiles(pts))
            }
        }
        return out
    }
    private fun protectedRouteKeys():Set<String> {
        val out=LinkedHashSet<String>()
        current?.nodes?.let { if(it.isNotEmpty()) out.add(computeOfflineRouteKey(it)) }
        return out
    }
    fun hasOfflineVectorStyle():Boolean = offlinePreparer.hasCachedOfflineStyle()
    fun hasCachedOfflineMapForCurrentRoute():Boolean {
        val pts=current?.nodes?.takeIf { it.isNotEmpty() } ?: data.plan.points
        return pts.isNotEmpty() && offlinePreparer.hasOfflineMapFor(pts)
    }
    fun notifyOfflineMapFallbackOnce(){
        if(!notifiedOfflineMapFallback){
            notifiedOfflineMapFallback=true
            ui.post { if(!disposed) message=OfflineCopy.SWITCHED_OFFLINE_MAP }
        }
    }
    fun clearAllOfflineData(){
        val protected=protectedTilesForEviction(data.plan.points + current?.nodes.orEmpty())
        val protectedKeys=protectedRouteKeys()
        offlinePreparer.clearAllRegions(protectedKeys)
        library.clearCache(protected)
        offlineState=OfflineRouteState(OfflineStateKind.IDLE)
    }
    fun onHostTrimBackground(){
        offlinePreparer.pause()
        stages.submit { runCatching { mapClient.connectionPool.evictAll() } }
    }
    private fun prewarmRouteTilesIfWifi(points:List<Place>){
        if(points.size<2) return
        val unmetered=isUnmeteredNetwork()
        val allow=autoPrewarmWifi && unmetered && canDownload
        offlinePreparer.prepareRoute(
            nodes=points,
            protectedTiles=protectedTilesForEviction(points),
            protectedRouteKeys=protectedRouteKeys(),
            unmeteredWifi=unmetered,
            allowDownload=allow
        )
    }
    fun clearLegBendsAt(point:Place){
        if(!canEdit || editing)return
        val line=current ?: return
        val next=data.plan.clearLegBendsAt(line, point)
        if(next!=data.plan) compute(next, saveUndo=true, fit=false)
    }
    // --- Phase 5: Ride follow location, smart next-stage recognition & on-ride quick rerouting ---
    fun cycleRideFollowMode(){
        if(!rideTrackingActive){
            rideTrackingActive=true
            followMode=FollowMode.CENTERED
            rideLocation.start()
            return
        }
        followMode=when(followMode){
            FollowMode.FREE -> FollowMode.CENTERED
            FollowMode.CENTERED -> FollowMode.FOLLOW_NORTH
            FollowMode.FOLLOW_NORTH -> FollowMode.FOLLOW_HEADING
            FollowMode.FOLLOW_HEADING -> FollowMode.FREE
        }
        if(followMode==FollowMode.FREE){
            message="已切换为自由浏览（再次点击恢复随行）"
        }
    }
    fun onLocationPermissionResult(granted:Boolean){
        if(granted){
            rideTrackingActive=true
            followMode=FollowMode.CENTERED
            rideLocation.start()
        }else{
            rideTrackingActive=false
            followMode=FollowMode.FREE
            locationStatus="未授予定位权限，可长按路线标记进度"
            message="未授予定位权限，可长按路线或海拔图「标记我在这里」"
        }
    }
    fun stopRideLocation(){
        rideTrackingActive=false
        followMode=FollowMode.FREE
        rideLocation.stop()
        if(rideProgress.manualAnchor.not()){
            riderFix=null
            rideProgress=RideProgressState()
            progressEngine.reset()
        }
    }
    fun onHostResume(){
        if(initialized){
            network=available()
            refreshMap()
            if(onlineMap) mapStyleRevision++
        }
        if(rideTrackingActive) rideLocation.resume()
    }
    fun onHostPause(){
        rideLocation.pause()
    }
    private fun lookupLabel(p:Place):String = places[bucket(p)]?.title.orEmpty()
    fun updateRiderFix(fix:RiderFix){
        riderFix=fix
        val line=current ?: return
        rideProgress=progressEngine.update(line, data.plan, fix, ::lookupLabel)
    }
    fun refreshRideProgressForCurrentTrack(){
        val line=current ?: run {
            if(rideProgress.status!=RideStatus.IDLE){
                rideProgress=RideProgressState()
                progressEngine.reset()
            }
            return
        }
        val fix=riderFix
        if(fix!=null && !rideProgress.manualAnchor){
            rideProgress=progressEngine.update(line, data.plan, fix, ::lookupLabel)
        }else if(rideProgress.manualAnchor){
            rideProgress=progressEngine.anchorAtAlong(line, data.plan, rideProgress.alongM, ::lookupLabel)
        }
    }
    fun setManualProgressAt(point:Place){
        val line=current ?: return
        rideProgress=progressEngine.anchorAtPoint(line, data.plan, point, ::lookupLabel)
        val snap=rideProgress.nearestRoutePoint ?: point
        riderFix=RiderFix(snap.lon, snap.lat, accuracyM=10f, source=FixSource.MANUAL)
        followMode=FollowMode.FREE
    }
    fun setManualProgressAlong(alongM:Double){
        val line=current ?: return
        rideProgress=progressEngine.anchorAtAlong(line, data.plan, alongM, ::lookupLabel)
        val snap=rideProgress.nearestRoutePoint ?: RouteProgressEngine.interpolateAtAlong(line, alongM)
        riderFix=RiderFix(snap.lon, snap.lat, accuracyM=10f, source=FixSource.MANUAL)
        followMode=FollowMode.FREE
    }
    fun clearRideProgress(){
        rideProgress=RideProgressState()
        progressEngine.reset()
        if(!rideTrackingActive) riderFix=null
    }
    fun rejoinFromCurrent(){
        if(!canEdit || editing)return
        val pos=riderFix?.let { Place(it.lonWgs84, it.latWgs84) } ?: rideProgress.nearestRoutePoint ?: return
        val next=RidePlanMutations.rejoinFromCurrent(data.plan, rideProgress, pos) ?: return
        compute(next, saveUndo=true, fit=false)
        message="已从当前位置接回下一站"
    }
    fun skipNextWaypoint(){
        if(!canEdit || editing)return
        val next=RidePlanMutations.skipNextWaypoint(data.plan, rideProgress) ?: return
        compute(next, saveUndo=true, fit=false)
        message="已跳过下一途经点"
    }
    fun insertBeforeNextWaypoint(hit:SearchHit){
        if(!canEdit || editing)return
        val next=RidePlanMutations.insertBeforeNextWaypoint(data.plan, rideProgress, hit.point, hit.label) ?: return
        pending=null
        compute(next, saveUndo=true, fit=false)
        message="已插到下一站前"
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
    fun addPoint(point:Place, label:String=""){
        if(!initialized || editing || !canEdit)return
        val pin=Pin(point,label=label)
        val plan=data.plan
        val pins=plan.pins.toMutableList()
        if(pins.isNotEmpty() && pins.last().point.distance(point)<2){message="路点过近";return}
        val action=if(pins.isEmpty())0 else 3
        pins.add(pin)
        val title=if(plan==Plan.demo)"我的骑行路线" else plan.title
        val nextModes=keepLegModesOnInsert(plan, pins, pins.lastIndex, action)
        showPins=false
        compute(plan.copy(pins=pins,title=title,legModes=nextModes), fit=false)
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
        redoStack.addLast(data)
        data=history.removeLast()
        canUndo=history.isNotEmpty()
        canRedo=redoStack.isNotEmpty()
        focusRequest++;refreshMap()
        snapshot()
        if(current==null && data.plan.pins.size>=2)retry() else enrich()
        Log.i(TAG,"undo")
    }
    fun redo(){
        if(redoStack.isEmpty()||editing)return
        invalidate()
        history.addLast(data)
        data=redoStack.removeLast()
        canUndo=history.isNotEmpty()
        canRedo=redoStack.isNotEmpty()
        focusRequest++;refreshMap()
        snapshot()
        if(current==null && data.plan.pins.size>=2)retry() else enrich()
        Log.i(TAG,"redo")
    }
    fun labelPin(index:Int, label:String){
        if(!canEdit)return
        val pins=data.plan.pins.toMutableList()
        if(index !in pins.indices)return
        val cleaned=label.trim().take(48)
        pins[index]=pins[index].copy(label=cleaned)
        data=data.copy(plan=data.plan.copy(pins=pins))
        snapshot()
    }
    fun movePinToEndpoint(index:Int, asStart:Boolean){
        if(!canEdit || editing)return
        val vis=data.plan.pins.indices.filterNot { data.plan.pins[it].shape }
        if(index !in vis || vis.size<2)return
        val target=if(asStart) vis.first() else vis.last()
        if(index!=target) reorderPin(index, target)
    }
    fun movePin(index:Int, point:Place){
        if(!canEdit || editing)return
        val pins=data.plan.pins.toMutableList()
        if(index !in pins.indices)return
        if(pins[index].point.distance(point)<1.0)return
        pins[index]=pins[index].copy(point=point, label="")
        if(pins.zipWithNext().any{(a,b)->a.point.distance(b.point)<2}){message="路点过近";return}
        compute(data.plan.copy(pins=pins), saveUndo=true, fit=false)
    }
    fun reorderPin(fromIndex:Int, toIndex:Int){
        if(!canEdit || editing)return
        val oldPlan=data.plan
        val visIndices=oldPlan.pins.indices.filterNot { oldPlan.pins[it].shape }
        val fromPos=visIndices.indexOf(fromIndex)
        val toPos=visIndices.indexOf(toIndex)
        if(fromPos<0 || toPos<0 || fromPos==toPos)return
        val stops=oldPlan.visible.toMutableList()
        val moved=stops.removeAt(fromPos)
        stops.add(toPos, moved)
        // Reordering invalidates intermediate bend pins and direct leg indices cleanly.
        compute(oldPlan.copy(pins=stops, legModes=null, directLegs=emptySet()), saveUndo=true, fit=false)
    }
    fun insertViaAt(point:Place){
        if(!canEdit || editing)return
        pending=SearchHit(point,"")
        place(1)
    }
    fun clearBends(){
        if(!canEdit || editing)return
        val kept=data.plan.pins.filterNot { it.shape }
        if(kept.size==data.plan.pins.size)return
        compute(data.plan.copy(pins=kept), saveUndo=true, fit=false)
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
            val result=coordinator.previewWithNogos(line,plan,point,localWithNogos(id)){alive(version)&&engine.valid(id)}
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
        require(uri.scheme=="content" && uri.authority!=app.packageName+".files"){"请选择文件管理器中的路线"}
        app.contentResolver.openInputStream(uri)?.use(Portable::read)?:error("文件读取失败")
    }
    fun refreshRides(){
        storage.execute {
            val list=runCatching { store.listActiveRides() }.getOrDefault(emptyList())
            ui.post { if(!disposed) rides=list }
        }
    }
    fun deleteRide(row:MeridianDb.RideRow){
        if(previewingRide?.id==row.id) previewingRide=null
        storage.execute {
            rideInbox.deleteRide(row)
            val list=runCatching { store.listActiveRides() }.getOrDefault(emptyList())
            ui.post { if(!disposed) rides=list }
        }
    }
    fun syncPendingRidesNow(){
        val desktop=pairedDesktop ?: return
        val ep=syncLink.activeEndpoint ?: return
        if(desktop.authToken.isBlank()) return
        storage.execute {
            runCatching {
                rideInbox.syncPendingToDesktop(ep.first, ep.second, desktop.authToken, desktop.certSha256)
            }.onSuccess { res ->
                if(res.uploaded>0 || res.markedSyncedFromIndex>0) refreshRides()
            }.onFailure { err ->
                if(err is SyncUnauthorizedException){
                    ui.post { if(!disposed) syncLink.notifyUnauthorized() }
                } else {
                    Log.w(TAG, "ride sync deferred: ${err.javaClass.simpleName}")
                }
            }
        }
    }
    fun importExternalUris(uris:List<Uri>, sourceApp:String?=null){
        if(uris.isEmpty()) return
        storage.execute {
            var importedCount=0
            var importedDistM=0.0
            var dupCount=0
            var errMsg:String?=null
            var routeFallbackUri:Uri?=null
            var gpxRouteFallbackUri:Uri?=null
            for(uri in uris){
                if(uri.scheme!="content" || uri.authority==app.packageName+".files") continue
                val name=runCatching { fileLabel(app, uri) }.getOrDefault("")
                val bytes=runCatching {
                    app.contentResolver.openInputStream(uri)?.use { input ->
                        val out=java.io.ByteArrayOutputStream()
                        val buf=ByteArray(16*1024)
                        var total=0L
                        while(true){
                            val n=input.read(buf)
                            if(n<0) break
                            total+=n
                            if(total>MAX_RIDE_FILE_BYTES) error("文件超过 50 MB 上限")
                            out.write(buf,0,n)
                        }
                        out.toByteArray()
                    }
                }.getOrElse {
                    errMsg=it.message?.takeIf { m -> m.contains("50 MB") } ?: "无法读取文件"
                    null
                } ?: continue

                when(val out=rideInbox.ingestBytes(bytes, name, sourceApp)){
                    is RideImportOutcome.Imported -> {
                        importedCount++
                        importedDistM+=out.row.distanceM
                    }
                    is RideImportOutcome.Duplicate -> dupCount++
                    is RideImportOutcome.RouteInstead -> {
                        if(out.format==ExternalTrackFormat.MERIDIAN && routeFallbackUri==null) routeFallbackUri=uri
                        else if(out.format==ExternalTrackFormat.GPX && gpxRouteFallbackUri==null) gpxRouteFallbackUri=uri
                    }
                    is RideImportOutcome.Rejected -> if(errMsg==null) errMsg=out.reason
                }
            }
            val updatedList=runCatching { store.listActiveRides() }.getOrDefault(emptyList())
            ui.post {
                if(disposed) return@post
                rides=updatedList
                when {
                    importedCount>0 -> {
                        message=formatRideToastSummary(importedCount, importedDistM)
                        showRidesSheet=true
                        if(linkState is LinkState.Online) syncPendingRidesNow()
                    }
                    dupCount>0 && routeFallbackUri==null && gpxRouteFallbackUri==null -> {
                        message="这条骑行已经导入过"
                        showRidesSheet=true
                    }
                    routeFallbackUri!=null -> openBook(routeFallbackUri!!)
                    gpxRouteFallbackUri!=null -> importGpx(gpxRouteFallbackUri!!)
                    errMsg!=null -> message=errMsg
                }
            }
        }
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
                            it.message!!.take(90) else "路线无法读取，原规划已保留"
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
            }).map{SearchHit(it,it.pair(),"")}
        }else emptyList()
        if(q.size==2 || privateMode || !coordinator.online(data.plan.points+current?.nodes.orEmpty())){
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
        rideLocation.stop()
        syncLink.close()
        invalidate()
        app.contentResolver.unregisterContentObserver(flightObserver)
        cm.unregisterNetworkCallback(listener)
        ui.removeCallbacksAndMessages(null)
        library.close()
        mapClient.dispatcher.cancelAll();engine.close();stages.shutdownNow()
        storage.execute {store.close()};storage.shutdown()
    }
}
