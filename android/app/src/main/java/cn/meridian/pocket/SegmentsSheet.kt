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
    val idle=lib.active.isEmpty() && vm.offlineState.kind!=OfflineStateKind.PREPARING
    val view=remember{native.visibleTiles()}
    val route=remember(vm.data,vm.missing){
        (vm.missing+requiredTiles(vm.data.plan.points+vm.current?.nodes.orEmpty())).distinct()
    }
    val all=when(lib.tab){0->route;1->view;else->lib.sizes.keys.sorted()}
    var limit by remember(lib.tab){mutableIntStateOf(24)}
    var remove by remember{mutableStateOf<String?>(null)}
    var confirmClear by remember{mutableStateOf(false)}
    val protected=remember(vm.data.plan.points){requiredTiles(vm.data.plan.points).toSet()}
    Sheet("离线数据",{lib.visible=false},opaque=true){
        Row(
            Modifier
                .fillMaxWidth()
                .height(34.dp)
                .background(Glass.current.slotBg, RoundedCornerShape(9.dp))
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            for (cap in SUPPORTED_TILE_LIMITS_MIB) {
                val active = lib.limitMiB == cap
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(7.dp))
                        .background(if (active) Glass.current.emeraldFill else Color.Transparent)
                        .clickable { lib.setLimitMiB(cap, protected) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        "上限 ${tileLimitLabel(cap)}",
                        fontSize = 11.5.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (active) Color.White else c.ink.copy(alpha = 0.8f),
                        style = TabularStyle
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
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
            Text("已用 "+bytesLabel(lib.usageBytes)+" / "+tileLimitLabel(lib.limitMiB),Modifier.weight(1f),fontSize=12.5.sp,color=c.muted,style=TabularStyle)
            if(lib.sizes.isNotEmpty()) TextButton(onClick={confirmClear=true},enabled=idle){Text("清空缓存",color=c.muted)}
            TextButton(onClick=importTile,enabled=idle){Text("导入离线数据")}
        }
        if(!vm.canDownload)Text(if(lib.canRelay()) "已连接电脑，可从电脑准备离线数据。"
            else if(vm.data.isolated)"导入的路线保持本地，可在设置中允许联网。"
            else "当前仅允许本地文件导入。",color=c.muted,fontSize=13.sp)
        if(vm.offlineState.kind==OfflineStateKind.PREPARING){
            LineAction("沿途离线数据",vm.offlineState.caption){vm.showOfflineDetails=true}
        }else if(!idle){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text(offlineAreaLabel(lib.active),Modifier.weight(1f),color=c.ink,fontWeight=FontWeight.Bold)
                if(validTileName(lib.active))TextButton(onClick=lib::stop){Text("暂停")}
            }
            if(lib.total>0)LinearProgressIndicator(progress={(lib.received.toFloat()/lib.total).coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth())
            else LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(bytesLabel(lib.received)+" / "+bytesLabel(lib.total)+if(lib.bytesPerSec>0)" · "+volume(lib.bytesPerSec)+"/s" else "",color=c.muted,fontSize=12.sp)
        }
        if(lib.feedback.isNotEmpty())Text(publicNotice(lib.feedback),color=c.muted,fontSize=13.sp)
        if(all.isEmpty())Text(if(lib.tab==0)"请先添加路点，或切换到地图视野。" else "暂无离线数据",Modifier.padding(vertical=15.dp),color=c.muted)
        for(name in all.take(limit)){
            val size=lib.sizes[name]
            Row(Modifier.fillMaxWidth().padding(vertical=6.dp),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    Text(offlineAreaLabel(name),color=c.ink,fontWeight=FontWeight.SemiBold)
                    Text(if(size==null)"缺失" else "已缓存 · "+bytesLabel(size),fontSize=12.sp,color=c.muted)
                }
                if(size==null){
                    Button(enabled=idle && (vm.canDownload || lib.canRelay()),onClick={lib.download(name)},shape=shape){Text("下载")}
                }else{
                    TextButton(enabled=idle && (vm.canDownload || lib.canRelay()),onClick={lib.download(name)}){Text("更新")}
                    TextButton(enabled=idle,onClick={remove=name}){Text("移除")}
                }
            }
        }
        if(all.size>limit)TextButton(onClick={limit+=24}){Text("显示更多")}
        if(vm.canEdit && vm.data.plan.pins.size>=2 && !vm.editing && route.all{it in lib.sizes}){
            Button(onClick={lib.visible=false;vm.about=false;vm.retry()},enabled=idle && !vm.working,modifier=Modifier.fillMaxWidth(),shape=shape){
                Text("更新路线")
            }
        }
    }
    remove?.let{file->
        AlertDialog(onDismissRequest={remove=null},title={Text("移除 ${offlineAreaLabel(file)}？")},text={Text("当前规划将保留。离线更新路线前需重新下载或导入路网。")},
            confirmButton={TextButton(onClick={lib.remove(file);remove=null}){Text("移除")}},
            dismissButton={TextButton(onClick={remove=null}){Text("取消")}})
    }
    if(confirmClear){
        AlertDialog(onDismissRequest={confirmClear=false},title={Text("清空离线数据？")},text={Text("将清理非当前路线占用的全部离线数据，后续规划需要时会自动重新获取。")},
            confirmButton={TextButton(onClick={lib.clearCache(protected);confirmClear=false}){Text("清空")}},
            dismissButton={TextButton(onClick={confirmClear=false}){Text("取消")}})
    }
}
