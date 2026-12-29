package cn.meridian.pocket

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import android.content.ClipData
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.android.MapLibre
import java.io.File

class MainActivity: ComponentActivity() {
    private val planner: Planner by viewModels()
    private var canvas by mutableStateOf<NativeMap?>(null)
    private val openTile=registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(planner::importTile)
    }
    private val openBook=registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if(uris.isNotEmpty()) planner.importExternalUris(uris)
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }
    @Suppress("DEPRECATION")
    private fun handleIncomingIntent(intent:Intent){
        val uris:List<Uri> = when(intent.action){
            Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
            else -> emptyList()
        }.filter { it.scheme=="content" }
        if(uris.isNotEmpty()){
            val sourceApp=if(Build.VERSION.SDK_INT>=Build.VERSION_CODES.LOLLIPOP_MR1) referrer?.host else null
            planner.importExternalUris(uris, sourceApp)
        }
    }
    private var pendingSave: File?=null
    private val saveFile=registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val file=pendingSave
        val dst=result.data?.data
        if (file!=null && dst!=null && result.resultCode==RESULT_OK) copyTo(file,dst)
        pendingSave=null
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        savedInstanceState?.getString("pending")?.let { pendingSave=File(cacheDir,"share/"+File(it).name) }
        MapLibre.getInstance(applicationContext)
        org.maplibre.android.module.http.HttpRequestUtil.setOkHttpClient(planner.mapClient)
        org.maplibre.android.module.http.HttpRequestUtil.setPrintRequestUrlOnFailure(false)
        if(savedInstanceState==null)handleIncomingIntent(intent)
        setContent {
            MeridianUI(planner,canvas,onExport=::export,onImport={openTile.launch(arrayOf("*/*"))},
                openBook={openBook.launch(arrayOf("*/*"))})
            LaunchedEffect(Unit) {
                withFrameNanos {}
                kotlinx.coroutines.yield()
                if (!isFinishing && !isDestroyed && canvas==null) {
                    canvas=NativeMap(this@MainActivity,planner).also {
                        if(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))it.view.onStart()
                        if(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))it.view.onResume()
                    }
                }
            }
        }
    }
    override fun onSaveInstanceState(outState: Bundle) {
        pendingSave?.let {outState.putString("pending",it.name)}
        super.onSaveInstanceState(outState)
    }
    override fun onStart() { super.onStart(); canvas?.view?.onStart(); planner.onSyncForeground() }
    override fun onResume() { super.onResume(); canvas?.view?.onResume(); planner.onHostResume() }
    override fun onPause() { planner.onHostPause(); canvas?.view?.onPause(); super.onPause() }
    override fun onStop() {
        planner.onSyncBackground()
        planner.onHostTrimBackground()
        canvas?.view?.onStop()
        super.onStop()
    }
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            planner.onHostTrimBackground()
        }
    }
    override fun onLowMemory() { super.onLowMemory(); canvas?.view?.onLowMemory() }
    override fun onDestroy() { canvas?.destroy(); super.onDestroy() }
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Prevent mouse right-click from triggering Android system Back navigation.
        if (event.keyCode == KeyEvent.KEYCODE_BACK &&
            (event.isFromSource(InputDevice.SOURCE_MOUSE) ||
                ((event.device?.sources ?: 0) and InputDevice.SOURCE_MOUSE) != 0)
        ) {
            return true
        }
        if (planner.tab==AppTab.MAP && event.action == KeyEvent.ACTION_DOWN) {
            val shortcut = DesktopPointerMath.resolveShortcut(
                keyCode = event.keyCode,
                isCtrl = event.isCtrlPressed,
                isShift = event.isShiftPressed
            )
            if (shortcut != null) {
                val isEsc = shortcut == DesktopShortcut.ESCAPE
                val textFocused = planner.showSearch ||
                    planner.renamingTitle ||
                    planner.editingCue != null ||
                    planner.showLayersSheet ||
                    (currentFocus is android.widget.EditText)
                if (isEsc || !textFocused) {
                    Log.i(TAG, "shortcut=$shortcut repeat=${event.repeatCount}")
                    canvas?.handleShortcut(shortcut)
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }
    private fun copyTo(file:File,uri:Uri)=lifecycleScope.launch {
        try {
            withContext(Dispatchers.IO) {
                requireNotNull(contentResolver.openOutputStream(uri,"wt")).use { dest ->
                    file.inputStream().use { it.copyTo(dest) }
                }
            }
            Toast.makeText(this@MainActivity,"路线已保存",Toast.LENGTH_SHORT).show()
        } catch (e: Exception) { reportError(e) }
    }
    private fun reportError(e: Exception) {
        Log.e(TAG,"export failed type="+e.javaClass.simpleName)
        Toast.makeText(this,"导出失败，请检查文件权限和空间",Toast.LENGTH_LONG).show()
    }
    private fun saveToDownloads(file: File, mime: String): Uri? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, file.name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
        contentResolver.openOutputStream(uri)?.use { dest ->
            file.inputStream().use { it.copyTo(dest) }
        } ?: error("unable to open output stream")
        values.clear()
        values.put(MediaStore.Downloads.IS_PENDING, 0)
        contentResolver.update(uri, values, null, null)
        return uri
    }
    private fun openUrlInBrowserExcluding(url: String, excludedPackage: String) {
        val uri = Uri.parse(url)
        val probe = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))
        @Suppress("DEPRECATION")
        val defaultPkg = packageManager.resolveActivity(probe, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName
        val browserPkg = if (!defaultPkg.isNullOrBlank() && defaultPkg != excludedPackage && defaultPkg != "android") {
            defaultPkg
        } else {
            @Suppress("DEPRECATION")
            packageManager.queryIntentActivities(probe, 0)
                .mapNotNull { it.activityInfo?.packageName }
                .firstOrNull { it != excludedPackage && it != packageName }
        }
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            if (!browserPkg.isNullOrBlank()) setPackage(browserPkg)
        }
        runCatching { startActivity(intent) }.onFailure {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
        }
    }
    private fun export(req: ExportRequest) {
        val relay=planner.relay
        val board = relay?.parts?.getOrNull(req.part) ?: planner.exportBoard ?: planner.data
        val route = board.route ?: return
        val ext = req.ext.lowercase()
        if(ext=="fit" || ext=="gpx")board.navigationBlock?.let {
            Toast.makeText(this,it,Toast.LENGTH_LONG).show()
            return
        }
        if (planner.exportBoard == null && relay==null && (planner.editing || planner.working)) return
        if (board.plan.portable?.readOnly != null && ext !in setOf("gpx","fit")) return
        val plan = board.plan
        val primaryMime = when (ext) {
            "fit" -> "application/vnd.ant.fit"
            "gpx" -> "application/gpx+xml"
            else -> "application/octet-stream"
        }
        lifecycleScope.launch {
            try {
                val safeName = relay?.fileName(req.part,ext) ?: RouteFiles.safeExportFileName(ext)
                val title=relay?.courseName(req.part) ?: plan.title
                val file = withContext(Dispatchers.IO) {
                    val dir = File(cacheDir, "share").apply { mkdirs() }
                    dir.listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - 86400000 }?.forEach { it.delete() }
                    File(dir, safeName).apply {
                        writeBytes(
                            when (ext) {
                                "fit" -> RouteFiles.fit(route, title = title, points = plan.visible, cuePoints = plan.cues,
                                    serial = relay?.let { it.serialBase+req.part } ?: 1L)
                                "gpx" -> RouteFiles.gpx(route, title, plan.cues)
                                else -> Portable.write(board)
                            }
                        )
                    }
                }
                Log.i(TAG, "export $ext m=${route.meters.toInt()} points=${route.nodes.size} size=${file.length()} target=${req.targetPackage} save=${req.saveToDownloads} strava=${req.isStravaGuide}")

                // Save to Downloads root (top of Recent files) for direct save or Strava web import.
                if (req.saveToDownloads || req.isStravaGuide) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        withContext(Dispatchers.IO) { saveToDownloads(file, primaryMime) }
                        if (req.isStravaGuide) {
                            Toast.makeText(this@MainActivity, ExportCatalog.STRAVA_TOAST, Toast.LENGTH_LONG).show()
                            openUrlInBrowserExcluding(ExportCatalog.STRAVA_IMPORT_URL, req.targetPackage ?: "com.strava")
                        } else {
                            Toast.makeText(this@MainActivity, "路线已保存至「下载」文件夹", Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        pendingSave = file
                        saveFile.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = primaryMime
                            putExtra(Intent.EXTRA_TITLE, safeName)
                        })
                        if (req.isStravaGuide) {
                            Toast.makeText(this@MainActivity, ExportCatalog.STRAVA_TOAST, Toast.LENGTH_LONG).show()
                            openUrlInBrowserExcluding(ExportCatalog.STRAVA_IMPORT_URL, req.targetPackage ?: "com.strava")
                        }
                    }
                    if(relay!=null)planner.sharing=true
                    return@launch
                }

                val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.files", file)
                fun buildCandidateIntent(candidate: ExportIntentCandidate, pkg: String?): Intent = when (candidate.action) {
                    ExportAction.VIEW -> Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, candidate.mime)
                        clipData = ClipData.newUri(contentResolver, file.name, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        if (!pkg.isNullOrBlank()) setPackage(pkg)
                    }
                    ExportAction.SEND -> Intent(Intent.ACTION_SEND).apply {
                        type = candidate.mime
                        putExtra(Intent.EXTRA_STREAM, uri)
                        clipData = ClipData.newUri(contentResolver, file.name, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        if (!pkg.isNullOrBlank()) setPackage(pkg)
                    }
                }

                if (!req.targetPackage.isNullOrBlank()) {
                    val pkg = req.targetPackage
                    val chosen = ExportDispatch.selectTarget(ext) { candidate ->
                        buildCandidateIntent(candidate, pkg).resolveActivity(packageManager) != null
                    }
                    if (chosen != null) {
                        val intent = buildCandidateIntent(chosen, pkg)
                        Log.i(TAG, "export dispatch pkg=$pkg action=${chosen.action} mime=${chosen.mime}")
                        startActivity(intent)
                        if(relay!=null)planner.relay=relay.launched(req)
                    } else {
                        // Graceful fallback: save to Downloads root and launch the target app.
                        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                            startActivity(Intent.createChooser(buildCandidateIntent(
                                ExportIntentCandidate(ExportAction.SEND, primaryMime),null), ExportCatalog.SHEET_TITLE))
                            if(relay!=null)planner.sharing=true
                            return@launch
                        }
                        withContext(Dispatchers.IO) { saveToDownloads(file, primaryMime) }
                        if(relay!=null)planner.sharing=true
                        val appLabel = req.targetLabel?.takeIf { it.isNotBlank() } ?: "目标应用"
                        Toast.makeText(
                            this@MainActivity,
                            "路线已保存至「下载」文件夹，请在「$appLabel」中导入该文件",
                            Toast.LENGTH_LONG
                        ).show()
                        val launch = packageManager.getLaunchIntentForPackage(pkg)
                        if (launch != null) {
                            runCatching { startActivity(launch) }
                        } else {
                            startActivity(
                                Intent.createChooser(
                                    buildCandidateIntent(ExportIntentCandidate(ExportAction.SEND, if (ext == "fit") "application/octet-stream" else primaryMime), null),
                                    ExportCatalog.SHEET_TITLE
                                )
                            )
                        }
                    }
                } else {
                    // System chooser: prefer ACTION_VIEW when receivers exist, otherwise fall back to ACTION_SEND.
                    val viewProbe = buildCandidateIntent(ExportIntentCandidate(ExportAction.VIEW, primaryMime), null)
                    @Suppress("DEPRECATION")
                    val hasViewHandlers = packageManager.queryIntentActivities(viewProbe, 0).any {
                        it.activityInfo?.packageName != packageName
                    }
                    val chooserBase = if (hasViewHandlers) {
                        viewProbe
                    } else {
                        buildCandidateIntent(
                            ExportIntentCandidate(ExportAction.SEND, if (ext == "fit") "application/octet-stream" else primaryMime),
                            null
                        )
                    }
                    startActivity(Intent.createChooser(chooserBase, ExportCatalog.SHEET_TITLE))
                    if(relay!=null)planner.relay=relay.launched(req)
                }
            } catch (e: Exception) {
                if(relay!=null)planner.sharing=true
                reportError(e)
            }
        }
    }
}
