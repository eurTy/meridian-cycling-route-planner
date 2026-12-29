package cn.meridian.pocket

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal fun volume(bytes: Long) = when {
    bytes <= 0 -> "0 B"
    bytes < 1024 -> "$bytes B"
    bytes < 1048576 -> "${bytes / 1024} KB"
    else -> bytesLabel(bytes)
}

@Composable
private fun OfflineRow(title: String, part: OfflinePart, active: Boolean, saved: Boolean) {
    val c = Skin.current
    val percent = part.percent
    Column(Modifier.fillMaxWidth().padding(vertical=12.dp),verticalArrangement=Arrangement.spacedBy(7.dp)){
        Row(verticalAlignment=Alignment.CenterVertically){
            Text(title,Modifier.weight(1f),fontWeight=FontWeight.SemiBold,color=c.ink)
            Text(when {
                part.complete -> "已就绪"
                percent != null -> "$percent%"
                active -> "准备中"
                else -> "未完成"
            }, color=if (part.complete) c.green else c.muted, fontSize=13.sp)
        }
        if (active && percent==null) LinearProgressIndicator(Modifier.fillMaxWidth(),color=c.green)
        else if (percent != null) LinearProgressIndicator(progress={ percent / 100f }, modifier=Modifier.fillMaxWidth(),color=c.green)
        val info=buildList {
            if (part.stage.isNotBlank() && (active || part.complete || part.stage.startsWith("已校验"))) add(part.stage)
            if (saved && !part.complete && (part.bytes > 0L || part.count > 0)) add("本机已保存")
            if (part.count>0) add(if(part.expected>0)"${part.count}/${part.expected} 项" else "${part.count} 项")
            if (part.bytes>0 || part.total>0)
                add(volume(part.bytes) + if(part.total>0 && !part.complete) " / "+volume(part.total) else "")
            if (active && part.speed>0) add(volume(part.speed)+"/s")
        }
        if(info.isNotEmpty())Text(info.joinToString(" · "),color=c.muted,fontSize=12.sp)
    }
}

@Composable
internal fun OfflineDetails(vm: Planner) {
    val state = vm.offlineState
    val active = state.kind == OfflineStateKind.PREPARING
    val ready = state.kind == OfflineStateKind.READY
    val saved = state.kind == OfflineStateKind.PAUSED || state.kind == OfflineStateKind.NEXT_BATCH ||
        state.kind == OfflineStateKind.INTERRUPTED
    val context = LocalContext.current
    var confirm by remember { mutableStateOf(false) }
    var denied by remember { mutableStateOf(Build.VERSION.SDK_INT >= 33 &&
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) }
    val notifications=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){denied=!it}
    Sheet("离线准备", {vm.showOfflineDetails=false}, opaque=true) {
        val c=Skin.current
        OfflineRow("离线导航数据", state.roads, active && !state.roads.complete, saved)
        HorizontalDivider(color=c.rule)
        OfflineRow("离线地图画面", state.map, active && state.roads.complete, saved)
        val restriction=vm.downloadRestriction
        val detail=when{
            ready -> "可离线查看地图和规划路线"
            state.foregroundOnly -> "系统限制后台运行，请暂时留在应用内"
            restriction.isNotBlank() -> restriction
            state.kind == OfflineStateKind.NEXT_BATCH -> OFFLINE_MORE
            state.kind == OfflineStateKind.PAUSED -> "已暂停，继续时复用本机数据"
            state.reason.isNotBlank() -> state.reason
            active && state.active.stage == "检查本地缓存" -> "正在核对本机数据"
            active -> "切到其他应用后可继续下载"
            else -> "优先准备路网，已缓存内容会复用"
        }
        Text(detail,color=c.muted,fontSize=13.sp)
        Spacer(Modifier.height(12.dp))
        if(!ready){
            if(vm.data.isolated && vm.readOnly==null) {
                LineAction("导入路线已隔离","允许联网"){ vm.enableBookNetwork() }
            } else if (active) {
                OutlinedButton(onClick=vm::pauseOffline,modifier=Modifier.fillMaxWidth()){ Text("暂停下载") }
            } else {
                Button(onClick={
                    if(vm.meteredNetwork && vm.canDownload)confirm=true else vm.prepareCurrentOffline()
                },modifier=Modifier.fillMaxWidth(),enabled=restriction.isBlank() && !vm.working && vm.readyTiles){
                    Text(when {
                        state.kind==OfflineStateKind.NEXT_BATCH -> "继续下一批"
                        !vm.network && !vm.library.canRelay() -> "连接 Wi-Fi 后继续"
                        state.kind==OfflineStateKind.IDLE -> "开始准备"
                        else -> "继续准备"
                    })
                }
            }
            if(denied && Build.VERSION.SDK_INT>=33)
                LineAction("在通知栏显示进度","开启"){notifications.launch(Manifest.permission.POST_NOTIFICATIONS)}
        }
        LineAction("本机离线路网","管理"){
            vm.showOfflineDetails=false;vm.library.visible=true
        }
    }
    if(confirm)AlertDialog(onDismissRequest={confirm=false},title={Text("使用当前网络？")},
        text={Text("当前网络可能会消耗流量。仅本次准备使用，下一批需要再次确认。")},
        confirmButton={TextButton(onClick={confirm=false;vm.prepareCurrentOffline(true)}){Text("使用当前网络")}},
        dismissButton={TextButton(onClick={confirm=false;vm.prepareCurrentOffline()}){Text("等待 Wi-Fi")}})
}
