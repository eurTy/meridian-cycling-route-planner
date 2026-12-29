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
internal fun allowOnlineMap(
    network: Boolean,
    initialized: Boolean,
    networkPause: Boolean,
    strict: Boolean,
    zones: List<Zone>?
): Boolean = network && initialized && !networkPause && !strict && zones != null

class Planner(private val app:Application):AndroidViewModel(app){
    private val ui=Handler(Looper.getMainLooper())
    private val storage=Executors.newSingleThreadExecutor()
    private val stages=Executors.newFixedThreadPool(3)
    private val history=ArrayDeque<Board>()
    private val redoStack=ArrayDeque<Board>()
    private val store=Repository(app)
    private val prefs=Preferences(app)
    private val root=OfflineAssets.root(app)
    private val engine=Engine(root){ Log.i(TAG,it) }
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
    var tab by mutableStateOf(AppTab.HOME); private set
    var mapEditing by mutableStateOf(false)
    val mapVisible get()=tab.showsMap
    var profileCursor by mutableStateOf<Double?>(null)
    var storageRequested by mutableStateOf(false)
    var exportFormat by mutableStateOf(prefs.exportFormat);private set
    var exportBoard by mutableStateOf<Board?>(null)
    var exportGroup by mutableStateOf(emptyList<Board>())
    var relay by mutableStateOf<RelaySession?>(null)
    fun closeShare(){
        sharing=false;exportBoard=null;exportGroup=emptyList();relay=null
    }
    var hillshade by mutableStateOf(prefs.hillshade);private set
    var defaultShading by mutableStateOf(prefs.hillshade);private set
    var defaultBasemap by mutableStateOf(prefs.basemapId);private set
    var defaultContours by mutableStateOf(prefs.showContours);private set
    var events by mutableStateOf(emptyList<String>());private set
    private fun record(event:String){
        val time=java.time.LocalTime.now().withNano(0)
        events=(listOf("$time  $event")+events).take(24)
    }
    fun updateExportFormat(v:String){exportFormat=v;prefs.exportFormat=v}
    fun updateHillshade(value:Boolean){
        defaultShading=value;hillshade=value;prefs.hillshade=value;mapStyleRevision++
    }
    fun temporaryBasemap(id:BasemapId){if(id!=basemap){basemap=id;mapStyleRevision++}}
    fun temporaryOverlays(shading:Boolean,contours:Boolean,alternatives:Boolean,heat:Boolean){
        hillshade=shading;showContours=contours;showAlternatives=alternatives;showHeatmap=heat;mapStyleRevision++
    }
    fun navigate(to:AppTab) {
        val transition=tabTransition(tab,to,mapEditing)
        if(transition.endEdit)finishMapEdit()
        if(transition.dismissPreview){
            profileCursor=null;previewingRide=null;immersiveMap=false
            showSearch=false;cancelSearch();pending=null;routeMenuPoint=null
        }
        tab=transition.to
    }
    fun finishMapEdit(){
        if(editing)cancel()
        if(freehandMode)cancelFreehand()
        mapEditing=false;selectedPin=-1
        if(!working && current!=null && !routeSaved && data.plan.portable==null && !data.recording)saveCurrentRoute()
    }
    private val writer=RouteLibraryWriter(store)
    private var session=0L
    private var saving:Board?=null
    var routeSaved by mutableStateOf(false);private set
    private val saveLater=Runnable { if(!disposed && !mapEditing && !routeSaved && !working && data.plan.portable==null)saveCurrentRoute() }
    fun saveCurrentRoute(){
        val b=data
        if(disposed || b.recording || b.route==null || b===saving || routeSaved || b.plan.portable?.readOnly!=null)return
        ui.removeCallbacks(saveLater)
        val localOnly=b.isolated || policy.privateAt(b.route.nodes) || policy.privateAt(b.plan.points)
        val id=session
        saving=b
        val readyKey=offlineState.takeIf{it.kind==OfflineStateKind.READY}?.routeKey
        storage.execute {
            val result=runCatching {
                val updated=writer.commit(id,b,localOnly)
                readyKey?.let(store::markOfflineReady)
                store.save(updated)
                updated
            }
            ui.post {
                if(disposed)return@post
                if(saving===b)saving=null
                result.onSuccess { updated ->
                    if(session==id && data.plan===b.plan && current===b.route){
                        data=data.atLibraryRevision(requireNotNull(updated.plan.portable)).copy(dirty=false)
                        routeSaved=true
                    }
                    refreshMyBooks()
                    if(!localOnly && pairedDesktop!=null){
                        ui.removeCallbacks(syncPushDebounce)
                        ui.postDelayed(syncPushDebounce,650L)
                    }
                }.onFailure {
                    if(session==id)message="保存未完成，请检查存储空间或路线版本"
                    record("路线保存未完成")
                }
            }
        }
    }
    fun preserveDraft(then:()->Unit){
        val b=data
        storage.execute {
            val ok=runCatching { store.activate(b,b) }.isSuccess
            ui.post { if(!disposed && data===b) { if(ok)then() else message="无法保存当前副本" } }
        }
    }
    fun previewLibraryRide(row:MeridianDb.RideRow){
        storage.execute {
            val line=runCatching{store.rideForMap(row.id)}.getOrNull()
            ui.post { if(!disposed && line!=null){previewingRide=line;navigate(AppTab.MAP)} }
        }
    }
    private fun loadRow(row:MeridianDb.BookRow):Board {
        val raw=requireNotNull(store.readBookBytes(row.filePath))
        return assignLibraryIdentity(Portable.read(raw.inputStream()),row.documentId).copy(isolated=!row.canSync())
    }
    fun exportLibraryRow(row:MeridianDb.BookRow){
        val token=++openId
        storage.execute {
            val result=runCatching {
                if(row.filePath.endsWith(".relay"))row.readRelay() else listOf(loadRow(row))
            }
            ui.post { if(!disposed && token==openId)result.onSuccess {
                exportBoard=it.first()
                exportGroup=if(row.filePath.endsWith(".relay"))it else emptyList()
                relay=null;sharing=true
            }.onFailure { message="暂时无法读取路线" } }
        }
    }
    fun openLibraryRow(row:MeridianDb.BookRow,prepareOffline:Boolean=false){
        if(row.filePath.endsWith(".relay")){exportLibraryRow(row);return}
        val token=++openId
        val started=SystemClock.elapsedRealtime()
        val before=data
        invalidate()
        storage.execute {
            val result=runCatching {
                val next=loadRow(row)
                if(disposed || token!=openId)throw CancellationException()
                val currentRow=store.findBook(row.documentId)
                if(currentRow?.manifestSha256!=row.manifestSha256 || currentRow.deleted!=0)throw BookChanged()
                store.activate(before,next)
                store.markBookOpened(row)
                next
            }
            ui.post {
                if(disposed || token!=openId)return@post
                result.onSuccess {
                    showLoaded(it)
                    if(prepareOffline){prepareCurrentOffline();showOfflineDetails=true}
                    Log.i(TAG,"libraryOpen elapsedMs="+(SystemClock.elapsedRealtime()-started)+" started="+started)
                }.onFailure { message="路线无法读取，已保留当前规划" }
            }
        }
    }
    private fun showLoaded(b:Board){
        strategyHistory.clear()
        ui.removeCallbacks(saveLater)
        session++;history.clear();redoStack.clear();canUndo=false;canRedo=false
        data=b;mapEditing=false;routeSaved=true;profileCursor=null
        places=emptyMap();lastNamed=null;previewingRide=null;focusRequest++
        refreshMap();refreshMyBooks();navigate(AppTab.MAP)
        prewarmRouteTilesIfWifi(b.route?.nodes ?: b.plan.points)
        if(!b.isolated)enrich()
    }
    val library=RoadLibrary(
        context=app,
        allowed={ canTransfer && !disposed },
        relayAllowed={ initialized && !disposed && !opening && !flight() && !policy.strict && !privateMode && !data.isolated },
        relayProvider={
            val desktop=pairedDesktop
            val ep=syncLink.activeEndpoint
            if(desktop!=null && desktop.authToken.isNotBlank() && ep!=null && (linkState is LinkState.Online || linkState is LinkState.Syncing)){
                TileRelaySource(ep.first, ep.second, desktop.authToken, desktop.certSha256)
            } else null
        }
    )
    var mapTilt=0.0
    var progressLine by mutableStateOf<Track?>(null);private set
    var betterRouteLabel by mutableStateOf<String?>(null);private set
    var routeStartedAt=0L;private set
    var routeStage by mutableStateOf("");private set
    var showOfflineDetails by mutableStateOf(false)
    var routeIssue by mutableStateOf("");private set
    private val strategyHistory=StrategyHistory()
    private var pendingPlan:Plan?=null
    private var lastGood:Board?=null
    var offlineState by mutableStateOf(OfflineRouteState());private set
    val offlinePreparer:OfflinePreparer by lazy {
        OfflinePreparer(
            context=app,
            library=library,
            loadBaseStyleText={ name -> app.assets.open("styles/$name.json").bufferedReader().use { it.readText() } },
            onStateChanged={ st -> if(!disposed) {
                if(st!=offlineState && st.kind==OfflineStateKind.READY)storage.execute { store.markOfflineReady(st.routeKey);refreshMyBooks() }
                offlineState=st
                if(missing.isNotEmpty() && st.reason.isNotEmpty()){
                    routeIssue=st.reason
                    if(current==null)lastGood?.let{ data=it;refreshMap() }
                }
            } }
        )
    }
    private var notifiedOfflineMapFallback=false
    private var lastNamed:List<Pair<Double,Double>>?=null
    var amapHealth by mutableStateOf(AmapHealth());private set
    var missing by mutableStateOf(listOf<String>());private set
    var incoming by mutableStateOf<Board?>(null);private set
    var opening by mutableStateOf(false);private set
    var importNotice by mutableStateOf("");private set
    var copies by mutableStateOf(listOf<File>());private set
    var showCopies by mutableStateOf(false)
    @Volatile private var openId=0
    @Volatile private var incomingRaw:ByteArray?=null
    @Volatile private var customTileUrlRef=""
    @Volatile private var heatmapTileUrlRef=""
    val mapClient=OkHttpClient.Builder()
        .addInterceptor(OfflineMapBudget)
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
        ::covered,{effective},{!networkPause && available()},installed=library.store::installed,
        concurrentRoutes=Runtime.getRuntime().let { it.availableProcessors() >= 6 && it.maxMemory() >= 384L*1024*1024 },
        overlapOnline=true,profileIds=SavedProfileIds(app))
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
    var pairedDesktop by mutableStateOf<PairedDesktop?>(null);private set
    var linkState by mutableStateOf<LinkState>(LinkState.Unpaired);private set
    var syncBusy by mutableStateOf(false);private set
    var syncNotice by mutableStateOf("");private set
    var myBooks by mutableStateOf<List<MeridianDb.BookRow>>(emptyList());private set
    var rides by mutableStateOf<List<MeridianDb.RideRow>>(emptyList());private set
    internal val strava = StravaModel(app)
    internal var stravaOffer by mutableStateOf<Pair<String, String>?>(null)
    internal fun receiveStravaOffer() {
        val offer = stravaOffer ?: return
        stravaOffer = null
        val desktop = pairedDesktop?.takeIf { it.deviceId == offer.first && it.authToken.isNotBlank() }
        if (desktop == null) { message = "请先连接已配对电脑"; return }
        navigate(AppTab.SETTINGS)
        strava.receive(LanDirectTransport(desktop) { syncLink.activeEndpoint }, offer.second)
    }
    var showSyncSheet by mutableStateOf(false)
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
                    val wasOnline=linkState is LinkState.Online || linkState is LinkState.Syncing
                    linkState=st
                    if(!wasOnline && st is LinkState.Online){
                        if(!syncBusy){
                            ui.removeCallbacks(syncPushDebounce)
                            ui.postDelayed(syncPushDebounce,350L)
                        }
                        syncPendingRidesNow()
                        resumeOffline()
                    }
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
            onStravaApp={ id, key ->
                if (!disposed && pairedDesktop?.deviceId == id) {
                    val offer = id to key
                    stravaOffer = offer
                    ui.postDelayed({ if (stravaOffer == offer) stravaOffer = null }, 90_000L)
                }
            },
            onHandoff={ ev -> if(!disposed) receiveHandoff(ev) },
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
    private var privateSolve by mutableStateOf(false)
    private var waiting=false
    private var searchId=0L
    private var autoFetchedEpoch=-1L
    private val privateLine by derivedStateOf { current?.let{ policy.privateAt(it.nodes) }==true }
    val privateMode get()=privateSolve || policy.privateAt(data.plan.points+listOfNotNull(center)) || privateLine
    val readOnly get()=data.editBlock
    val canEdit get()=readOnly==null
    fun beginMapEdit():Boolean {
        readOnly?.let { message=it; return false }
        if(working){message="正在规划，请稍后再修改";return false}
        mapEditing=true
        immersiveMap=false
        return true
    }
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
        val allow=allowOnlineMap(network, initialized, networkPause, policy.strict, policy.zones)
        if(allow) notifiedOfflineMapFallback=false
        canWarm=initialized && canDownload
        canTransfer=canWarm
        if(!canTransfer && !library.canRelay())library.stopDownloads()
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
    private var onWifi=false
    private fun updateConnection(){
        if(disposed)return
        val was=network
        network=available()
        if(!network){amapLive=false;web.stop()}
        refreshMap()
        val nextWifi=isUnmeteredNetwork()
        if(initialized && (nextWifi!=onWifi || network!=was)) {
            resumeOffline()
        }
        onWifi=nextWifi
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
            val booksList=runCatching { store.listBooks() }.getOrDefault(emptyList())
            ui.post{ if(!disposed){myBooks=booksList;refreshRides(resumeUploads = true)} }
            val draft=runCatching { store.read() }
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
                    Log.i(TAG,"startup location=cached")
                }
                initialized=true
                val saved=draft.getOrNull()
                val droppedDemo=saved!=null && saved.plan.isBuiltInDemo()
                data=if(saved!=null && !droppedDemo) saved else Board(Plan(emptyList()))
                routeSaved=!data.dirty && current!=null && myBooks.any{it.manifestSha256==data.plan.portable?.manifestHash}
                if(droppedDemo){
                    snapshot()
                    Log.i(TAG,"dropped built-in demo draft on startup")
                }
                focusRequest++
                refreshMap()
                if(problem)message="无法读取已保存的 Key，请重新设置"
                if(draft.isFailure)message="无法恢复上次规划，请新建路线"
                Log.i(TAG,"draft restored="+(current!=null)+" pins="+data.plan.pins.size)
                if(current!=null && !opening && !data.isolated)enrich()
                locateStartupIfNeeded(isLaunch=true)
                storage.execute {
                    runCatching { rideInbox.pruneOldSyncedRawFiles() }
                    if(runCatching{store.backfillBookSummaries()}.getOrDefault(false))refreshMyBooks()
                }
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
                resumeOffline()
                if(!installed)message="本地路网校验失败"
                if(!opening && !data.isolated && !working && installed){
                    if(current==null && draft.isSuccess && data.plan.pins.size>=2)compute(data.plan,false)
                    else if(canWarm && !covered(data.plan.points)){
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
                Log.i(TAG,"startup location=default reason=skip")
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
                    Log.i(TAG,"startup location=resolved")
                }else if(isLaunch){
                    Log.i(TAG,"startup location=default reason=fallback")
                }
                if(isLaunch)startupLocationReady=true
            }
        }
    }
    private fun alive(v:Long)=v==epoch&&!disposed
    private fun after(v:Long,action:()->Unit){ui.post{if(alive(v))action()}}
    private fun snapshot(changed:Boolean=true){
        if(changed && !data.dirty)data=data.copy(dirty=true)
        val b=data
        if(!disposed)storage.execute{
            runCatching{store.save(b)}.onFailure { ui.post {message="当前规划自动保存失败，请先导出"} }
        }
        if(changed && !disposed){
            routeSaved=false
            ui.removeCallbacks(saveLater)
            if(!mapEditing && b.route!=null && b.plan.portable==null && !b.recording)ui.postDelayed(saveLater,350L)
        }
    }
    private var foreground=false
    fun onSyncForeground(){ foreground=true;syncLink.onForeground() }
    fun onSyncBackground(){ foreground=false;syncLink.onBackground() }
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
                    message="已连接 ${p.name.trim().ifBlank { "电脑" }}"
                    syncNow()
                }.onFailure { e ->
                    Log.w(TAG, "sync pairing failed: ${e.javaClass.simpleName} ${e.message}")
                    syncNotice="无法连接电脑，请确认两台设备已连接同一无线网络"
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
        incomingHandoff=null
        ui.removeCallbacks(syncPushDebounce)
        stopSyncRuntime()
        pairedDesktop=null
        syncNotice=""
        storage.execute { prefs.writePairedDesktop(null) }
    }
    private var syncAgain=false
    fun syncNow(){
        val desktop=pairedDesktop ?: return
        if(desktop.authToken.isBlank() || linkState is LinkState.NeedsRepair) return
        if(syncBusy){syncAgain=true;return}
        syncAgain=false
        syncBusy=true; syncNotice=""
        syncLink.notifySyncStart()
        stages.submit {
            val res=runCatching {
                val transport=LanDirectTransport(desktop) { syncLink.activeEndpoint }
                val engine=SyncEngine(transport)
                engine.reconcile(LibrarySync(store))
            }
            ui.post {
                if(disposed)return@post
                syncBusy=false
                syncLink.notifySyncEnd()
                if(pairedDesktop?.authToken!=desktop.authToken)return@post
                if(syncAgain){syncAgain=false;ui.postDelayed(syncPushDebounce,600L)}
                res.onSuccess { r ->
                    val updated=(pairedDesktop ?:return@post).copy(lastSyncMs=System.currentTimeMillis())
                    record("同步完成 · 下载 "+r.pulled+" · 上传 "+r.pushed)
                    pairedDesktop=updated
                    storage.execute { prefs.writePairedDesktop(updated) }
                    refreshMyBooks()
                    if(r.conflicts>0) message="同步完成，已保留 ${r.conflicts} 个冲突版本"
                    else if(r.pulled>0 || r.pushed>0) message="同步完成 · 下载 ${r.pulled} · 上传 ${r.pushed}"
                }.onFailure { e ->
                    Log.w(TAG, "sync reconcile failed: ${e.javaClass.simpleName}")
                    if(e is BookChanged)ui.postDelayed(syncPushDebounce,650L)
                    if(e is SyncUnauthorizedException){
                        pairedDesktop=desktop.copy(authToken="")
                        storage.execute { prefs.writePairedDesktop(null) }
                    }
                }
            }
        }
    }
    private val inbox=HandoffInbox()
    var receiptIssue by mutableStateOf("");private set
    var receivedRow by mutableStateOf<MeridianDb.BookRow?>(null);private set
    fun retryReceipt(){ incomingHandoff?.let { receiveHandoff(it,true) } }
    private fun receiveHandoff(ev:SyncHandoffEvent,retry:Boolean=false){
        val desktop=pairedDesktop ?: return
        if(!retry && !inbox.begin(ev,prefs.readOrCreateDeviceId()))return
        val present=foreground && (retry || incomingHandoff==null)
        if(present){
            showSyncSheet=false
            incomingHandoff=ev
            receiptIssue=""
            receivedRow=null
        }
        stages.submit {
            val transport=LanDirectTransport(desktop) { syncLink.activeEndpoint }
            val active={ !disposed && pairedDesktop?.authToken==desktop.authToken }
            val saved=runCatching { store.receiveHandoff(ev,transport,active) }
            if(!active())return@submit
            ui.post {
                if(!active())return@post
                refreshMyBooks()
                if(incomingHandoff==ev){
                    receivedRow=saved.getOrNull()
                    if(saved.isFailure)receiptIssue="路线保存失败，请检查连接和存储空间"
                }
            }
            if(saved.isSuccess && ev.transferId.isNotBlank()){
                runCatching { transport.received(ev.transferId,ev.sections.map { it.manifestSha256 }.ifEmpty { listOf(ev.manifestSha256) }) }.onFailure {
                    ui.post { if(active() && incomingHandoff==ev)receiptIssue="未能通知电脑已接收路线" }
                }
            }
        }
    }
    fun acceptHandoff(){
        val row=receivedRow ?: return
        if(working || editing || freehandMode || opening){message="请先完成当前操作";return}
        incomingHandoff=null
        openLibraryRow(row)
    }
    fun shareHandoff(){
        val row=receivedRow ?: return
        incomingHandoff=null
        exportLibraryRow(row)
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
        defaultBasemap=id;basemap=id;prefs.basemapId=id;mapStyleRevision++
    }
    fun updateCustomTileUrl(url:String){
        val trimmed=url.trim()
        require(trimmed.isEmpty() || MapStyles.isValidHttpsXyzUrl(trimmed)){"请输入有效的安全地图地址"}
        customTileUrl=trimmed;customTileUrlRef=trimmed;prefs.customTileUrl=trimmed;mapStyleRevision++
    }
    fun updateHeatmapTileUrl(url:String){
        val trimmed=url.trim()
        require(trimmed.isEmpty() || MapStyles.isValidHttpsXyzUrl(trimmed)){"请输入有效的安全热图地址"}
        heatmapTileUrl=trimmed;heatmapTileUrlRef=trimmed;prefs.heatmapTileUrl=trimmed;mapStyleRevision++
    }
    fun updateShowAlternatives(value:Boolean){
        if(showAlternatives==value)return
        showAlternatives=value;prefs.showAlternatives=value;mapStyleRevision++
    }
    fun updateShowContours(value:Boolean){
        defaultContours=value
        showContours=value;prefs.showContours=value;mapStyleRevision++
    }
    fun updateShowHeatmap(value:Boolean){
        if(showHeatmap==value)return
        showHeatmap=value;prefs.showHeatmap=value;mapStyleRevision++
    }
    fun currentMapStyleOptions(useWithin:Boolean=false, inChinaRegion:Boolean=true)=MapStyleOptions(
        hillshade=hillshade,basemap=basemap,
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
        strategyHistory.clear()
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
                if(ok && !data.isolated && data.plan.portable==null && !data.recording && data.plan.pins.size>=2 && (needsRestart || current==null || current?.source!=Provider.LOCAL && (privateMode||policy.strict))) compute(data.plan,false)
                else {resumeOffline();enrich()}
            }
        }
    }
    fun cancelSearch(){
        searchId++;searchJob?.cancel(true);searching=false;showSearch=false;results=emptyList()
    }
    private fun invalidate(keepWarm:Boolean=false){
        epoch++;engine.cancel()
        progressLine=null;betterRouteLabel=null
        if(!keepWarm)canWarm=false
        offlinePreparer.reset()
        routeIssue="";routeStage="";pendingPlan=null;lastGood=null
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
            task(id).also {
                val elapsed=SystemClock.elapsedRealtime()-t
                Log.i(TAG,"$label id=$id elapsedMs="+elapsed)
                if(label=="route")after(version){record("路线计算完成 · $elapsed ms")}
            }
        }) { id,result->
            after(version){
                if(!engine.valid(id))return@after
                working=false;routeStage=""
                if(label=="route")progressLine=null
                result.onSuccess(accept).onFailure {e->
                    if(label=="preview")preview=null
                    Log.w(TAG,"$label failed type="+e.javaClass.simpleName)
                    if(e is MissingSegmentException && label=="route"){
                        missing=e.requiredTiles
                        if(autoFetchedEpoch!=version){
                            autoFetchedEpoch=version
                            message=null
                            resumeOffline()
                        } else routeFailed("仍有沿途路网缺失，请检查离线数据")
                        return@onFailure
                    }
                    val reason=if(e is MissingSegmentException)"改道附近缺少离线路网"
                        else if(e is IllegalStateException || e is IllegalArgumentException)
                            e.message?.takeIf{it.length<100 && it.any { c->c.code in 0x3400..0x9fff }}?:"未找到匹配道路，请移动路点"
                        else "更新路线未完成，请稍后重试"
                    when(label){
                        "route" -> routeFailed(reason)
                        "preview" -> routeIssue=reason
                        else -> message=reason
                    }
                }
            }
        }
    }
    private fun routeFailed(reason:String){
        routeIssue=reason
        val previous=lastGood
        if(previous?.route!=null){
            data=previous
            privateSolve=false
            refreshMap()
            message="$reason · 已保留原路线"
        }else snapshot()
    }
    private fun localWithNogos(id:Long):LocalSolveWithNogos={s,p,nogos->
        engine.guard(id)
        val line=library.store.withRoads {engine.solve(id,s,null,p,nogos)}
        library.store.touch(requiredTiles(p))
        require(match(line.nodes,p).all{it.error<180}){"请将路点移近可骑道路"}
        line
    }
    private fun compute(plan:Plan,saveUndo:Boolean=true,keepOld:Boolean=false,fit:Boolean=true,afterDownload:Boolean=false){
        val before=data
        val valid=if(before.route!=null)before else lastGood
        val partial=valid!=null && valid.plan.pins!=plan.pins && plan.pins.size>=2 &&
            valid.plan.avoid==plan.avoid && valid.plan.portable?.documentId==plan.portable?.documentId &&
            (plan.portable!=null || valid.route?.verifiedStopIndices(valid.plan)!=null)
        val isolated=before.isolated && plan.pins.isNotEmpty() && plan!==Plan.demo
        val hidden=policy.privateAt(plan.points)
        invalidate(!isolated && !hidden && !policy.strict)
        focusedRisk=null
        privateSolve=hidden
        if(saveUndo)remember()
        if(plan.pins.size>=2){
            pendingPlan=plan
            lastGood=valid
        }
        if(!keepOld && !partial){
            data=Board(plan,isolated=isolated)
            if(valid==null || plan.pins.size<2)snapshot()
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
        routeStartedAt=SystemClock.elapsedRealtime()
        if(afterDownload)autoFetchedEpoch=version
        run("route",{ id->
            val solved=if(partial)requireNotNull(valid).editLegs(plan){ leg ->
                coordinator.routeWithNogos(leg,localWithNogos(id),onlyRequested=true) {
                    alive(version)&&engine.valid(id)
                }.primary.line
            } else coordinator.routeWithNogos(plan,localWithNogos(id),onLeg={index,count ->
                after(version){ if(engine.valid(id))routeStage="正在规划第 $index/$count 段" }
            },onlyRequested=true,onPrefix={_,line->
                after(version){
                    if(engine.valid(id) && working){
                        if(progressLine==null)Log.i(TAG,"firstLegReady elapsedMs="+(SystemClock.elapsedRealtime()-routeStartedAt))
                        progressLine=line
                    }
                }
            }){alive(version)&&engine.valid(id)}
            val best=solved.primary
            solved to (match(best.line.nodes,best.plan.visible.map{it.point}).maxOfOrNull{it.error} ?:0.0)
        }){ (result,snapMax)->
            val c=result.primary
            pendingPlan=null;lastGood=null
            val prior=if(keepOld && !partial)before.route?.let{Choice(before.plan,it)} else null
            data=Board(c.plan,c.line,prior ?: result.alternate,isolated=isolated)
            strategyHistory.remember(data,policy,result.ranked,provisional=result.needsCompletion)
            network=available()
            refreshMap()
            failure=result.fallback
            if(plan.pins.size>c.plan.pins.size)message="已移除原路折返点"
            else if(snapMax>=1000.0)message="接道偏移 %.1f km，建议重新选点".format(snapMax/1000.0)
            else if(snapMax>=250.0)message="接道偏移 %.0f m，请核对起终点".format(snapMax)
            if(fit)focusRequest++
            Log.i(TAG,"ready source="+c.line.source+" mode="+plan.strategyLabel()+" fallback="+failure+" points="+c.line.nodes.size+" bends="+c.plan.pins.count{it.shape})
            snapshot()
            enrich()
            prewarmRouteTilesIfWifi(c.line.nodes)
            if(result.needsCompletion)compareInBackground(version,c,result.finishOnline)
            else if(prior==null && plan.pins==Plan.demo.pins && tilesReady && c.line.source==Provider.LOCAL){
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
    private fun compareInBackground(version:Long,active:Choice,online:((()->Boolean)->ResultLine?)?=null){
        val originalPolicy=policy
        if(active.line.source!=Provider.LOCAL && online==null)return
        engine.submit(delay=240,job={id->
            val valid={alive(version)&&engine.valid(id)}
            if(online!=null)online(valid) else coordinator.completeLocally(active.plan,localWithNogos(id),valid)
        }){id,result->
            after(version){
                if(!engine.valid(id)||current!==active.line||editing||policy!=originalPolicy)return@after
                val full=result.getOrNull() ?: return@after
                val better=strategyHistory.complete(data,policy,full)
                Log.i(TAG,"comparison source="+active.line.source+" elapsedMs="+(SystemClock.elapsedRealtime()-routeStartedAt)+
                    " ranked="+full.ranked.mapValues{(_,v)->v.km+"/"+v.ascent}+" improved="+(better!=null))
                if(better!=null){
                    data=data.copy(other=better)
                    betterRouteLabel=strategyHistory.improvement(active.line,better.line,active.plan.mode)
                }
            }
        }
    }
    fun retry(){
        if(!canEdit || working || editing)return
        if(missing.isNotEmpty() && (pendingPlan!=null || current==null)){
            if(meteredNetwork && canDownload && !library.canRelay())showOfflineDetails=true
            else resumeOffline(manual=true)
            return
        }
        coordinator.clearLocalCache()
        strategyHistory.clear()
        compute(pendingPlan?:data.plan,false,keepOld=current!=null)
    }
    private fun switchStrategy(target:Plan){
        strategyHistory.remember(data,policy,replace=false)
        val restored=strategyHistory.recall(data,target,policy)
        if(restored==null){
            compute(target,saveUndo=false,keepOld=current!=null,fit=false)
            return
        }
        invalidate()
        data=restored
        refreshMap()
        snapshot()
        resumeOffline()
        if(strategyHistory.incomplete(target))restored.route?.let {
            routeStartedAt=SystemClock.elapsedRealtime()
            compareInBackground(epoch,Choice(target,it))
        }
        Log.i(TAG,"strategy restored from session")
    }
    fun reset(){
        session++
        strategyHistory.clear()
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
            switchStrategy(data.plan.copy(mode=mode, legModes=null))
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
        val plan=data.plan
        data=data.copy(plan=plan.copy(cues=next,portable=plan.portable?.copy(cues=plan.portable.cues.filterNot{it.id==id})))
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
        resumeOffline()
    }
    private fun isUnmeteredNetwork():Boolean {
        if(flight()) return false
        val net=cm.activeNetwork ?: return false
        val caps=cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
            !cm.isActiveNetworkMetered
    }
    private fun protectedTilesForEviction(currentPoints:List<Place>):Set<String> {
        val out=LinkedHashSet<String>()
        runCatching { out.addAll(requiredTiles(currentPoints)) }
        for(row in myBooks.take(3)) out.addAll(row.tileNames.orEmpty().split(',').filter { validTileName(it) })
        return out
    }
    private fun protectedRouteKeys():Set<String> {
        val out=LinkedHashSet<String>()
        myBooks.take(3).mapNotNullTo(out){it.offlineKey?.takeIf(String::isNotBlank)}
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
        val protected=protectedTilesForEviction(current?.nodes ?: data.plan.points)
        val protectedKeys=protectedRouteKeys()
        offlinePreparer.clearAllRegions(protectedKeys)
        library.clearCache(protected)
        storage.execute {store.resetOfflineReady();refreshMyBooks()}
        offlineState=OfflineRouteState(OfflineStateKind.IDLE)
    }
    fun onHostTrimBackground(){
        if(initialized)offlinePreparer.onBackground()
        if(offlineState.kind!=OfflineStateKind.PREPARING)
            stages.submit { runCatching { mapClient.connectionPool.evictAll() } }
    }
    val meteredNetwork get()=network && !isUnmeteredNetwork()
    val downloadRestriction get()=when{
        policy.strict -> "严格离线模式已开启"
        privateMode || pendingPlan?.let { policy.privateAt(it.points) }==true -> "涉及隐私区，仅使用本机数据"
        data.isolated -> "导入路线仅限本机，可在设置允许联网"
        opening -> "正在打开路线"
        else -> ""
    }
    fun pauseOffline()=offlinePreparer.pause()
    fun prepareCurrentOffline(metered:Boolean=false)=resumeOffline(true,metered)
    private fun resumeOffline(manual:Boolean=false,metered:Boolean=false){
        if(disposed || !initialized || editing || working)return
        val route=pendingPlan?:data.plan
        val needsRoads=missing.isNotEmpty()
        val nodes=if(needsRoads)route.points else current?.nodes?:data.plan.points
        prewarmRouteTilesIfWifi(nodes,manual,metered,if(needsRoads)route else null)
    }
    private fun prewarmRouteTilesIfWifi(points:List<Place>,manual:Boolean=false,metered:Boolean=false,route:Plan?=null){
        if(points.size<2 || disposed || !initialized || editing || working)return
        if(!tilesReady){
            if(manual)message="正在检查本地路网"
            return
        }
        val limit=downloadRestriction
        val version=epoch
        val needed=if(route==null)emptyList() else missing
        offlinePreparer.prepareRoute(
            nodes=points,
            protectedTiles=protectedTilesForEviction(points),
            protectedRouteKeys=protectedRouteKeys(),
            unmeteredWifi=isUnmeteredNetwork(),
            allowDownload=limit.isEmpty() && canDownload,
            allowRelay=limit.isEmpty() && library.canRelay(),
            automatic=autoPrewarmWifi, manual=manual, metered=metered, restriction=limit,
            missing=needed,
            resumeRouting=if(route==null)null else {{
                if(alive(version) && missing==needed){
                    missing=emptyList()
                    compute(route,false,keepOld=current!=null,fit=false,afterDownload=true)
                }
            }}
        )
    }
    fun clearLegBendsAt(point:Place){
        if(!canEdit || editing)return
        val line=current ?: return
        val next=data.plan.clearLegBendsAt(line, point)
        if(next!=data.plan) compute(next, saveUndo=true, fit=false)
    }
    fun onHostResume(){
        relay?.takeIf { it.awaitingReturn }?.let {
            relay=it.returned()
            sharing=true
        }
        if(initialized){
            offlinePreparer.onForeground()
            updateConnection()
            if(offlineState.kind==OfflineStateKind.NEEDS_WIFI || offlineState.kind==OfflineStateKind.INTERRUPTED)resumeOffline()
            if(onlineMap) mapStyleRevision++
        }
    }
    fun onHostPause(){}
    fun legStrategy(legIndex:Int, mode:Strategy) {
        if(!canEdit || editing) return
        val next=data.plan.withLegMode(legIndex, mode)
        if(next!=data.plan) switchStrategy(next)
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
        if(!beginMapEdit()){pending=null;return}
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
                    line.pinHits(plan).indexOfFirst{it.along>pos}.let{if(it<0)pins.lastIndex else it.coerceIn(1,pins.lastIndex)}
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
        if(!beginMapEdit())return
        val oldPlan=data.plan
        val pins=oldPlan.pins.toMutableList()
        if(i !in pins.indices)return
        val wasShape=pins[i].shape
        val visibleBefore=pins.subList(0,i).count { !it.shape }
        if(promote)pins[i]=pins[i].copy(shape=false) else pins.removeAt(i)
        while(pins.firstOrNull()?.shape==true)pins.removeAt(0)
        while(pins.lastOrNull()?.shape==true)pins.removeAt(pins.lastIndex)
        if(oldPlan.portable!=null && pins.count { !it.shape }<2){message="请至少保留起点和终点";return}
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
        resumeOffline()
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
        if(current==null && data.plan.pins.size>=2)retry() else { resumeOffline();enrich() }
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
        if(current==null && data.plan.pins.size>=2)retry() else { resumeOffline();enrich() }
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
        if(editing || !beginMapEdit())return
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
        center=point;working=true;message=null;missing=emptyList();routeIssue="";refreshMap()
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
                preview=track;targetPlan=plan2;routeIssue=""
                Log.i(TAG,"preview ready "+track.km+" km")
            }else working=waiting
        }
    }
    fun cancel(){
        invalidate()
        refreshMap()
        resumeOffline()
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
        val raw=app.contentResolver.openInputStream(uri)?.use { PortableArchive.readLimited(it) } ?:error("文件读取失败")
        Portable.read(raw.inputStream()).also { incomingRaw=raw } to ""
    }
    fun refreshRides(resumeUploads: Boolean = false){
        storage.execute {
            val list=runCatching { store.listActiveRides() }.getOrDefault(emptyList())
            ui.post {
                if (!disposed) {
                    rides = list
                    if (resumeUploads) strava.sync(list, UploadMode.RESUME)
                }
            }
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
            val added = mutableListOf<MeridianDb.RideRow>()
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
                        added += out.row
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
                        strava.sync(added, UploadMode.AUTO)
                        message=formatRideToastSummary(importedCount, importedDistM)
                        navigate(AppTab.RECORDS)
                        if(linkState is LinkState.Online) syncPendingRidesNow()
                    }
                    dupCount>0 && routeFallbackUri==null && gpxRouteFallbackUri==null -> {
                        message="已导入该骑行记录"
                        navigate(AppTab.RECORDS)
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
        gpx.toBoard(data.plan.mode) to gpx.notice
    }
    fun openCopy(copy:File){
        if(copy !in copies)return
        readBook{DraftCodec.decode(copy.readBytes()) to ""}
    }
    private fun readBook(load:()->Pair<Board,String>){
        if(committing)return
        val token=++openId
        invalidate()
        opening=true;incoming=null;importNotice=""
        showCopies=false;showPins=false;about=false;sharing=false;library.visible=false
        refreshMap()
        storage.execute{
            incomingRaw=null
            val result=runCatching(load)
            ui.post{
                if(!disposed && token==openId){
                    result.onSuccess { (board,notice) ->
                        incoming=board
                        importNotice=notice
                        Log.i(TAG,"book verified pins="+board.plan.pins.size+" points="+board.route?.nodes?.size+" bends="+board.plan.pins.count{p->p.shape}+" alternatives="+listOfNotNull(board.other,board.amap).size)
                    }.onFailure {
                        importNotice=if(it is IllegalArgumentException && it.message?.contains(Regex("[一-龥]"))==true)
                            it.message!!.take(90) else "路线无法读取，原规划已保留"
                    }
                }
            }
        }
    }
    var committing by mutableStateOf(false);private set
    fun dismissBook(){
        if(committing)return
        openId++;incomingRaw=null;opening=false;incoming=null;importNotice="";refreshMap()
    }
    fun acceptBook(){
        if(committing)return
        val next=incoming?.copy(isolated=true)?:return
        val before=data
        val raw=incomingRaw
        committing=true
        storage.execute{
            val ok=runCatching {
                val meta=next.plan.portable
                var active=next
                if(raw!=null && meta!=null && next.route!=null){
                    val existing=store.findBook(meta.documentId)
                    val key=if(existing==null || existing.syncState=="isolated" && existing.manifestSha256==meta.manifestHash)
                        meta.documentId else "import_"+meta.manifestHash
                    active=assignLibraryIdentity(next,key)
                    val prior=if(key==meta.documentId)existing else store.findBook(key)
                    require(prior==null || prior.syncState=="isolated" && prior.manifestSha256==meta.manifestHash)
                    store.upsertBook(key,next.plan.title,meta.revision,meta.manifestHash,meta.parentManifestSha256,
                        next.route.meters,next.plan.visible.size,raw,"isolated",board=active,expected=bookSnapshot(prior))
                }
                store.activate(before,active)
                active
            }.getOrNull()
            ui.post{
                if(!disposed){
                    committing=false
                    if(ok!=null){
                        dismissBook();showLoaded(ok)
                        routeSaved=raw!=null
                        if(!routeSaved && next.plan.portable==null && !next.recording)saveCurrentRoute()
                        Log.i(TAG,"book opened local=true mode="+data.plan.mode+" elev="+current?.complete)
                    }else{
                        incoming=null;importNotice="保存空间不足或写入失败，当前规划未改变"
                    }
                }
            }
        }
    }
    fun enableBookNetwork(){
        if(readOnly!=null)return
        data=data.copy(isolated=false)
        strategyHistory.clear()
        refreshMap();snapshot();resumeOffline()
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
        if(plan.portable==null && allow() && key.isNotEmpty() && line.source!=Provider.AMAP){
            extra=stages.submit {
                try{
                    val r=provider.review(plan,line){allow() && effective.allows(it)}?:return@submit
                    if(!allow())return@submit
                    after(v){
                        if(data.route!==line || !allow())return@after
                        review=r.summary
                        amapLive=r.candidate!=null || r.same+r.avoided>0
                        if(r.candidate!=null){
                            data=data.copy(amap=Choice(data.plan,r.candidate))
                            snapshot(false)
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
        syncLink.close()
        strava.close()
        invalidate()
        app.contentResolver.unregisterContentObserver(flightObserver)
        cm.unregisterNetworkCallback(listener)
        ui.removeCallbacksAndMessages(null)
        library.close()
        mapClient.dispatcher.cancelAll();engine.close();stages.shutdownNow()
        storage.execute {store.close()};storage.shutdown()
    }
}
