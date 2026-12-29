package cn.meridian.pocket

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.Executors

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

    private fun browser(url: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            selector = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try { app.startActivity(intent) }
        catch (_: android.content.ActivityNotFoundException) {
            intent.selector = null
            app.startActivity(intent)
        }
    }

    fun authorize(config: StravaApp? = null) = perform {
        if (config != null) auth.configure(config)
        auth.authorize(::browser)
    }

    fun receive(transport: LanDirectTransport, key: String) = perform {
        if (auth.current()?.grant != null) throw StravaProblem("已连接 Strava，如需更换应用请先解除本机授权")
        auth.configure(transport.claimStravaApp(key))
        auth.authorize(::browser)
    }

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
