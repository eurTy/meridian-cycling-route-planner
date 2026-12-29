package cn.meridian.pocket

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.roundToInt

@Composable
internal fun RidesTabScreen(vm: Planner, openImport: () -> Unit, onPreviewRide: (MeridianDb.RideRow) -> Unit) {
    val c = Skin.current
    val haptics = LocalHapticFeedback.current
    var pendingDelete by remember { mutableStateOf<MeridianDb.RideRow?>(null) }
    val layout = LocalWorkspace.current
    val classic = layout == WorkspaceLayout.CLASSIC
    var order by key(layout) {
        rememberSaveable {
            mutableStateOf(if (layout == WorkspaceLayout.SUMMIT) LibraryOrder.CLIMB else LibraryOrder.RECENT)
        }
    }
    val rows = remember(vm.rides, order) {
        when (order) {
            LibraryOrder.RECENT -> vm.rides
            LibraryOrder.LONGEST -> vm.rides.sortedByDescending { it.distanceM }
            LibraryOrder.CLIMB -> vm.rides.sortedByDescending { it.ascentM }
        }
    }
    val pending = remember(rows) { rows.count { it.syncState != "synced" } }
    val total = remember(rows) { rideKm(rows.sumOf { it.distanceM }) }

    LibraryBackdrop {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("骑行记录", fontSize = 25.sp, color = c.ink, fontWeight = FontWeight.Bold)
                    if (rows.isNotEmpty()) Text(
                        "共 " + rows.size + " 次  ·  " + total, color = c.muted, fontSize = 13.sp, style = TabularStyle
                    )
                }
                LibraryAction("导入", {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    openImport()
                }, primary = true, icon = "plus")
            }
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(if (classic) 11.dp else 4.dp)
            ) {
                item("strava") { StravaRideControls(vm) }
                if (layout == WorkspaceLayout.RELAY) item("relay") { DeviceLine(vm) }
                if (!classic && rows.isNotEmpty()) item("order") {
                    var opened by remember { mutableStateOf(false) }
                    Row(Modifier.fillMaxWidth(), verticalAlignment=Alignment.CenterVertically) {
                        val statistic = remember(layout, rows) {
                            when(layout) {
                                WorkspaceLayout.SUMMIT -> {
                                    val known = rows.mapNotNull { it.ascentM }
                                    if (known.isEmpty()) "没有爬升记录" else "已知爬升 ${known.sum().roundToInt()} m"
                                }
                                WorkspaceLayout.RELAY -> "已同步 ${rows.size - pending} 次"
                                WorkspaceLayout.EXPEDITION -> "本机轨迹 ${rows.size} 条"
                                WorkspaceLayout.ROADBOOK -> "按行程浏览"
                                else -> "点选记录查看地图"
                            }
                        }
                        Text(statistic, Modifier.weight(1f), style = TabularStyle, color = c.muted,
                            fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Box {
                            TextButton(onClick = { opened = true }) {
                                Text(order.title)
                                Mark("chevronDown", c.green, 15)
                            }
                            DropdownMenu(expanded = opened, onDismissRequest = { opened = false }) {
                                LibraryOrder.entries.forEach { option ->
                                    DropdownMenuItem(text = { Text(option.title) }, onClick = { order = option; opened = false })
                                }
                            }
                        }
                    }
                }
                if (rows.isEmpty() && vm.initialized) item("empty") {
                    val help = when(layout) {
                        WorkspaceLayout.ATLAS -> "导入骑行文件后，选择记录可查看轨迹。"
                        WorkspaceLayout.ROADBOOK -> "导入骑行文件，按行程查看日期、里程和用时。"
                        WorkspaceLayout.SUMMIT -> "导入带海拔的骑行文件，按累计爬升查看记录。"
                        WorkspaceLayout.EXPEDITION -> "可以离线导入骑行文件。下次连接电脑时再同步。"
                        WorkspaceLayout.RELAY -> "从码表应用分享骑行文件到这里，连接电脑后自动同步。"
                        WorkspaceLayout.CLASSIC -> "可导入骑行文件或从码表应用分享至 Meridian。连接电脑后，记录将自动同步至足迹。"
                    }
                    Box(if (classic) Modifier else Modifier.fillParentMaxHeight(.68f),
                        contentAlignment = Alignment.Center) {
                        LibraryNoResults("暂无骑行记录", help, if (classic) "flag" else layout.icon)
                    }
                }
                if (pending > 0) item("pending") {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val connected = LinkCopy.isConnectedDot(vm.linkState)
                        Mark("swap", c.green, 15)
                        Text(
                            if (connected) "$pending 条记录待同步至电脑" else "$pending 条待同步，连接电脑后自动同步",
                            color = c.muted, fontSize = 13.sp, style = TabularStyle, modifier = Modifier.weight(1f)
                        )
                        if (connected) LibraryAction("立即同步", vm::syncPendingRidesNow)
                    }
                }
                items(rows, key = { "ride-" + it.id }, contentType = { "ride" }) { row ->
                    Column {
                        RideListRow(row, { onPreviewRide(row) }, { pendingDelete = row })
                        StravaRideAction(vm.strava, row)
                    }
                }
            }
        }
    }

    pendingDelete?.let { row ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = c.paper,
            title = { Text("删除骑行记录？", color = c.ink, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    if (row.syncState == "synced") "仅删除手机上的记录，电脑中已归档的足迹会保留。"
                    else "该记录尚未同步至电脑，删除后无法在手机上恢复。",
                    color = c.muted, fontSize = 14.sp
                )
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("取消", color = c.muted) } },
            confirmButton = {
                TextButton(onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    vm.deleteRide(row)
                    pendingDelete = null
                }) { Text("删除", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold) }
            }
        )
    }
}

private fun rideKm(meters: Double): String = String.format(Locale.US, "%.2f km", meters / 1000)

@Composable
internal fun RideListRow(row: MeridianDb.RideRow, onPreview: () -> Unit, onDelete: (() -> Unit)? = null) {
    val c = Skin.current
    val haptics = LocalHapticFeedback.current
    val layout = LocalWorkspace.current
    val summit = layout == WorkspaceLayout.SUMMIT
    val km = remember(row) { rideKm(row.distanceM) }
    val date = remember(row) { rideDate(row) }
    val duration = remember(row) { if (row.durationS > 0) formatRideDuration(row.durationS) else "—" }
    val source = remember(row) { listOf(rideSource(row), row.sourceFormat.uppercase(Locale.US)).distinct().joinToString(" · ") }
    val climb = row.ascentM?.let { (if (it > 0.0) "+" else "") + it.roundToInt() + " m" } ?: "—"
    val syncText = when (row.syncState) {
        "synced" -> "已同步至电脑足迹"
        "pending" -> "待同步至电脑"
        else -> "下次连接自动重试"
    }
    val tint = if (row.syncState == "synced") c.green else c.muted
    LibraryCard(modifier = Modifier.clickable {
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        onPreview()
    }) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 7.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                if (layout == WorkspaceLayout.ROADBOOK && row.title.isNotBlank()) {
                    Text(row.title, color=c.ink, fontSize=17.sp, fontWeight=FontWeight.Bold,
                        maxLines=1, overflow=TextOverflow.Ellipsis)
                }
                Text(date, style = TabularStyle, fontSize = if (summit) 13.sp else 16.sp, fontWeight = FontWeight.SemiBold,
                    color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(source, style = TabularStyle, fontSize = 12.sp, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (summit) climb else km, style = TabularStyle,
                    fontSize = if (summit) 23.sp else 18.sp, color = if (summit) c.green else c.ink,
                    fontWeight = FontWeight.SemiBold)
                Text(if (summit) "$km    ·    $duration" else "$duration    ·    $climb", style = TabularStyle, fontSize = 13.sp, color = c.ink)
            }
            MiniatureTrack(row.miniature, Modifier.fillMaxWidth(if (layout == WorkspaceLayout.ATLAS) .40f else .30f)
                .height(if (layout == WorkspaceLayout.ATLAS) 104.dp else 86.dp))
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 35.dp), verticalAlignment = Alignment.CenterVertically) {
            Mark(if (row.syncState == "synced") "check" else "swap", tint, 14)
            Text(syncText, color = tint, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(start = 5.dp))
            if (onDelete != null) Box(
                Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onDelete)
                    .semantics { contentDescription = "删除骑行记录" },
                contentAlignment = Alignment.Center
            ) { Mark("trash", c.muted, 16) }
        }
    }
}

@Composable
internal fun RidePreviewBanner(vm: Planner, modifier: Modifier = Modifier) {
    val row = vm.previewingRide ?: return
    val c = Skin.current
    val label = remember(row) { rideKm(row.distanceM) + if (row.durationS > 0) " · " + formatRideDuration(row.durationS) else "" }
    GlassSurface(shape = CircleShape, elevation = 8.dp, strong = true, modifier = modifier) {
        Row(
            Modifier.padding(start = 14.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            Box(Modifier.size(7.dp).background(c.green, CircleShape))
            Text(label, color = c.ink, fontSize = 13.sp, fontWeight = FontWeight.Medium, style = TabularStyle, maxLines = 1)
            LibraryAction("关闭", { vm.previewingRide = null })
        }
    }
}
