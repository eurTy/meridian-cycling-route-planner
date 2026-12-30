package cn.meridian.pocket

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.Executors

internal enum class StravaRouteAuthState { NOT_CONFIGURED, NEEDS_AUTHORIZE, READY }

internal fun stravaActivityUris(activityId: Long): List<String> = listOf(
    "strava://activities/$activityId",
    "$STRAVA_URL/activities/$activityId"
)

internal fun openStravaActivityInApp(context: Context, activityId: Long) {
    for (url in stravaActivityUris(activityId)) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            .setPackage(ExportCatalog.STRAVA_PACKAGE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(intent) }.isSuccess) return
    }
    val launch = context.packageManager.getLaunchIntentForPackage(ExportCatalog.STRAVA_PACKAGE)
        ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (launch != null && runCatching { context.startActivity(launch) }.isSuccess) return
    Toast.makeText(context, ExportCatalog.STRAVA_NOT_INSTALLED_TOAST, Toast.LENGTH_LONG).show()
}

internal fun openInStravaOrBrowser(context: Context, url: String) {
    val uri = Uri.parse(url)
    val appIntent = Intent(Intent.ACTION_VIEW, uri)
        .setPackage("com.strava")
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (appIntent.resolveActivity(context.packageManager) != null) {
        try {
            context.startActivity(appIntent)
            return
        } catch (_: ActivityNotFoundException) {}
    }
    val browserIntent = Intent(Intent.ACTION_VIEW, uri).apply {
        addCategory(Intent.CATEGORY_BROWSABLE)
        selector = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    try {
        context.startActivity(browserIntent)
    } catch (_: ActivityNotFoundException) {
        context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

internal class StravaModel(private val app: Application) {
    private val auth = StravaAuth(LocalStravaVault(app))
    private val uploads by lazy { localUploads(app, auth) }
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var jobs = 0
    var configured by mutableStateOf(false); private set
    var connected by mutableStateOf(false); private set
    var canUpload by mutableStateOf(false); private set
    var automatic by mutableStateOf(false); private set
    var busy by mutableStateOf(false); private set
    var notice by mutableStateOf(""); private set
    var status by mutableStateOf<Map<String, UploadEntry>>(emptyMap()); private set

    private fun refresh() {
        val account = auth.current()
        val grant = account?.grant
        val results = grant?.let { uploads.snapshot(it.athlete) }.orEmpty()
        main.post {
            configured = account != null
            connected = grant != null
            canUpload = grant?.scopes?.contains("activity:write") == true
            automatic = grant?.automatic == true
            status = results
        }
    }
    private fun perform(action: () -> Unit) {
        if (io.isShutdown) return
        jobs++
        busy = true
        notice = ""
        io.execute {
            val problem = runCatching(action).exceptionOrNull()
            val readProblem = runCatching { refresh() }.exceptionOrNull()
            main.post {
                notice = (problem ?: readProblem)?.stravaReason().orEmpty()
                jobs--
                busy = jobs > 0
            }
        }
    }

    fun authorize(config: StravaApp? = null) = perform {
        if (config != null) auth.configure(config)
        auth.authorize { openInStravaOrBrowser(app, it) }
    }

    fun receive(transport: LanDirectTransport, key: String) = perform {
        if (auth.current()?.grant != null) throw StravaProblem("已连接 Strava，如需更换应用请先解除本机授权")
        auth.configure(transport.claimStravaApp(key))
        auth.authorize { openInStravaOrBrowser(app, it) }
    }

    fun routeAuthState(): StravaRouteAuthState {
        val account = auth.current() ?: return StravaRouteAuthState.NOT_CONFIGURED
        val grant = account.grant
        return if (grant != null && "activity:write" in grant.scopes) {
            StravaRouteAuthState.READY
        } else {
            StravaRouteAuthState.NEEDS_AUTHORIZE
        }
    }

    fun uploadPlannedRoute(title: String, points: List<Place>): Long =
        uploads.uploadPlannedRoute(title, points)

    fun disconnect() = perform { auth.disconnect() }
    fun automatic(value: Boolean) = perform { auth.automatic(value) }
    fun sync(rows: List<MeridianDb.RideRow>, mode: UploadMode) {
        if (mode == UploadMode.AUTO && !automatic) return
        if (busy && mode in listOf(UploadMode.BATCH, UploadMode.SINGLE)) return
        perform {
            if (mode == UploadMode.RESUME && auth.current()?.grant == null) return@perform
            uploads.run(rows, mode, ::refresh)
        }
    }
    fun close() {
        auth.close()
        io.shutdownNow()
        main.removeCallbacksAndMessages(null)
    }
}
