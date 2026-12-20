package cn.meridian.pocket

import android.graphics.Paint
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.*

@Composable
internal fun Cartography(vm: Planner, native: NativeMap, cursor: Double?, modifier: Modifier, bottomPadding: Dp = 0.dp) {
    val c = Skin.current
    val edit = vm.editing
    var query by remember { mutableStateOf("") }
    var tried by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    LaunchedEffect(vm.showSearch) {
        if (vm.showSearch) {
            focusRequester.requestFocus()
            keyboard?.show()
        } else {
            focusManager.clearFocus()
            keyboard?.hide()
            tried = false
        }
    }

    fun closeSearch() {
        query = ""
        tried = false
        focusManager.clearFocus()
        keyboard?.hide()
        vm.cancelSearch()
    }

    fun runSearch() {
        if (query.isBlank()) return
        tried = true
        vm.search(query)
        keyboard?.hide()
    }

    Box(modifier.background(c.paper)) {
        AndroidView(factory = { native.view }, modifier = Modifier.fillMaxSize(), update = {
            native.plot(vm.data, edit, vm.preview, vm.focusRequest)
        })
        Markers(native, vm, cursor)

        // Desktop-style floating top search bar (inline BasicTextField + floating dropdown)
        if (!edit) {
            Surface(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .fillMaxWidth(),
                shape = shape,
                shadowElevation = 4.dp,
                color = c.paper.copy(alpha = 0.96f),
                border = BorderStroke(1.dp, c.rule.copy(alpha = 0.9f))
            ) {
                Row(
                    Modifier
                        .height(48.dp)
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        Modifier
                            .height(38.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(enabled = vm.initialized) { vm.about = true }
                            .padding(horizontal = 4.dp)
                            .semantics { contentDescription = "算路与隐私设置" },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier
                                .size(28.dp)
                                .background(c.green, RoundedCornerShape(8.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Mark("logo", MaterialTheme.colorScheme.onPrimary, 17)
                        }
                        Spacer(Modifier.width(5.dp))
                        val dotColor = when {
                            vm.privateMode -> Color(0xffb86b0f)
                            !vm.network || vm.policy.strict || vm.data.isolated -> c.muted
                            else -> c.green
                        }
                        Box(Modifier.size(6.dp).background(dotColor, CircleShape))
                    }

                    Spacer(Modifier.width(4.dp))
                    Box(Modifier.width(1.dp).height(20.dp).background(c.rule))
                    Spacer(Modifier.width(8.dp))

                    Row(
                        Modifier
                            .weight(1f)
                            .height(38.dp)
                            .clickable(enabled = vm.initialized) {
                                vm.showSearch = true
                                focusRequester.requestFocus()
                            },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Mark("search", c.muted, 16)
                        Spacer(Modifier.width(7.dp))
                        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                            if (query.isEmpty()) {
                                Text(
                                    "搜索地点或 经度,纬度",
                                    color = c.muted,
                                    fontSize = 13.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            BasicTextField(
                                value = query,
                                onValueChange = {
                                    query = it
                                    tried = false
                                    if (!vm.showSearch && vm.initialized) vm.showSearch = true
                                },
                                enabled = vm.initialized,
                                singleLine = true,
                                textStyle = TextStyle(color = c.ink, fontSize = 13.5.sp),
                                cursorBrush = SolidColor(c.green),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = { runSearch() }),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(focusRequester)
                                    .onFocusChanged { state ->
                                        if (state.isFocused && vm.initialized && !vm.showSearch) {
                                            vm.showSearch = true
                                        }
                                    }
                                    .semantics { contentDescription = "搜索地点" }
                            )
                        }
                    }

                    if (vm.showSearch) {
                        Box(
                            Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { closeSearch() }
                                .semantics { contentDescription = "关闭搜索" },
                            contentAlignment = Alignment.Center
                        ) {
                            Mark("close", c.muted, 17)
                        }
                    } else {
                        Box(
                            Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { vm.toggleTheme() }
                                .semantics { contentDescription = if (vm.dark) "日间模式" else "夜间模式" },
                            contentAlignment = Alignment.Center
                        ) {
                            Mark(if (vm.dark) "sun" else "moon", c.ink, 18)
                        }
                    }
                }
            }

            // Inline compact search dropdown directly under the top bar (no modal popup)
            if (vm.showSearch) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 66.dp, start = 12.dp, end = 12.dp)
                        .fillMaxWidth()
                        .heightIn(max = 260.dp),
                    shape = shape,
                    shadowElevation = 6.dp,
                    color = c.paper.copy(alpha = 0.98f),
                    border = BorderStroke(1.dp, c.rule)
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        if (vm.searching) {
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth().height(2.dp),
                                color = c.green,
                                trackColor = c.panel
                            )
                        }
                        when {
                            !tried && query.isBlank() -> {
                                Text(
                                    "输入地名或经度,纬度，按键盘搜索键查找",
                                    color = c.muted,
                                    fontSize = 12.5.sp,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
                                )
                            }
                            !tried && query.isNotBlank() -> {
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clickable { runSearch() }
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Mark("search", c.green, 16)
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        "搜索 “$query”",
                                        color = c.ink,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            vm.searching -> {
                                Text(
                                    "正在搜索…",
                                    color = c.muted,
                                    fontSize = 12.5.sp,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
                                )
                            }
                            vm.results.isEmpty() -> {
                                Text(
                                    "未找到匹配地点，请换个关键词或输入经度,纬度",
                                    color = c.muted,
                                    fontSize = 12.5.sp,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
                                )
                            }
                            else -> {
                                Column(Modifier.verticalScroll(rememberScrollState())) {
                                    vm.results.forEachIndexed { idx, r ->
                                        if (idx > 0) HorizontalDivider(color = c.rule.copy(alpha = 0.7f))
                                        Column(
                                            Modifier
                                                .fillMaxWidth()
                                                .clickable {
                                                    val hit = r
                                                    query = hit.label
                                                    tried = false
                                                    focusManager.clearFocus()
                                                    keyboard?.hide()
                                                    vm.cancelSearch()
                                                    native.center(hit.point)
                                                    vm.pending = hit
                                                }
                                                .padding(horizontal = 14.dp, vertical = 10.dp)
                                        ) {
                                            Text(
                                                r.label,
                                                color = c.ink,
                                                fontSize = 13.5.sp,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            val sub = r.detail.ifBlank { r.point.pair() }
                                            if (sub.isNotBlank()) {
                                                Text(
                                                    sub,
                                                    color = c.muted,
                                                    fontSize = 11.5.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                // Right-edge floating vertical tool stack (hidden while search dropdown is open)
                Column(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 68.dp, end = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MapToolButton("查看全线", "locate") { native.fit() }
                    MapToolButton("离线路网", "layers") { vm.library.visible = true }
                }
            }
        }

        // Crosshair + hint pill while editing bend
        if (edit) {
            Canvas(Modifier.size(48.dp).align(Alignment.Center)) {
                for ((color, width) in listOf(Color.White to 4.dp, c.ink to 2.dp)) {
                    drawCircle(color, 12.dp.toPx(), style = Stroke(width.toPx()))
                    for (i in listOf(-1, 1)) {
                        drawLine(color, center + Offset(i * 8.dp.toPx(), 0f), center + Offset(i * 20.dp.toPx(), 0f), width.toPx())
                        drawLine(color, center + Offset(0f, i * 8.dp.toPx()), center + Offset(0f, i * 20.dp.toPx()), width.toPx())
                    }
                }
                drawCircle(c.green, 4.dp.toPx())
            }
            Surface(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = bottomPadding + 16.dp),
                color = c.paper.copy(alpha = 0.95f),
                shadowElevation = 4.dp,
                shape = CircleShape,
                border = BorderStroke(1.dp, c.rule)
            ) {
                Text("平移地图，让准星对准目标道路", Modifier.padding(14.dp, 8.dp), color = c.ink, fontSize = 13.sp)
            }
        }

        // Toast / status banner below top island (hidden while search dropdown is open)
        val note = if (native.failed) "地图加载失败" else if (vm.missing.isNotEmpty() && !vm.editing) null else vm.message
        if (note != null && !vm.showSearch) {
            Surface(
                Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 68.dp, start = 12.dp, end = 64.dp)
                    .clickable { if (vm.missing.isNotEmpty()) vm.library.visible = true else vm.message = null },
                shape = shape,
                color = c.paper.copy(alpha = 0.96f),
                shadowElevation = 4.dp,
                border = BorderStroke(1.dp, c.rule)
            ) {
                Text(note, Modifier.padding(12.dp, 8.dp), color = c.ink, fontSize = 12.5.sp, maxLines = 3)
            }
        }
    }
}

@Composable
private fun MapToolButton(label: String, icon: String, tap: () -> Unit) {
    val c = Skin.current
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = c.paper.copy(alpha = 0.95f),
        shadowElevation = 3.dp,
        border = BorderStroke(1.dp, c.rule.copy(alpha = 0.9f)),
        modifier = Modifier
            .size(42.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = tap)
            .semantics { contentDescription = label }
    ) {
        Box(contentAlignment = Alignment.Center) { Mark(icon, c.ink, 18) }
    }
}

@Composable
private fun Markers(native: NativeMap, vm: Planner, cursor: Double?) {
    if (native.frame == 0) return
    val c = Skin.current
    val current = vm.current
    val other = (vm.data.other ?: vm.data.amap)?.line
    val hint = remember(current, other) {
        if (current == null || other == null) null else (1..38).map { other.at(it / 39.0) }.maxByOrNull { p ->
            current.nodes.minOf { p.distance(it) }
        }
    }
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER } }
    Box(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) {
            native.frame
            fun at(p: Place) = native.screen(p)?.let { Offset(it.x, it.y) } ?: Offset.Zero
            fun text(s: String, pos: Offset, col: Color, sz: Int, outline: Boolean) {
                paint.textSize = sz.dp.toPx(); paint.isFakeBoldText = true
                val base = pos.y - (paint.descent() + paint.ascent()) / 2
                if (outline) {
                    paint.color = c.paper.toArgb(); paint.style = Paint.Style.STROKE; paint.strokeWidth = 3.dp.toPx()
                    drawContext.canvas.nativeCanvas.drawText(s, pos.x, base, paint)
                }
                paint.style = Paint.Style.FILL; paint.color = col.toArgb()
                drawContext.canvas.nativeCanvas.drawText(s, pos.x, base, paint)
            }
            val cam = native.target()
            if (cam != null && cam.lat in 28.5..28.9 && cam.lon in 115.6..116.2) {
                for ((p, s) in DemoNames.all) text(s, at(p), c.muted, if (s == "南昌市") 16 else 12, true)
            }
            var number = 0
            vm.data.plan.pins.forEachIndexed { i, pin ->
                val pos = at(pin.point)
                if (pin.shape) {
                    drawCircle(c.ink, 11.dp.toPx(), pos)
                    drawCircle(c.paper, 9.dp.toPx(), pos)
                    drawCircle(c.green, 6.dp.toPx(), pos)
                } else {
                    val end = i == vm.data.plan.pins.lastIndex
                    val label = if (i == 0) "起" else if (end) "终" else (++number).toString()
                    drawCircle(Color.White, 13.dp.toPx(), pos)
                    drawCircle(if (i == 0) Color(0xff059669) else if (end) Color(0xffc23750) else Color(0xff27619c), 11.dp.toPx(), pos)
                    text(label, pos, Color.White, 12, false)
                }
            }
            val hover = vm.preview ?: current
            if (cursor != null && hover != null) {
                val pos = at(hover.at(cursor))
                drawCircle(Color.White, 9.dp.toPx(), pos); drawCircle(c.green, 6.dp.toPx(), pos)
            }
        }
        if (!vm.editing && hint != null && current != null && other != null) {
            val p = native.screen(hint)
            val d = LocalDensity.current.density
            if (p != null && p.x in 0f..native.view.width.toFloat() && p.y in 112 * d..native.view.height - 32 * d) {
                val dx = (p.x / d - 78).coerceIn(6f, max(6f, native.view.width / d - 162))
                val dy = p.y / d - 52
                Box(
                    Modifier
                        .offset(dx.dp, dy.dp)
                        .width(156.dp)
                        .heightIn(min = 48.dp)
                        .clickable { vm.swap() },
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = c.paper.copy(alpha = 0.96f),
                        shadowElevation = 4.dp,
                        modifier = Modifier.border(1.dp, c.rule, RoundedCornerShape(12.dp))
                    ) {
                        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Mark("swap", c.green, 16)
                            Text(" " + delta(current, other), color = c.ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}
