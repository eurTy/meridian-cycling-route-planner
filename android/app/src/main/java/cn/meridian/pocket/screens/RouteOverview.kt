package cn.meridian.pocket

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Hidden bends do not get a stop or a kilometre label. Never estimate by straight line. */
internal fun itineraryDistances(track: Track, plan: Plan): List<Double>? {
    track.verifiedStopIndices(plan)?.let { indices -> return indices.map { track.along[it] } }
    val visible = plan.visible
    if (visible.size < 2 || visible.first().point.distance(track.nodes.first()) > 180 ||
        visible.last().point.distance(track.nodes.last()) > 180) return null
    val hits = match(track.nodes, visible.map { it.point }, track.along)
    if (hits.any { it.error > 180 }) return null
    val meters = hits.mapIndexed { i, hit -> when (i) {
        0 -> 0.0
        hits.lastIndex -> track.meters
        else -> hit.along
    }}
    return meters.takeIf { it.zipWithNext().all { (a, b) -> b > a } }
}

internal fun stationName(pin: Pin, index: Int, last: Int, places: Map<String, Address>): String =
    pin.label.ifBlank { places[bucket(pin.point)]?.title.orEmpty() }.ifBlank {
        when (index) { 0 -> "起点"; last -> "终点"; else -> "途经点 $index" }
    }

internal fun stopDistanceText(meters: Double): String = if (meters in 0.0..<1000.0)
    "${meters.roundToInt()} m" else String.format(Locale.US, "%.1f km", meters / 1000.0)

/** Include whole stations in the viewport, and reserve a tappable next/first button on overflow. */
internal fun stationSlots(count: Int, widthDp: Float, fontScale: Float): Int {
    val minimum = 58f * fontScale.coerceAtLeast(1f)
    return if (minimum * count <= widthDp) count else ((widthDp - 48f) / minimum).toInt().coerceAtLeast(1)
}

@Composable
internal fun StopSequence(vm: Planner, track: Track, onStop: (Place) -> Unit) {
    val c = Skin.current
    val plan = vm.data.plan
    val stops = remember(plan.pins) { plan.visible }
    if (stops.isEmpty()) return
    val positions by key(track, plan.pins) {
        produceState<List<Double>?>(null) {
            value = withContext(Dispatchers.Default) { itineraryDistances(track, plan) }
        }
    }
    val scroller = remember(track, plan.pins) { androidx.compose.foundation.lazy.LazyListState() }
    val scope = rememberCoroutineScope()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val slots = stationSlots(stops.size, maxWidth.value, density.fontScale)
        val pages = slots < stops.size
        val available = if (pages) maxWidth - 48.dp else maxWidth
        val stopWidth = with(density) { (available.roundToPx() / slots).toDp() }
        // Leave room for two lines of Chinese at larger system text sizes.
        val lines = if (stopWidth.value < 69f * density.fontScale) 2 else 1
        LazyRow(Modifier.width(stopWidth * slots), state = scroller) {
            itemsIndexed(stops) { index, pin ->
                val name = stationName(pin, index, stops.lastIndex, vm.places)
                val endpoint = index == 0 || index == stops.lastIndex
                val marker = when (index) { 0 -> "起"; stops.lastIndex -> "终"; else -> index.toString() }
                val dist = positions?.getOrNull(index)?.let(::stopDistanceText)
                Column(Modifier.width(stopWidth).clip(RoundedCornerShape(4.dp))
                    .clickable(onClickLabel = "查看$name") { onStop(pin.point) }.padding(vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f).height(2.dp).background(if (index > 0) c.green else Color.Transparent))
                        Box(Modifier.size(24.dp).background(if (endpoint) c.green else c.pale, CircleShape),
                            contentAlignment = Alignment.Center) {
                            Text(marker, color = if (endpoint) c.onAccent else c.green,
                                style = TabularStyle, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                        Box(Modifier.weight(1f).height(2.dp)
                            .background(if (index < stops.lastIndex) c.green else Color.Transparent))
                    }
                    Text(name, Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 3.dp),
                        color = c.ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center, lineHeight = 17.sp, letterSpacing = 0.sp,
                        style = androidx.compose.material3.LocalTextStyle.current.copy(lineBreak = androidx.compose.ui.text.style.LineBreak.Heading),
                        minLines = lines, maxLines = lines, overflow = TextOverflow.Ellipsis)
                    Text(dist ?: "—", color = c.muted, style = TabularStyle, fontSize = 11.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (pages) {
            val forward = scroller.canScrollForward
            val target = if (forward) (scroller.firstVisibleItemIndex + slots).coerceAtMost(stops.size - slots) else 0
            IconButton(modifier = Modifier.align(Alignment.CenterEnd)
                .semantics { contentDescription = if (forward) "后续路点" else "返回起点" },
                onClick = { scope.launch { scroller.animateScrollToItem(target) } }) {
                Mark(if (forward) "chevronRight" else "chevronLeft", c.green, 18)
            }
        }
    }
}

internal fun offlinePartStatus(part: OfflinePart, active: Boolean): String = when {
    part.complete -> "已就绪"
    part.percent != null -> "${part.percent}%"
    part.count > 0 -> "${part.count} 项"
    part.bytes > 0 -> bytesLabel(part.bytes)
    active -> "准备中"
    else -> "未就绪"
}

internal fun OfflineStateKind.actionLabel(): String = when (this) {
    OfflineStateKind.IDLE -> "离线准备"
    OfflineStateKind.PREPARING -> "查看进度"
    OfflineStateKind.READY -> "离线数据"
    OfflineStateKind.NEEDS_WIFI -> "等 Wi-Fi"
    OfflineStateKind.DEGRADED -> "待补齐"
    OfflineStateKind.LOW_SPACE -> "空间不足"
    OfflineStateKind.PAUSED -> "已暂停"
    OfflineStateKind.NEXT_BATCH -> "下一批"
    OfflineStateKind.INTERRUPTED -> "准备中断"
}

@Composable
internal fun OfflinePair(state: OfflineRouteState, modifier: Modifier = Modifier) {
    val c = Skin.current
    val active = state.kind == OfflineStateKind.PREPARING
    @Composable fun RowScope.Part(label: String, part: OfflinePart, running: Boolean) {
        val tint = if (part.complete) c.green else c.orange
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(label, color = c.ink, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.weight(1f))
                if (part.complete) Mark("check", tint, 14)
                Text(offlinePartStatus(part, running), color = tint, fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold, style = TabularStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            val percent = part.percent
            val bar = Modifier.fillMaxWidth().height(4.dp)
            when {
                percent != null -> LinearProgressIndicator(progress = { percent / 100f }, modifier = bar,
                    color = tint, trackColor = c.rule)
                running -> LinearProgressIndicator(modifier = bar, color = tint, trackColor = c.rule)
                else -> Box(bar.background(c.rule))
            }
        }
    }
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
        Part("路网", state.roads, active && !state.roads.complete)
        Part("底图", state.map, active && state.roads.complete && !state.map.complete)
    }
}

@Composable
internal fun SummitProfile(track: Track, small: Boolean, modifier: Modifier = Modifier) {
    val c = remember { WorkspaceLayout.SUMMIT.palette(dark = true) }
    CompositionLocalProvider(Skin provides c) {
        Column(modifier.fillMaxWidth().background(c.paper, RoundedCornerShape(10.dp)).padding(10.dp, 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val face = TabularStyle.copy(fontFamily = FontFamily.Monospace)
            val font = if (small) 14.sp else 17.sp
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                listOf(
                    (if (track.partialElevation) "已知最高" else "最高海拔") to
                        if (track.hasElevation) "${track.profile.maxHeight.roundToInt()} m" else "—",
                    (if (track.partialElevation) "已知爬升" else "爬升") to track.riseText(true),
                    (if (track.partialElevation) "已知下降" else "下降") to track.fallText(true)
                ).forEachIndexed { index, (label, value) ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(label, color = c.muted, fontSize = 11.sp)
                        Text(value, color = when (index) { 1 -> c.green; 2 -> c.orange; else -> c.ink },
                            fontSize = font, style = face, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                }
            }
            if (track.hasElevation) {
                ElevationRibbon(track, if (small) 24.dp else 42.dp, showRange = false)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("0 km", color = c.muted, style = face, fontSize = 11.sp)
                    if (track.partialElevation) Text("灰线为估算", color = c.muted, fontSize = 11.sp)
                    Text("${track.km} km", color = c.muted, style = face, fontSize = 11.sp)
                }
            } else Text("全程 ${track.km} km · 暂无海拔数据", color = c.muted, fontSize = 13.sp)
        }
    }
}

@Composable
internal fun DeviceLine(vm: Planner, modifier: Modifier = Modifier) {
    val c = Skin.current
    val connected = LinkCopy.isConnectedDot(vm.linkState)
    val name = vm.pairedDesktop?.name.orEmpty().ifBlank { "电脑" }
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp))
        .background(c.pale).clickable { vm.showSyncSheet = true }.padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Mark("desktop", c.green, 20)
        Text(name, Modifier.weight(1f), color = c.ink, fontWeight = FontWeight.SemiBold,
            fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(LinkCopy.statusShort(vm.linkState), color = if (connected) c.green else c.muted,
            fontSize = 12.sp, maxLines = 1)
        if (connected) {
            Mark("swap", c.green, 18)
            Text("本机", color = c.ink, fontSize = 14.sp)
        } else {
            val action = if (vm.pairedDesktop == null) "扫码连接" else "管理连接"
            Text(action, color = c.green, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        }
        Mark("chevronRight", c.green, 15)
    }
}

@Composable
internal fun RouteOverview(vm: Planner, native: NativeMap, track: Track, small: Boolean, open: () -> Unit) {
    val layout = LocalWorkspace.current
    val openDetails = Modifier.clickable(onClickLabel = "路线详情", onClick = open)
    when (layout) {
        WorkspaceLayout.ATLAS -> Unit
        WorkspaceLayout.ROADBOOK -> StopSequence(vm, track, native::focusStop)
        WorkspaceLayout.SUMMIT -> SummitProfile(track, small, openDetails)
        WorkspaceLayout.EXPEDITION -> OfflinePair(vm.offlineState)
        WorkspaceLayout.RELAY -> DeviceLine(vm)
        WorkspaceLayout.CLASSIC -> Unit
    }
}

@Composable
internal fun OverviewActions(
    vm: Planner, native: NativeMap, track: Track, flip: (Boolean) -> Unit, clear: () -> Unit
) {
    val c = Skin.current
    val layout = LocalWorkspace.current
    val ready = vm.initialized && !vm.working
    val issue = vm.hasRouteIssue() && !vm.working
    val send = { vm.sharing = true }
    val open = { flip(true) }
    val (icon, action, tap) = when {
        issue -> Triple("warning", "修改未完成", open)
        layout == WorkspaceLayout.ROADBOOK -> Triple("list", if (vm.canEdit) "管理路点" else "查看路点", open)
        layout == WorkspaceLayout.EXPEDITION ->
            Triple("disk", vm.offlineState.kind.actionLabel(), { vm.showOfflineDetails = true })
        layout == WorkspaceLayout.SUMMIT -> Triple("summit", "查看海拔", open)
        else -> Triple("send", "发送至码表", send)
    }
    val fullExport = layout == WorkspaceLayout.ATLAS || layout == WorkspaceLayout.RELAY
    Row(Modifier.fillMaxWidth().padding(top = if (layout == WorkspaceLayout.ATLAS) 0.dp else 5.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (layout == WorkspaceLayout.ATLAS && !issue) {
            Column(Modifier.weight(1f).heightIn(min = 48.dp).clickable(onClickLabel = "展开路线详情", onClick = open),
                verticalArrangement = Arrangement.Center) {
                val label = if (track.partialElevation) "已知爬升" else "爬升"
                Text("$label ${track.riseText()}", color = c.green,
                    style = TabularStyle, fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("共 ${vm.data.plan.legCount} 段", color = c.muted, fontSize = 12.sp, maxLines = 1)
            }
        }
        val buttonWidth = if (layout == WorkspaceLayout.ATLAS && !issue) Modifier.widthIn(min = 104.dp)
            else Modifier.weight(1f)
        Button(onClick=tap, enabled=ready, shape = RoundedCornerShape(10.dp),
            contentPadding = PaddingValues(horizontal=10.dp), modifier=buttonWidth.heightIn(min=48.dp)) {
            Mark(icon, LocalContentColor.current, 18)
            Spacer(Modifier.width(6.dp))
            Text(action, fontSize=14.sp,fontWeight=FontWeight.SemiBold,maxLines=1,overflow=TextOverflow.Ellipsis)
        }
        if (!fullExport || issue) DrawingTool("发送至码表", "send", ready, tint = c.green, onClick = send)
        MapMore(vm, native, false, flip, clear)
    }
}
