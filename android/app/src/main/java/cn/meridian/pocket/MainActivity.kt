package cn.meridian.pocket

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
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
    private lateinit var canvas: NativeMap
    private val openTile=registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(planner::importTile)
    }
    private val openBook=registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri->
        uri?.let(planner::openBook)
    }
    private val openGpx=registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri->
        uri?.let(planner::importGpx)
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleBook(intent)
    }
    @Suppress("DEPRECATION")
    private fun handleBook(intent:Intent){
        val uri:Uri?=when(intent.action){
            Intent.ACTION_VIEW->intent.data
            Intent.ACTION_SEND->intent.getParcelableExtra(Intent.EXTRA_STREAM)
            else->null
        }
        if(uri?.scheme=="content")planner.openBook(uri)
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
        if(savedInstanceState==null)handleBook(intent)
        canvas=NativeMap(this,planner)
        setContent {
            MeridianUI(planner,canvas,onExport=::export,onImport={openTile.launch(arrayOf("*/*"))},
                openBook={openBook.launch(arrayOf("*/*"))},openGpx={openGpx.launch(arrayOf("*/*"))})
        }
    }
    override fun onSaveInstanceState(outState: Bundle) {
        pendingSave?.let {outState.putString("pending",it.name)}
        super.onSaveInstanceState(outState)
    }
    override fun onStart() { super.onStart(); canvas.view.onStart() }
    override fun onResume() { super.onResume(); canvas.view.onResume() }
    override fun onPause() { canvas.view.onPause(); super.onPause() }
    override fun onStop() { canvas.view.onStop(); super.onStop() }
    override fun onLowMemory() { super.onLowMemory(); canvas.view.onLowMemory() }
    override fun onDestroy() { canvas.destroy(); super.onDestroy() }
    private fun copyTo(file:File,uri:Uri)=lifecycleScope.launch {
        try {
            withContext(Dispatchers.IO) {
                requireNotNull(contentResolver.openOutputStream(uri,"wt")).use { dest ->
                    file.inputStream().use { it.copyTo(dest) }
                }
            }
            Toast.makeText(this@MainActivity,"路书已保存",Toast.LENGTH_SHORT).show()
        } catch (e: Exception) { reportError(e) }
    }
    private fun reportError(e: Exception) {
        Log.e(TAG,"export failed type="+e.javaClass.simpleName)
        Toast.makeText(this,"导出失败，请检查文件权限和空间",Toast.LENGTH_LONG).show()
    }
    private fun export(ext: String, share: Boolean) {
        val route=planner.current ?: return
        if (planner.editing || planner.working || planner.readOnly!=null) return
        planner.sharing=false
        val board=planner.data
        val plan=board.plan
        val mime=when(ext) {
            "meridian"->"application/vnd.meridian.route+zip"
            "fit"->"application/octet-stream"
            else->"application/gpx+xml"
        }
        lifecycleScope.launch {
            try {
                val file=withContext(Dispatchers.IO) {
                    val dir=File(cacheDir,"share").apply { mkdirs() }
                    dir.listFiles()?.filter{it.lastModified()<System.currentTimeMillis()-86400000}?.forEach { it.delete() }
                    File(dir,RouteFiles.fileName(plan.title,route,ext)).apply {
                        writeBytes(when(ext){
                            "meridian"->Portable.write(board)
                            "fit"->RouteFiles.fit(route,title=plan.title,points=plan.visible)
                            else->RouteFiles.gpx(route,plan.title)
                        })
                    }
                }
                Log.i(TAG,"export $ext m=${route.meters.toInt()} points=${route.nodes.size} size=${file.length()} share=$share")
                if (share) {
                    val uri=FileProvider.getUriForFile(this@MainActivity,"$packageName.files",file)
                    val send=Intent(Intent.ACTION_SEND).apply {
                        type=mime
                        putExtra(Intent.EXTRA_STREAM,uri)
                        clipData=ClipData.newUri(contentResolver,file.name,uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(send,"分享路书"))
                } else {
                    pendingSave=file
                    saveFile.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE); type=mime
                        putExtra(Intent.EXTRA_TITLE,file.name)
                    })
                }
            } catch (e: Exception) { reportError(e) }
        }
    }
}
