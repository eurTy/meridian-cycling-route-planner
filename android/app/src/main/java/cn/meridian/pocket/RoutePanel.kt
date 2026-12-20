package cn.meridian.pocket

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlin.math.*

@Composable
internal fun Controls(
    vm: Planner,
    native: NativeMap,
    compact: Boolean,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    openBook: () -> Unit,
    openGpx: () -> Unit,
    sideMode: Boolean = false,
    hover: (Double?) -> Unit
) {
    val c = Skin.current
    val current = vm.current
    val active = vm.preview ?: current
    val ready = !vm.working && vm.initialized
    val showBody = sideMode || expanded
    var hideTip by remember { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxWidth()
            .then(if (sideMode) Modifier.fillMaxHeight() else Modifier)
            .background(c.paper.copy(alpha = if (sideMode) 0.98f else 0.97f))
    ) {
        // Subtle grab handle on portrait sheet (tap toggles expand/collapse)
        if (!sideMode) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpand)
                    .padding(top = 8.dp, bottom = 2.dp)
                    .semantics { contentDescription = if (expanded) "收起面板" else "展开路点与设置" },
                contentAlignment = Alignment.Center
            ) {
                Box(
                    Modifier
                        .width(36.dp)
                        .height(4.dp)
                        .background(c.rule, CircleShape)
                )
            }
        }

        // Workbench Header
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 46.dp)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                if (vm.editing) "改道预览" else vm.data.plan.title,
                Modifier
                    .weight(1f)
                    .clickable(enabled = !sideMode && !vm.editing, onClick = onToggleExpand),
                color = c.ink,
                fontWeight = FontWeight.Bold,
                fontSize = 17.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (vm.working) {
                CircularProgressIndicator(Modifier.size(15.dp), color = c.green, strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
            }
            if (vm.editing) {
                Text(
                    if (vm.preview != null && current != null) delta(current, vm.preview!!)
                    else if (vm.working) "求解中" else "保留原线",
                    color = c.green,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp
                )
            } else {
                Text(
                    vm.status,
                    color = if (vm.privateMode) Color(0xffb86b0f) else c.muted,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(enabled = vm.initialized) { vm.about = true }
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                )
                if (!sideMode) {
                    Spacer(Modifier.width(2.dp))
                    Box(
                        Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onToggleExpand)
                            .semantics { contentDescription = if (expanded) "收起面板" else "展开路点面板" },
                        contentAlignment = Alignment.Center
                    ) {
                        Mark(if (expanded) "chevronDown" else "chevronUp", c.muted, 17)
                    }
                }
            }
        }

        // Scrollable Body
        Column(
            Modifier
                .fillMaxWidth()
                .then(if (sideMode || expanded) Modifier.weight(1f) else Modifier)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!vm.canEdit) {
                Text(
                    vm.readOnly ?: "长路书可查看和导出，编辑前请在原端拆分",
                    color = c.muted,
                    fontSize = 12.sp
                )
            }

            // Desktop-style 3-segment inline strategy selector (no popup sheet needed)
            if (!vm.editing) {
                StrategySegmentControl(vm)
            }

            if (vm.missing.isNotEmpty() && active != null) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = c.panel,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, c.rule, RoundedCornerShape(10.dp))
                        .clickable { vm.library.tab = 0; vm.library.visible = true }
                ) {
                    Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("缺少路网 ${vm.missing.first()}", Modifier.weight(1f), color = c.ink, fontSize = 12.sp)
                        Text("下载 / 导入", color = c.green, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            if (active == null) {
                val count = vm.data.plan.pins.size
                Text(
                    when {
                        !vm.initialized || !vm.readyTiles && !vm.working && count >= 2 -> "正在准备本地路网…"
                        vm.working -> "正在计算 $count 个路点"
                        count == 0 -> "长按地图或点击顶部搜索栏设置起点"
                        count == 1 -> "起点已设置，继续长按地图选择终点"
                        else -> vm.message ?: "尚未接通，请调整路点"
                    },
                    color = c.muted,
                    fontSize = 13.sp,
                    maxLines = 2
                )
                if (vm.initialized && count == 0 && vm.library.sizes.isEmpty() && !hideTip) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .background(c.pale, RoundedCornerShape(12.dp))
                            .border(1.dp, c.green.copy(alpha = 0.2f), RoundedCornerShape(12.dp))
                            .padding(10.dp)
                    ) {
                        Text(
                            "首次使用指引：下载当前区域 .rd5 路网后，即可在飞行模式下纯离线算路。",
                            color = c.ink,
                            fontSize = 12.sp
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(
                                onClick = { hideTip = true },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) { Text("知道了", fontSize = 12.sp) }
                            TextButton(
                                onClick = { vm.library.tab = 0; vm.library.visible = true },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) { Text("去下载路网", fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
                        }
                    }
                }
                if (vm.missing.isNotEmpty()) {
                    Button(
                        onClick = { vm.library.tab = 0; vm.library.visible = true },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().height(38.dp)
                    ) { Text("下载 / 导入缺失路网", fontSize = 13.sp) }
                } else if (count > 1) {
                    OutlinedButton(
                        onClick = vm::retry,
                        enabled = ready,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().height(38.dp)
                    ) { Text("重新算路", fontSize = 13.sp) }
                }
            } else {
                // Bare clean 3-column metrics (no outer bordered card)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 2.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Metric(active.km, "km", "总里程", compact)
                    Metric(if (active.complete) active.ascent.toString() else "—", "m", "累计爬升", compact)
                    Metric(if (active.complete) active.descent.toString() else "—", "m", "累计下降", compact)
                }

                if (active.nodes.any { it.height != null }) {
                    Profile(active, compact || !showBody, if (vm.preview != null) current else null, hover)
                } else {
                    Text("此路线暂无海拔数据", color = c.muted, fontSize = 12.sp)
                }
            }

            // Inline Desktop-style Waypoints & Per-Leg Strategy Section (no modal required!)
            if (showBody && !vm.editing) {
                HorizontalDivider(color = c.rule)
                WorkbenchWaypoints(vm, native)
                HorizontalDivider(color = c.rule)
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FlatLink("打开路书") { openBook() }
                    FlatLink("导入GPX") { openGpx() }
                    FlatLink("本机副本") { vm.listCopies() }
                    FlatLink("示例") { vm.demo() }
                    FlatLink("新建") { vm.reset() }
                }
            }
        }

        // Fixed Single-Row Action Footer (top hairline divider only, no 4-sided border)
        HorizontalDivider(color = c.rule)
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 8.dp)
        ) {
            if (vm.editing) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = vm::cancel,
                        modifier = Modifier.weight(1f).height(40.dp),
                        shape = RoundedCornerShape(10.dp)
                    ) { Text("取消") }
                    Button(
                        enabled = ready && vm.preview != null && vm.center == vm.preview?.via,
                        onClick = vm::adopt,
                        modifier = Modifier.weight(1.3f).height(40.dp),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Mark("check", MaterialTheme.colorScheme.onPrimary, 17)
                        Text(" 采用改道", fontWeight = FontWeight.SemiBold)
                    }
                }
            } else if (active != null) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    FooterTool("换线", "swap", ready && vm.readOnly == null && (vm.data.other != null || vm.data.amap != null)) { vm.swap() }
                    FooterTool("改道", "edit", ready && vm.canEdit) { native.target()?.let(vm::edit) }
                    FooterTool("撤销", "undo", vm.canUndo, vm::undo)
                    Spacer(Modifier.width(4.dp))
                    Box(
                        Modifier
                            .weight(1.35f)
                            .height(38.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (ready && vm.readOnly == null) c.green else c.green.copy(alpha = 0.45f))
                            .clickable(enabled = ready && vm.readOnly == null) { vm.sharing = true }
                            .semantics(mergeDescendants = true) { role = Role.Button },
                        contentAlignment = Alignment.Center
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Mark("export", MaterialTheme.colorScheme.onPrimary, 15)
                            Text(
                                " 导出",
                                color = MaterialTheme.colorScheme.onPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                        }
                    }
                }
            } else {
                Row(
                    Modifier.fillMaxWidth().height(34.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FlatLink("打开路书") { openBook() }
                    FlatLink("导入GPX") { openGpx() }
                    FlatLink("本机副本") { vm.listCopies() }
                    FlatLink("离线路网") { vm.library.visible = true }
                }
            }
        }
    }
}

@Composable
private fun StrategySegmentControl(vm: Planner) {
    val c = Skin.current
    val plan = vm.data.plan
    val enabled = vm.initialized && vm.canEdit && !vm.working
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(c.panel, RoundedCornerShape(9.dp))
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            for (s in Strategy.entries) {
                val active = !plan.isMixedStrategy && plan.mode == s
                Box(
                    Modifier
                        .weight(1f)
                        .height(30.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(if (active) c.paper else Color.Transparent)
                        .clickable(enabled = enabled) { vm.strategy(s) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        s.title,
                        fontSize = 12.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (active) c.green else if (enabled) c.muted else c.muted.copy(alpha = 0.5f),
                        maxLines = 1
                    )
                }
            }
        }
        if (plan.isMixedStrategy) {
            Text(
                "当前为混合策略（在下方路点列表可逐段调整；点上方按钮统一全部路段）",
                fontSize = 11.sp,
                color = c.muted
            )
        }
    }
}

@Composable
private fun WorkbenchWaypoints(vm: Planner, native: NativeMap) {
    val c = Skin.current
    val plan = vm.data.plan
    var name by remember(plan.title) { mutableStateOf(plan.title) }
    var editingLeg by remember { mutableStateOf<Int?>(null) }
    val lastVisibleIndex = plan.pins.indexOfLast { !it.shape }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(48) },
                modifier = Modifier.weight(1f),
                singleLine = true,
                textStyle = LocalTextStyle.current.copy(fontSize = 13.sp),
                label = { Text("路线名称", fontSize = 12.sp) }
            )
            OutlinedButton(
                enabled = vm.readOnly == null,
                onClick = { vm.rename(name) },
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
            ) { Text("保存", fontSize = 12.sp) }
        }

        if (plan.pins.isEmpty()) {
            Text("暂无路点。长按地图或点击顶部搜索栏添加。", color = c.muted, fontSize = 12.sp)
        } else {
            var index = 0
            plan.pins.forEachIndexed { i, p ->
                val address = vm.places[bucket(p.point)]
                val title = p.label.ifBlank { address?.title ?: p.point.pair() }
                val legIdx = if (!p.shape) plan.pins.subList(0, i).count { !it.shape } else -1
                val number = when { p.shape -> "改"; i == 0 -> "起"; i == plan.pins.lastIndex -> "终"; else -> (++index).toString() }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(c.panel.copy(alpha = 0.65f), RoundedCornerShape(10.dp))
                        .clickable { native.center(p.point) }
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier
                            .size(22.dp)
                            .background(
                                when {
                                    p.shape -> c.pale
                                    i == 0 -> Color(0xff059669)
                                    i == plan.pins.lastIndex -> Color(0xffc23750)
                                    else -> Color(0xff27619c)
                                },
                                CircleShape
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            number,
                            color = if (p.shape) c.green else Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(title, color = c.ink, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            plan.portable?.regions?.get(p.point.pair())
                                ?: address?.subtitle?.takeIf { it.isNotBlank() }
                                ?: if (title == p.point.pair()) "WGS-84" else p.point.pair(),
                            color = c.muted,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (vm.canEdit && p.shape) {
                        TextButton(
                            onClick = { vm.changePin(i, true) },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                        ) { Text("转途经", fontSize = 11.sp) }
                    }
                    if (vm.canEdit) {
                        TextButton(
                            onClick = { vm.changePin(i, false) },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                        ) { Text("删除", fontSize = 11.sp, color = c.muted) }
                    }
                }
                if (!p.shape && i < lastVisibleIndex && legIdx in 0 until plan.legCount) {
                    val legMode = plan.modeOf(legIdx)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 30.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(Modifier.width(1.5.dp).height(16.dp).background(c.rule))
                        Spacer(Modifier.width(8.dp))
                        TextButton(
                            enabled = vm.canEdit && !vm.editing,
                            onClick = { editingLeg = if (editingLeg == legIdx) null else legIdx },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                            modifier = Modifier.height(28.dp)
                        ) {
                            Text("第 ${legIdx + 1} 段 · ${legMode.title} ▾", color = c.green, fontSize = 11.5.sp)
                        }
                        if (editingLeg == legIdx) {
                            for (s in Strategy.entries) {
                                TextButton(
                                    onClick = { editingLeg = null; vm.legStrategy(legIdx, s) },
                                    contentPadding = PaddingValues(horizontal = 5.dp, vertical = 0.dp),
                                    modifier = Modifier.height(28.dp)
                                ) {
                                    Text(
                                        s.title,
                                        fontSize = 11.sp,
                                        fontWeight = if (s == legMode) FontWeight.Bold else FontWeight.Normal,
                                        color = if (s == legMode) c.green else c.muted
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        vm.data.amap?.let {
            AltChip(if (it.line.source == Provider.AMAP) "高德骑行" else "路网备选", it.line.km + " km", vm.readOnly == null) { vm.swap(it) }
        }
        vm.data.other?.let {
            AltChip(if (it.line.source == Provider.AMAP) "高德骑行" else "路网备选", it.line.km + " km", vm.readOnly == null) { vm.swap(it) }
        }
        if (vm.review.isNotBlank()) {
            Text("桥隧走向 · ${vm.review}", fontSize = 11.sp, color = c.muted)
        }

        if (vm.canEdit && plan.pins.size >= 2) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(34.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(c.panel)
                    .clickable { vm.retry() },
                contentAlignment = Alignment.Center
            ) {
                Text("重新算路", color = c.ink, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun AltChip(name: String, dist: String, editable: Boolean, onTap: () -> Unit) {
    val c = Skin.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(9.dp))
            .background(c.panel)
            .clickable(onClick = onTap)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("$name · $dist", Modifier.weight(1f), color = c.ink, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        Text(if (editable) "切换" else "只读", color = c.green, fontSize = 12.sp)
    }
}

@Composable
private fun FlatLink(label: String, onClick: () -> Unit) {
    val c = Skin.current
    Box(
        Modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = c.muted, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun Metric(v: String, u: String, title: String, compact: Boolean) {
    val c = Skin.current
    Column {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(v, color = c.ink, fontSize = if (compact) 19.sp else 22.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            Text(" $u", Modifier.padding(bottom = 2.dp), color = c.muted, fontSize = 11.sp)
        }
        Text(title, color = c.muted, fontSize = 11.sp)
    }
}

@Composable
private fun RowScope.FooterTool(text: String, icon: String, enabled: Boolean, onTap: () -> Unit) {
    val c = Skin.current
    Column(
        Modifier
            .weight(0.85f)
            .height(38.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, onClick = onTap)
            .semantics(mergeDescendants = true) { role = Role.Button },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        val color = if (enabled) c.ink else c.muted.copy(alpha = 0.4f)
        Mark(icon, color, 16)
        Text(text, color = color, fontSize = 10.5.sp, maxLines = 1)
    }
}

@Composable
private fun Profile(track: Track, compact: Boolean, old: Track?, hover: (Double?) -> Unit) {
    val c = Skin.current
    val chartColor = if (old != null) c.green else c.orange
    var f by remember(track) { mutableStateOf<Double?>(null) }
    DisposableEffect(track) { onDispose { hover(null) } }
    val levels = remember(track, old) { (track.nodes + old?.nodes.orEmpty()).mapNotNull { it.height } }
    val low = levels.minOrNull() ?: 0.0
    val range = max(3.0, (levels.maxOrNull() ?: 0.0) - low)
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(if (compact) 46.dp else 68.dp)
            .semantics { contentDescription = "海拔图，拖动查看沿途高度" }
            .pointerInput(track) {
                fun select(x: Float?) {
                    f = x?.let { (it / size.width).toDouble().coerceIn(0.0, 1.0) }
                    hover(f)
                }
                detectDragGestures(onDragStart = { select(it.x) }, onDragEnd = { select(null) }, onDragCancel = { select(null) }) { change, _ ->
                    change.consume()
                    select(change.position.x)
                }
            }
    ) {
        val h = size.height
        for (i in 1..3) drawLine(c.rule, Offset(0f, h * i / 4f), Offset(size.width, h * i / 4f), 1f)
        if (old != null) {
            var prev: Offset? = null
            for ((i, n) in old.nodes.withIndex()) {
                val next = n.height?.let { Offset((old.along[i] / old.meters * size.width).toFloat(), h * (.86f - .72f * ((it - low) / range).toFloat())) }
                if (i !in old.unknownEdges && next != null) prev?.let { drawLine(c.orange.copy(alpha = .55f), it, next, 1.7.dp.toPx()) }
                prev = next
            }
        }
        val fill = Brush.verticalGradient(listOf(chartColor.copy(alpha = .32f), chartColor.copy(alpha = .02f)))
        var a = Path(); var b = Path(); var first: Float? = null; var last = 0f
        fun flush() {
            if (first == null) return
            b.lineTo(last, h); b.lineTo(first!!, h); b.close()
            drawPath(b, fill); drawPath(a, chartColor, style = Stroke(1.8.dp.toPx(), join = StrokeJoin.Round))
            first = null; a = Path(); b = Path()
        }
        track.nodes.forEachIndexed { i, p ->
            if (i in track.unknownEdges) flush()
            val z = p.height
            if (z == null) flush()
            else {
                val x = (size.width * track.along[i] / track.meters).toFloat()
                val y = h * (.86f - .72f * ((z - low) / range).toFloat())
                if (first == null) { first = x; a.moveTo(x, y); b.moveTo(x, y) } else { a.lineTo(x, y); b.lineTo(x, y) }
                last = x
            }
        }
        flush()
        f?.let {
            val x = (it * size.width).toFloat()
            drawLine(c.ink, Offset(x, 0f), Offset(x, h), 2f)
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("0 km", fontSize = 10.sp, color = c.muted)
        Text(
            f?.let { String.format(java.util.Locale.US, "%.2f km · %s", it * track.meters / 1000, track.at(it).height?.let { z -> "${z.roundToInt()} m" } ?: "—") }
                ?: String.format(java.util.Locale.US, "%.1f", track.meters / 2000),
            fontSize = 10.sp,
            color = c.muted
        )
        Text(track.km + " km", fontSize = 10.sp, color = c.muted)
    }
}
