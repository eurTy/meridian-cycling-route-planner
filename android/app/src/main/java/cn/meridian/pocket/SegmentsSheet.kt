package cn.meridian.pocket

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlin.math.*

@Composable internal fun SegmentsSheet(vm:Planner,native:NativeMap,importTile:()->Unit){
    val c=Skin.current
    val lib=vm.library
    val idle=lib.active.isEmpty()
    val view=remember{native.visibleTiles()}
    val route=remember(vm.data,vm.missing){
        (vm.missing+requiredTiles(vm.data.plan.points+vm.current?.nodes.orEmpty())).distinct()
    }
    val all=when(lib.tab){0->route;1->view;else->lib.sizes.keys.sorted()}
    var limit by remember(lib.tab){mutableIntStateOf(24)}
    var remove by remember{mutableStateOf<String?>(null)}
    Sheet("离线路网",{lib.visible=false}){
        Row(Modifier.fillMaxWidth().clip(shape).background(c.pale).padding(3.dp)){
            listOf("当前路线","地图视野","已缓存").forEachIndexed{i,label->
                val active=lib.tab==i
                TextButton(onClick={lib.tab=i},modifier=Modifier.weight(1f),
                    colors=ButtonDefaults.textButtonColors(containerColor=if(active)c.paper else Color.Transparent,
                    contentColor=if(active)c.ink else c.muted)){
                    Text(label,fontWeight=if(active)FontWeight.Bold else FontWeight.Normal)
                }
            }
        }
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Text("共 "+all.size+" 块 · 已存 "+bytesLabel(lib.sizes.values.sum()),Modifier.weight(1f),fontSize=13.sp,color=c.muted)
            TextButton(onClick=importTile,enabled=idle){Text("导入 .rd5")}
        }
        if(!vm.canDownload)Text(if(vm.data.isolated)"导入的路书保持本地，可在算路设置中允许联网。"
            else "当前仅允许本地文件导入。",color=c.muted,fontSize=13.sp)
        if(!idle){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text(lib.active,Modifier.weight(1f),color=c.ink,fontWeight=FontWeight.Bold)
                if(lib.active.endsWith(".rd5"))TextButton(onClick=lib::stop){Text("暂停")}
            }
            if(lib.total>0)LinearProgressIndicator(progress={(lib.received.toFloat()/lib.total).coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth())
            else LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(bytesLabel(lib.received)+" / "+bytesLabel(lib.total),color=c.muted,fontSize=12.sp)
        }
        if(lib.feedback.isNotEmpty())Text(lib.feedback,color=c.muted,fontSize=13.sp)
        if(all.isEmpty())Text(if(lib.tab==0)"请先添加路点，或切换到地图视野。" else "暂无路网文件",Modifier.padding(vertical=15.dp),color=c.muted)
        for(name in all.take(limit)){
            val size=lib.sizes[name]
            Row(Modifier.fillMaxWidth().padding(vertical=6.dp),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    Text(name,color=c.ink,fontWeight=FontWeight.SemiBold)
                    Text(if(size==null)"缺失" else "已缓存 · "+bytesLabel(size),fontSize=12.sp,color=c.muted)
                }
                if(size==null){
                    Button(enabled=idle && vm.canDownload,onClick={lib.download(name)},shape=shape){Text("下载")}
                }else{
                    TextButton(enabled=idle && vm.canDownload,onClick={lib.download(name)}){Text("更新")}
                    TextButton(enabled=idle,onClick={remove=name}){Text("移除")}
                }
            }
        }
        if(all.size>limit)TextButton(onClick={limit+=24}){Text("显示更多")}
        if(vm.canEdit && vm.data.plan.pins.size>=2 && !vm.editing && route.all{it in lib.sizes}){
            Button(onClick={lib.visible=false;vm.about=false;vm.retry()},enabled=idle && !vm.working,modifier=Modifier.fillMaxWidth(),shape=shape){
                Text("重新算路")
            }
        }
        Spacer(Modifier.height(12.dp))
        Text("每块覆盖 5° × 5°，用于本机算路。地图单独缓存浏览过的区域，离线可用范围取决于缓存。",fontSize=12.sp,color=c.muted)
    }
    remove?.let{file->
        AlertDialog(onDismissRequest={remove=null},title={Text("移除 $file？")},text={Text("草稿保留，离线重算前需要重新下载或导入。")},
            confirmButton={TextButton(onClick={lib.remove(file);remove=null}){Text("移除")}},
            dismissButton={TextButton(onClick={remove=null}){Text("取消")}})
    }
}
