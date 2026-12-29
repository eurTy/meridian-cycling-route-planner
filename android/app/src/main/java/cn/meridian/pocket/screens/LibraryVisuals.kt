package cn.meridian.pocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun LibraryBackdrop(content: @Composable BoxScope.() -> Unit) {
    val c = Skin.current
    if (LocalWorkspace.current != WorkspaceLayout.CLASSIC) {
        Box(Modifier.fillMaxSize().background(c.paper), content = content)
        return
    }
    val brush = remember(c) {
        Brush.linearGradient(listOf(
            lerp(c.panel, c.paper, .42f),
            lerp(c.panel, c.paper, .19f),
            lerp(c.panel, c.green, .022f)
        ))
    }
    Box(Modifier.fillMaxSize().background(brush), content = content)
}

@Composable
internal fun LibraryCard(
    focus: Boolean = false, modifier: Modifier = Modifier,
    banner: (@Composable RowScope.() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit
) {
    val c = Skin.current
    val g = Glass.current
    if (LocalWorkspace.current != WorkspaceLayout.CLASSIC) {
        Column(Modifier.fillMaxWidth().then(modifier)) {
            if (banner != null) Row(Modifier.fillMaxWidth().background(c.pale, RoundedCornerShape(6.dp))
                .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically, content = banner)
            Column(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp), content = content)
            Spacer(Modifier.fillMaxWidth().height(1.dp).background(c.rule))
        }
        return
    }
    val shape = RoundedCornerShape(if (focus) 13.dp else 11.dp)
    val glass = remember(c, focus) {
        val paper = c.paper.copy(alpha = .97f)
        if (focus) Brush.linearGradient(listOf(paper, lerp(paper, c.green, .02f)))
        else Brush.verticalGradient(listOf(paper, c.paper.copy(alpha = .86f)))
    }
    Column(
        Modifier.fillMaxWidth()
            .shadow(if (focus) 5.dp else 2.dp, shape, ambientColor = g.shadowAmbient, spotColor = g.shadowSpot)
            .clip(shape).background(glass)
            .border(1.dp, if (focus) c.green.copy(alpha = .76f) else g.hairline, shape)
            .then(modifier)
    ) {
        if (banner != null) Row(
            Modifier.fillMaxWidth().background(c.green.copy(alpha = .095f))
                .padding(horizontal = 13.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically, content = banner
        )
        Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 12.dp, top = 11.dp, bottom = 5.dp), content = content)
    }
}

@Composable
internal fun MiniatureTrack(points: FloatArray, modifier: Modifier = Modifier) {
    val c = Skin.current
    if (points.size < 4) return
    Box(
        modifier.clip(RoundedCornerShape(9.dp)).background(c.green.copy(alpha = .048f))
            .semantics { contentDescription = "轨迹缩略图" }.drawWithCache {
            var w = 0f
            var h = 0f
            for (i in points.indices step 2) {
                w = maxOf(w, points[i])
                h = maxOf(h, points[i + 1])
            }
            val pad = 7.dp.toPx()
            val scale = minOf((size.width - 2 * pad) / w.coerceAtLeast(.01f), (size.height - 2 * pad) / h.coerceAtLeast(.01f)).coerceAtLeast(0f)
            val dx = (size.width - w * scale) / 2
            val dy = (size.height - h * scale) / 2
            fun position(i: Int) = Offset(dx + points[i] * scale, dy + points[i + 1] * scale)
            val start = position(0)
            val end = position(points.lastIndex - 1)
            val path = Path().apply {
                moveTo(start.x, start.y)
                for (i in 2 until points.size step 2) {
                    val point = position(i)
                    lineTo(point.x, point.y)
                }
            }
            val shadow = Stroke(5.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            val stroke = Stroke(2.25.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            onDrawBehind {
                drawPath(path, c.green.copy(alpha = .095f), style = shadow)
                drawPath(path, c.green, style = stroke)
                drawCircle(c.paper, 5.dp.toPx(), start)
                drawCircle(c.green, 3.5.dp.toPx(), start)
                drawCircle(c.paper, 5.dp.toPx(), end)
                drawCircle(c.ink, 3.4.dp.toPx(), end)
                drawCircle(c.paper, 1.25.dp.toPx(), end)
            }
        }
    )
}

@Composable
internal fun LibraryAction(text: String, onClick: () -> Unit, primary: Boolean = false, icon: String? = null) {
    val c = Skin.current
    val fg = if (!primary) c.green else c.onAccent
    val shape = RoundedCornerShape(9.dp)
    Box(Modifier.heightIn(min = 48.dp).clip(shape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Row(
            Modifier.background(if (primary) c.green else Color.Transparent, shape)
                .padding(horizontal = if (primary) 14.dp else 4.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (icon != null) Mark(icon, fg, 15)
            Text(text, style = TabularStyle, color = fg, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

@Composable
internal fun LibraryNoResults(title: String, subtitle: String, icon: String = "logo") {
    val c = Skin.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Mark(icon, c.green, 36)
        Spacer(Modifier.height(14.dp))
        Text(title, color = c.ink, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(subtitle, color = c.muted, fontSize = 13.sp, lineHeight = 20.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

@Composable
internal fun LibraryLink(vm: Planner, onConnect: () -> Unit, modifier: Modifier) {
    val c = Skin.current
    val connected = LinkCopy.isConnectedDot(vm.linkState)
    val name = vm.pairedDesktop?.name.orEmpty()
    val text = when {
        vm.syncBusy -> "正在同步…"
        connected && name.isNotBlank() -> "已连接电脑 $name"
        vm.linkState is LinkState.Offline -> "电脑未在线"
        else -> LinkCopy.label(vm.linkState, name)
    }
    Row(
        modifier.heightIn(min = 48.dp).clip(CircleShape).clickable(onClick = onConnect),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.End
    ) {
        Row(Modifier.background(if (connected) c.pale else c.panel, CircleShape)
            .border(.75.dp, if (connected) c.green.copy(alpha = .27f) else Glass.current.hairline, CircleShape)
            .padding(start = 9.dp, end = if (connected) 2.dp else 9.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Canvas(Modifier.size(7.dp)) { drawCircle(if (connected) c.green else c.muted.copy(alpha = .60f)) }
            Text(text, modifier = Modifier.weight(1f, fill = false).padding(vertical = 6.dp),
                style = TabularStyle, color = if (connected) c.green else c.muted, fontSize = 12.sp,
                fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (connected) Box(Modifier.size(30.dp).clip(CircleShape).clickable(enabled = !vm.syncBusy) {
                vm.syncNow()
            }.semantics { contentDescription = "立即同步" }, contentAlignment = Alignment.Center) {
                Mark("reverse", c.green, 15)
            }
        }
    }
}
