package cn.meridian.pocket

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlin.math.*

@Composable internal fun Share(vm:Planner,export:(String,Boolean)->Unit){
    val (ink,muted,green,pale,paper)=Skin.current
    val track=vm.current?:return
    AlertDialog(onDismissRequest={vm.sharing=false},containerColor=paper,title={Text("导出当前路线",fontWeight=FontWeight.Bold)},
        text={Column(Modifier.verticalScroll(rememberScrollState())){
            Text("${vm.data.plan.title}　${track.km} km",color=muted)
            Spacer(Modifier.height(8.dp))
            for((ext,label) in listOf("gpx" to "GPX 轨迹","fit" to "FIT 路线","meridian" to "Meridian")) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Text(label,Modifier.weight(1f),color=ink,fontWeight=FontWeight.SemiBold)
                    TextButton(onClick={export(ext,false)}){ Text("保存") }
                    FilledTonalButton(onClick={export(ext,true)},colors=ButtonDefaults.filledTonalButtonColors(containerColor=pale,contentColor=green)){ Text("分享") }
                }
            }
        }},confirmButton={TextButton(onClick={vm.sharing=false}){Text("关闭")}})
}

@Composable internal fun OpenBookDialog(vm:Planner){
    val book=vm.incoming
    AlertDialog(
        onDismissRequest=vm::dismissBook,containerColor=Skin.current.paper,
        title={ Text(when {book!=null->book.plan.title;vm.importNotice.isNotEmpty()->"无法打开路线";else->"正在校验路线"}) },
        text={Column(Modifier.verticalScroll(rememberScrollState())){
            if(book!=null){
                Text((book.route?.km?.plus(" km  ·  ")?:"")+book.plan.visible.size+" 个路点  ·  "+book.plan.strategyLabel())
                book.plan.portable?.let { meta ->
                    val origin=when{
                        meta.createdBy?.contains("Desktop",ignoreCase=true)==true || meta.createdBy?.contains("Windows",ignoreCase=true)==true -> "来自电脑"
                        meta.createdBy?.contains("Android",ignoreCase=true)==true -> "来自手机"
                        else -> "来源未知"
                    }
                    Text(origin,fontSize=12.sp,color=Skin.current.muted)
                }
                if(book.plan.isMixedStrategy){
                    val detail=book.plan.effectiveLegModes().mapIndexed { idx, s -> "第${idx+1}段${s.title}" }.joinToString(" / ")
                    Text(detail,fontSize=12.sp,color=Skin.current.muted)
                }
                book.plan.portable?.readOnly?.let{Text(publicNotice(it),color=Skin.current.muted)}
            }
            if(vm.importNotice.isNotBlank())Text(publicNotice(vm.importNotice))
            if(book==null && vm.importNotice.isBlank() || vm.committing)LinearProgressIndicator()
        }},
        confirmButton={
            if(book!=null)TextButton(onClick=vm::acceptBook,enabled=!vm.committing){Text("打开路线")}
        },
        dismissButton={TextButton(onClick=vm::dismissBook,enabled=!vm.committing){Text(if(book!=null || vm.importNotice.isBlank())"取消" else "关闭")}}
    )
}

@Composable internal fun CopiesSheet(vm:Planner){
    Sheet("本机副本",{vm.showCopies=false}){
        val date=remember{java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",java.util.Locale.CHINA)}
        for(f in vm.copies){
            LineAction(date.format(java.util.Date(f.lastModified())),"打开",bytesLabel(f.length())+"  ·  "+f.name.take(8)){vm.openCopy(f)}
        }
    }
}
