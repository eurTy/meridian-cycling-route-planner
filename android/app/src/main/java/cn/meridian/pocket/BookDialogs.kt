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
            Text("${vm.data.plan.title}　${track.km} km · ${track.nodes.size} 点",color=muted)
            Spacer(Modifier.height(8.dp))
            for((ext,label) in listOf("gpx" to "GPX 轨迹","fit" to "FIT 路书","meridian" to "Meridian")) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Text(label,Modifier.weight(1f),color=ink,fontWeight=FontWeight.SemiBold)
                    TextButton(onClick={export(ext,false)}){ Text("保存") }
                    FilledTonalButton(onClick={export(ext,true)},colors=ButtonDefaults.filledTonalButtonColors(containerColor=pale,contentColor=green)){ Text("分享") }
                }
            }
            HorizontalDivider(color=Skin.current.rule)
            Text("Meridian 文件包含路点、改道点和备选线。",Modifier.padding(top=10.dp),fontSize=12.sp,color=muted)
            Text(remember(vm.data){Portable.bounds(vm.data)},fontSize=12.sp,color=muted)
            Text("分享会公开沿途位置，请先确认范围。",fontSize=12.sp,color=muted)
        }},confirmButton={TextButton(onClick={vm.sharing=false}){Text("关闭")}})
}

@Composable internal fun OpenBookDialog(vm:Planner){
    val book=vm.incoming
    AlertDialog(
        onDismissRequest=vm::dismissBook,containerColor=Skin.current.paper,
        title={ Text(when {book!=null->book.plan.title;vm.importFailure.isNotEmpty()->"无法打开路书";else->"正在校验路书"}) },
        text={Column(Modifier.verticalScroll(rememberScrollState())){
            if(book!=null){
                Text((book.route?.km?.plus(" km  ·  ")?:"")+book.plan.visible.size+" 个路点  ·  "+book.plan.strategyLabel())
                book.plan.portable?.let { meta ->
                    val origin=when{
                        meta.createdBy?.contains("Desktop",ignoreCase=true)==true || meta.createdBy?.contains("Windows",ignoreCase=true)==true -> "来自电脑"
                        meta.createdBy?.contains("Android",ignoreCase=true)==true -> "来自手机"
                        else -> "来源未知"
                    }
                    Text("$origin · r${meta.revision}",fontSize=12.sp,color=Skin.current.muted)
                }
                if(book.plan.isMixedStrategy){
                    val detail=book.plan.effectiveLegModes().mapIndexed { idx, s -> "第${idx+1}段${s.title}" }.joinToString(" / ")
                    Text(detail,fontSize=12.sp,color=Skin.current.muted)
                }
                Text(remember(book){Portable.bounds(book)},fontSize=13.sp,color=Skin.current.muted)
                Spacer(Modifier.height(12.dp))
                Text("按原线离线打开，当前规划将保留为本机副本。")
                book.plan.portable?.readOnly?.let{Text("仅供查看 · $it",color=Skin.current.muted)}
            }else if(vm.importFailure.isNotBlank())Text(vm.importFailure)
            if(book==null && vm.importFailure.isBlank() || vm.committing)LinearProgressIndicator()
        }},
        confirmButton={
            if(book!=null)TextButton(onClick=vm::acceptBook,enabled=!vm.committing){Text("打开路书")}
        },
        dismissButton={TextButton(onClick=vm::dismissBook,enabled=!vm.committing){Text(if(vm.importFailure.isBlank())"取消" else "关闭")}}
    )
}

@Composable internal fun CopiesSheet(vm:Planner){
    Sheet("本机副本",{vm.showCopies=false}){
        Text("打开另一份路书时，当前规划自动保存在这里。",fontSize=13.sp,color=Skin.current.muted)
        val date=remember{java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",java.util.Locale.CHINA)}
        for(f in vm.copies){
            LineAction(date.format(java.util.Date(f.lastModified())),"打开",bytesLabel(f.length())+"  ·  "+f.name.take(8)){vm.openCopy(f)}
        }
    }
}
