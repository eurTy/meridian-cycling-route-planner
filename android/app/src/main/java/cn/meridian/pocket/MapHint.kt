package cn.meridian.pocket

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.*
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.*

internal fun missingMapCaption(retry:Boolean, isolated:Boolean) = when {
    retry -> "底图未显示 · 重试"
    isolated -> "未缓存底图 · 仅本机"
    else -> "此处无底图 · 离线地图"
}

internal fun alternativeLabel(deltaMeters: Double, better: String?): String {
    if (!better.isNullOrBlank()) return better
    if (abs(deltaMeters) < 1) return "⇄ 备选路线"
    if (abs(deltaMeters) < 100) return String.format(Locale.US, "⇄ %+.0f m", deltaMeters)
    val distance = String.format(Locale.US, "%+.1f", deltaMeters / 1000)
    return "⇄ $distance km"
}

/** A touch target can cover the line, but never a marker, a control or another target. */
internal fun alternativeSlot(
    anchors: List<Offset>, viewport: IntSize, target: IntSize, blocked: List<Rect>, density: Float
): Rect? {
    val gap = 4f * density
    val w = target.width.toFloat()
    val h = target.height.toFloat()
    val maxLeft = viewport.width - gap - w
    if (maxLeft < gap || viewport.height < h + 2 * gap) return null
    val obstacles = blocked.map { it.inflate(gap) }
    fun slot(x: Float, y: Float): Rect? {
        if (x < gap || x > maxLeft || y < gap || y + h > viewport.height - gap) return null
        val left = x.roundToInt().toFloat()
        val top = y.roundToInt().toFloat()
        val rect = Rect(left, top, left + w, top + h)
        return rect.takeUnless { obstacles.any(rect::overlaps) }
    }
    for (p in anchors) {
        if (p.x !in 0f..viewport.width.toFloat() || p.y !in 0f..viewport.height.toFloat()) continue
        val x = (p.x - w / 2).coerceIn(gap, maxLeft)
        val y = p.y - h / 2
        val chosen = slot(x, p.y - h - gap) ?: slot(x, p.y + gap)
            ?: slot(p.x + gap, y) ?: slot(p.x - gap - w, y)
        if (chosen != null) return chosen
    }
    return null
}

/** Match both MapLibre symbols and the texture fallback, including an in-progress drag. */
internal fun NativeMap.markerBounds(): List<Rect> = buildList {
    fun marker(point: Place, radius: Float, minPixels: Float) {
        val p = wgs84ToScreen(point) ?: return
        val r = max(radius * density, minPixels) + density
        if (p.x + r < 0 || p.y + r < 0 || p.x - r > view.width || p.y - r > view.height) return
        add(Rect(p.x - r, p.y - r, p.x + r, p.y + r))
    }
    val plan = vm.data.plan
    forEachPinIcon(plan.pins, shouldShowBends()) { i, _ ->
        val pin = plan.pins[i]
        val point = if (i == draggedPinIndex) draggedPinPoint ?: pin.point else pin.point
        if (pin.shape) marker(point, 11f, 12f) else marker(point, 14f, 16f)
    }
    for (cue in plan.cues) marker(cue.point, 12f, 13f)
    vm.profileCursor?.let { fraction -> (vm.preview ?: vm.current)?.at(fraction)?.let { marker(it, 10f, 10f) } }
}

@Composable
internal fun AlternativeHint(vm: Planner, native: NativeMap, width: Int, height: Int) {
    val current = vm.current ?: return
    val other = (vm.data.other ?: vm.data.amap)?.line ?: return
    val candidates by produceState<List<Place>>(emptyList(), current, other) {
        value = emptyList()
        value = withContext(Dispatchers.Default) {
            if (current.nodes == other.nodes) return@withContext emptyList()
            val shape = overviewPoints(current.nodes, 1200)
            (1..38).map { other.at(it / 39.0) }.map { p -> p to shape.minOf { p.distance(it) } }
                .sortedByDescending { it.second }.map { it.first }
        }
    }
    if (native.cameraMoving || !native.mapReady || candidates.isEmpty()) return
    val anchors = remember(native.labelGeneration, native.activeCrs, candidates, width, height) {
        candidates.mapNotNull { native.wgs84ToScreen(it)?.let { p -> Offset(p.x, p.y) } }
    }
    val obstacles = native.labelObstacles.filterKeys { it != "alternative" }
    if ("card" !in obstacles || "heading" !in obstacles || "rail" !in obstacles) return
    val title = alternativeLabel(other.meters - current.meters, vm.betterRouteLabel)
    val style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp, lineHeight = 16.sp,
        fontWeight = FontWeight.SemiBold, color = Skin.current.ink)
    val density = LocalDensity.current
    val maxWidth = (width - 40 * density.density).roundToInt().coerceAtLeast(1)
    val textSize = rememberTextMeasurer().measure(title, style, constraints = Constraints(maxWidth = maxWidth)).size
    val target = with(density) {
        IntSize(textSize.width + 26.dp.roundToPx(), max(48.dp.roundToPx(), textSize.height + 16.dp.roundToPx()))
    }
    val slot = alternativeSlot(anchors, IntSize(width, height), target,
        obstacles.values + native.markerBounds(), density.density) ?: return
    Box(Modifier.absoluteOffset { IntOffset(slot.left.toInt(), slot.top.toInt()) }
        .size(with(density) { target.width.toDp() }, with(density) { target.height.toDp() })
        .avoidMapLabels(native, "alternative")
        .clickable(role = Role.Button, onClickLabel = "切换路线") { vm.swap() },
        contentAlignment = Alignment.Center) {
        GlassSurface(shape = CircleShape, elevation = 3.dp, strong = true) {
            Text(title, Modifier.padding(horizontal = 11.dp, vertical = 5.dp), style = style)
        }
    }
}
