package cn.meridian.pocket

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Show the active plan without opening it again or deriving a new route. */
@Composable
internal fun LibraryFocus(
    vm: Planner,
    onManage: () -> Unit,
    onImport: () -> Unit,
    onStop: (Place) -> Unit
) {
    val layout = LocalWorkspace.current
    val c = Skin.current
    val plan = vm.data.plan
    val track = vm.current.takeUnless { vm.working }
    val map = { vm.navigate(AppTab.MAP) }
    val stops = remember(plan.pins) { plan.visible }
    val title = plan.title.takeIf { stops.isNotEmpty() && it.isNotBlank() }
    val base = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
    when (layout) {
        WorkspaceLayout.ATLAS -> {
            Row(base.background(c.green).clickable(onClickLabel = "打开地图", onClick = map).padding(16.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(title ?: "在地图上规划", color = c.onAccent, fontWeight = FontWeight.Bold,
                        fontSize = 21.sp, lineHeight = 27.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val detail = when {
                        vm.working -> vm.routeStage.ifBlank { "正在规划路线" }
                        track != null -> "${track.km} km  ·  " + (if (track.partialElevation) "已知爬升 " else "爬升 ") + track.riseText()
                        stops.isNotEmpty() -> "已选 ${stops.size} 个路点"
                        else -> "搜索起点，或直接长按地图"
                    }
                    Text(detail, color = c.onAccent, style = TabularStyle, fontSize = 13.sp, maxLines = 2,
                        overflow = TextOverflow.Ellipsis)
                    Row(Modifier.padding(top = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (title == null) "打开地图" else "继续规划", fontSize = 14.sp, color = c.onAccent,
                            fontWeight = FontWeight.SemiBold)
                        Mark("chevronRight", c.onAccent, 18)
                    }
                }
                if (track != null) {
                    val line by produceState(floatArrayOf(), track) {
                        value = withContext(Dispatchers.Default) { LibraryPreview.project(LibraryPreview.encode(track.nodes)) }
                    }
                    MiniatureTrack(line, Modifier.size(92.dp).background(c.paper, RoundedCornerShape(10.dp)))
                } else Mark("compass", c.onAccent, 57)
            }
        }
        WorkspaceLayout.ROADBOOK -> {
            Column(Modifier.fillMaxWidth()) {
                FocusTitle(title ?: "规划下一段行程", map)
                if (track != null) StopSequence(vm, track, onStop)
                else Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = map),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Mark("list", c.green)
                    Text(if (vm.working) vm.routeStage.ifBlank { "正在规划路线" } else if (stops.isEmpty()) "选起点，按顺序添加途经点" else "已选 ${stops.size} 个路点",
                        color = c.muted, fontSize = 14.sp)
                }
            }
        }
        WorkspaceLayout.SUMMIT -> {
            Column(Modifier.fillMaxWidth()) {
                FocusTitle(title ?: "查看路线爬升", map)
                if (track != null) SummitProfile(track, false, base.clickable(onClick = map))
                else {
                    val dark = WorkspaceLayout.SUMMIT.palette(true)
                    Row(base.background(dark.paper).clickable(onClick = map).padding(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Mark("summit", dark.green, 34)
                        Text(if (vm.working) vm.routeStage.ifBlank { "正在规划路线" } else "打开或规划一条路线，查看海拔变化和陡坡。", Modifier.weight(1f),
                            color = dark.ink, fontSize = 15.sp, lineHeight = 22.sp)
                    }
                }
            }
        }
        WorkspaceLayout.EXPEDITION -> {
            val inspect = { if (track == null) onManage() else vm.showOfflineDetails = true }
            Column(base.background(c.pale).clickable(onClick = inspect).padding(horizontal = 14.dp, vertical = 10.dp)) {
                FocusTitle(if (track == null) "离线存储" else vm.offlineState.caption, inspect)
                if (track == null) {
                    Text("路网 ${bytesLabel(vm.library.usageBytes)}  ·  底图 ${bytesLabel(vm.offlinePreparer.cachedMapBytes)}",
                        color = c.ink, style = TabularStyle, fontSize = 14.sp)
                    Text("选好路线后可按沿途范围准备离线地图。", Modifier.padding(vertical = 6.dp),
                        color = c.muted, fontSize = 13.sp)
                } else {
                    Text(title.orEmpty(), color = c.ink, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    OfflinePair(vm.offlineState)
                }
            }
        }
        WorkspaceLayout.RELAY -> {
            val pending = remember(vm.myBooks, vm.rides) {
                vm.myBooks.count { it.deleted == 0 && it.syncState == "pending" } +
                    vm.rides.count { it.syncState != "synced" }
            }
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                DeviceLine(vm)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    val subtitle = when {
                        vm.syncBusy -> "正在同步"
                        pending > 0 -> "$pending 项待同步"
                        vm.incomingHandoff != null -> "电脑发来新路线"
                        vm.pairedDesktop == null -> "扫码连接电脑"
                        else -> "查看连接"
                    }
                    LibraryAction(subtitle, { vm.showSyncSheet = true }, icon = "swap")
                    Spacer(Modifier.weight(1f))
                    LibraryAction("导入文件", onImport, icon = "folder")
                }
            }
        }
        WorkspaceLayout.CLASSIC -> Unit
    }
}

@Composable
private fun FocusTitle(title: String, action: () -> Unit) {
    val c = Skin.current
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = action),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.weight(1f), color = c.ink, fontSize = 19.sp, fontWeight = FontWeight.Bold,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Mark("chevronRight", c.green, 20)
    }
}
