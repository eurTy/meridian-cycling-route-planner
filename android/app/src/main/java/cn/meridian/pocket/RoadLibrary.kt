package cn.meridian.pocket

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.util.Log
import androidx.compose.runtime.*
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.Locale

internal fun fileLabel(context:Context,uri:Uri):String {
    require(uri.scheme=="content" && uri.authority!=context.packageName+".files")
    return context.contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
        if(it.moveToFirst())it.getString(0) else null
    } ?: uri.lastPathSegment.orEmpty().substringAfterLast('/')
}

fun bytesLabel(n:Long):String=if(n<0)"大小未知" else String.format(Locale.US,"%.2f MiB",n/1048576.0)

class RoadLibrary(private val context:Context,private val allowed:()->Boolean) {
    val store=SegmentStore(OfflineAssets.root(context))
    private val ui=Handler(Looper.getMainLooper())
    private val executor=Executors.newSingleThreadExecutor()
    var sizes by mutableStateOf(mapOf<String,Long>()); private set
    var active by mutableStateOf(""); private set
    var received by mutableLongStateOf(0L); private set
    var total by mutableLongStateOf(-1L); private set
    var feedback by mutableStateOf(""); private set
    var visible by mutableStateOf(false)
    var tab by mutableIntStateOf(0)
    fun sync(){sizes=store.installed()}
    private fun job(label:String, task:()->String){
        if(active.isNotEmpty())return
        val started=android.os.SystemClock.elapsedRealtime()
        active=label;feedback="";received=0L;total=-1L
        executor.execute{
            val done=try{ task().also{
                Log.i(TAG,"segments success bytes="+store.installed().values.sum()+" elapsedMs="+(android.os.SystemClock.elapsedRealtime()-started))
            }}catch(e:Exception){
                Log.w(TAG,"segments failed type="+e.javaClass.simpleName)
                when{
                    e is CancellationException || !allowed() && label.endsWith(".rd5")->"下载已暂停，可稍后继续"
                    e is IllegalArgumentException || e is IllegalStateException ->
                        e.message?.takeIf{it.length<=85 && it.any { c->c.code in 0x3400..0x9fff }}?:"文件校验未通过"
                    else-> "操作中断，请检查网络、文件和剩余空间"
                }
            }
            ui.post{sync();feedback=done;active=""}
        }
    }
    fun importFrom(uri:Uri)=job("校验文件"){
        val name=fileLabel(context,uri)
        val length=context.contentResolver.openInputStream(uri)?.use{store.importTile(name,it)}?:error("文件读取失败")
        "已校验并导入 $name · "+bytesLabel(length)
    }
    fun remove(name:String)=job("清理路网"){
        if(store.remove(name))"已移除 $name" else "本机没有该文件"
    }
    fun download(name:String){
        if(!allowed()){feedback="离线或隐私保护开启，请从文件导入";return}
        job(name){
            var last=0L
            val length=store.download(name,allowed){bytes,size->
                val now=android.os.SystemClock.elapsedRealtime()
                if(now-last>=160 || bytes==size){
                    last=now
                    ui.post{received=bytes;total=size}
                }
            }
            "已校验并安装 $name · "+bytesLabel(length)
        }
    }
    fun stop()=store.cancel()
    fun close(){stop();executor.shutdownNow();ui.removeCallbacksAndMessages(null)}
}
