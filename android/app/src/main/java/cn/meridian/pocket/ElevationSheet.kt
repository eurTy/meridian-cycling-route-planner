package cn.meridian.pocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.*

/** Maps slope grade % to a legible cycling profile stroke color. */
internal fun gradeColor(gradePct: Double?, fallback: Color, unknownColor: Color): Color {
    val g = gradePct ?: return unknownColor
    val absG = abs(g)
    return when {
        absG >= 12.0 -> Color(0xFFDC2626) // extreme steep
        absG >= 8.0 -> Color(0xFFEA580C)  // steep
        absG >= 4.0 -> Color(0xFFF59E0B)  // moderate climb
        else -> fallback
    }
}

/**
 * Collapsible interactive elevation & slope profile sheet aligned with desktop `ElevationChart.tsx`.
 * - Strictly preserves missing elevations as `null` (never coerces missing heights to 0).
 * - Supports both touch drag and simulator mouse hover/drag to scrub the native map cursor.
 * - Highlights steep bands & focused risk spans and shows estimated/unknown-grade edges in muted gray.
 */
@Composable
internal fun ElevationSheet(
    track: Track,
    compact: Boolean,
    oldTrack: Track? = null,
    focusedRisk: RouteRisk? = null,
    dismissedKeys: Set<String> = emptySet(),
    onFocusRisk: ((RouteRisk) -> Unit)? = null,
    onDismissRisk: ((RouteRisk) -> Unit)? = null,
    onClearFocusedRisk: (() -> Unit)? = null,
    onMarkHere: ((Double) -> Unit)? = null,
    onHover: (Double?) -> Unit
) {
    val c = Skin.current
    val g = Glass.current
    var expanded by remember { mutableStateOf(true) }
    var scrubFraction by remember(track) { mutableStateOf<Double?>(null) }
    DisposableEffect(track) { onDispose { onHover(null) } }

    val knownHeights = remember(track, oldTrack) {
        (track.nodes + oldTrack?.nodes.orEmpty()).mapNotNull { it.height }
    }
    val hasElevation = knownHeights.isNotEmpty()
    val steepBands = remember(track, dismissedKeys) {
        track.risks.filter { it.kind == "steep" && it.dismissKey !in dismissedKeys }
    }

    val low = knownHeights.minOrNull() ?: 0.0
    val span = max(3.0, (knownHeights.maxOrNull() ?: 0.0) - low)
    val unknownColor = c.muted.copy(alpha = 0.55f)
    val baseColor = if (oldTrack != null) c.green else c.orange

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        // Collapsible header with steep badge & focused risk pill
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                .clickable { expanded = !expanded }
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                "海拔与坡度",
                color = c.ink,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold
            )
            if (!track.complete) {
                Text(
                    if (hasElevation) "部分缺测" else "无海拔数据",
                    color = c.muted,
                    fontSize = 10.sp,
                    modifier = Modifier
                        .background(g.slotBg, RoundedCornerShape(4.dp))
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                )
            }
            if (steepBands.isNotEmpty()) {
                val first = steepBands.first()
                Row(
                    Modifier
                        .clip(RoundedCornerShape(99.dp))
                        .background(Color(0x22EA580C))
                        .clickable { onFocusRisk?.invoke(first) }
                        .padding(horizontal = 6.dp, vertical = 1.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Box(Modifier.size(5.dp).background(Color(0xFFEA580C), CircleShape))
                    Text(
                        "陡坡 ${steepBands.size}",
                        color = Color(0xFFEA580C),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        style = TabularStyle
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            if (hasElevation) {
                Text(
                    "${low.roundToInt()}–${(knownHeights.maxOrNull() ?: low).roundToInt()} m",
                    color = c.muted,
                    fontSize = 10.sp,
                    style = TabularStyle
                )
            }
            Mark(if (expanded) "chevronUp" else "chevronDown", c.muted, 14)
        }

        if (focusedRisk != null) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0x1FEA580C))
                    .padding(horizontal = 6.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    "${focusedRisk.label} · ${String.format(Locale.US, "%.1f–%.1f km", focusedRisk.startDistM / 1000.0, focusedRisk.endDistM / 1000.0)}",
                    color = c.ink,
                    fontSize = 10.5.sp,
                    style = TabularStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (onDismissRisk != null) {
                    Text(
                        "忽略",
                        color = c.muted,
                        fontSize = 10.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .clickable { onDismissRisk(focusedRisk) }
                            .padding(horizontal = 4.dp, vertical = 1.dp)
                    )
                }
                if (onClearFocusedRisk != null) {
                    Box(
                        Modifier
                            .size(18.dp)
                            .clip(CircleShape)
                            .clickable { onClearFocusedRisk() },
                        contentAlignment = Alignment.Center
                    ) { Mark("close", c.muted, 11) }
                }
            }
        }

        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(),
            exit = shrinkVertically()
        ) {
            if (!hasElevation) {
                Text(
                    "此路线暂无测得高程（2D 轨迹不补零，累计爬升以 — 显示）",
                    color = c.muted,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    val dashedEffect = remember { PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f) }
                    Canvas(
                        Modifier
                            .fillMaxWidth()
                            .height(if (compact) 54.dp else 76.dp)
                            .semantics { contentDescription = "海拔与坡度图，拖动或悬停查看沿途高度与坡度" }
                            .pointerInput(track) {
                                fun updateAt(x: Float?) {
                                    val next = x?.let { (it / size.width.coerceAtLeast(1)).toDouble().coerceIn(0.0, 1.0) }
                                    scrubFraction = next
                                    onHover(next)
                                }
                                awaitPointerEventScope {
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val pos = event.changes.firstOrNull()?.position
                                        when (event.type) {
                                            PointerEventType.Move, PointerEventType.Enter, PointerEventType.Press -> {
                                                if (pos != null) updateAt(pos.x)
                                            }
                                            PointerEventType.Exit -> updateAt(null)
                                            else -> {}
                                        }
                                    }
                                }
                            }
                            .pointerInput(track) {
                                fun updateAt(x: Float?) {
                                    val next = x?.let { (it / size.width.coerceAtLeast(1)).toDouble().coerceIn(0.0, 1.0) }
                                    scrubFraction = next
                                    onHover(next)
                                }
                                detectTapGestures(onTap = { updateAt(it.x) })
                            }
                            .pointerInput(track) {
                                fun updateAt(x: Float?) {
                                    val next = x?.let { (it / size.width.coerceAtLeast(1)).toDouble().coerceIn(0.0, 1.0) }
                                    scrubFraction = next
                                    onHover(next)
                                }
                                detectHorizontalDragGestures(
                                    onDragStart = { updateAt(it.x) },
                                    onDragEnd = { updateAt(null) },
                                    onDragCancel = { updateAt(null) }
                                ) { change, _ ->
                                    change.consume()
                                    updateAt(change.position.x)
                                }
                            }
                    ) {
                        val w = size.width
                        val h = size.height
                        val totalM = track.meters.coerceAtLeast(1.0)
                        // Grid lines
                        for (i in 1..3) {
                            drawLine(c.rule.copy(alpha = 0.6f), Offset(0f, h * i / 4f), Offset(w, h * i / 4f), 1f)
                        }
                        // Steep risk bands
                        for (band in steepBands) {
                            val x0 = (band.startDistM / totalM * w).toFloat().coerceIn(0f, w)
                            val x1 = (band.endDistM / totalM * w).toFloat().coerceIn(x0 + 2f, w)
                            drawRect(Color(0x1FEA580C), Offset(x0, 0f), androidx.compose.ui.geometry.Size(x1 - x0, h))
                        }
                        // Focused risk span overlay
                        if (focusedRisk != null) {
                            val x0 = (focusedRisk.startDistM / totalM * w).toFloat().coerceIn(0f, w)
                            val x1 = (focusedRisk.endDistM / totalM * w).toFloat().coerceIn(x0 + 3f, w)
                            val fc = if (focusedRisk.kind == "contraflow" || focusedRisk.access == "prohibited") Color(0x38DC2626) else Color(0x38EA580C)
                            drawRect(fc, Offset(x0, 0f), androidx.compose.ui.geometry.Size(x1 - x0, h))
                        }
                        // Previous route comparison (during bend preview)
                        if (oldTrack != null && oldTrack.meters > 0.0) {
                            var prev: Offset? = null
                            for ((i, n) in oldTrack.nodes.withIndex()) {
                                val next = n.height?.let {
                                    Offset(
                                        (oldTrack.along[i] / oldTrack.meters * w).toFloat(),
                                        h * (0.86f - 0.72f * ((it - low) / span).toFloat())
                                    )
                                }
                                if (i !in oldTrack.unknownEdges && next != null) {
                                    prev?.let { drawLine(c.orange.copy(alpha = 0.50f), it, next, 1.5.dp.toPx(), pathEffect = dashedEffect) }
                                }
                                prev = next
                            }
                        }
                        // Soft gradient fill per contiguous measured segment
                        val fillBrush = Brush.verticalGradient(listOf(baseColor.copy(alpha = 0.24f), baseColor.copy(alpha = 0.02f)))
                        var fillPath = Path()
                        var fillStartX: Float? = null
                        var fillLastX = 0f
                        fun flushFill() {
                            if (fillStartX == null) return
                            fillPath.lineTo(fillLastX, h)
                            fillPath.lineTo(fillStartX!!, h)
                            fillPath.close()
                            drawPath(fillPath, fillBrush)
                            fillStartX = null
                            fillPath = Path()
                        }
                        track.nodes.forEachIndexed { i, p ->
                            if (i in track.unknownEdges || p.height == null) {
                                flushFill()
                            } else {
                                val x = (w * track.along[i] / totalM).toFloat()
                                val y = h * (0.86f - 0.72f * ((p.height - low) / span).toFloat())
                                if (fillStartX == null) { fillStartX = x; fillPath.moveTo(x, y) }
                                else fillPath.lineTo(x, y)
                                fillLastX = x
                            }
                        }
                        flushFill()
                        // Grade-colored stroke edges (unknown edges dashed gray; null elevations leave clean gaps)
                        for (i in 1 until track.nodes.size) {
                            val a = track.nodes[i - 1]
                            val b = track.nodes[i]
                            val za = a.height ?: continue
                            val zb = b.height ?: continue
                            val x0 = (w * track.along[i - 1] / totalM).toFloat()
                            val y0 = h * (0.86f - 0.72f * ((za - low) / span).toFloat())
                            val x1 = (w * track.along[i] / totalM).toFloat()
                            val y1 = h * (0.86f - 0.72f * ((zb - low) / span).toFloat())
                            val isUnknown = i in track.unknownEdges
                            val grade = computeEdgeGradePct(a, b, track.along[i] - track.along[i - 1], isUnknown)
                            val strokeCol = gradeColor(grade, baseColor, unknownColor)
                            drawLine(
                                color = strokeCol,
                                start = Offset(x0, y0),
                                end = Offset(x1, y1),
                                strokeWidth = if (isUnknown) 1.5.dp.toPx() else 2.0.dp.toPx(),
                                cap = StrokeCap.Round,
                                pathEffect = if (isUnknown) dashedEffect else null
                            )
                        }
                        // Scrub cursor
                        scrubFraction?.let { frac ->
                            val x = (frac * w).toFloat()
                            drawLine(c.ink, Offset(x, 0f), Offset(x, h), 1.8.dp.toPx())
                            val sample = track.at(frac)
                            sample.height?.let { z ->
                                val y = h * (0.86f - 0.72f * ((z - low) / span).toFloat())
                                drawCircle(Color.White, 4.5.dp.toPx(), Offset(x, y))
                                drawCircle(baseColor, 3.0.dp.toPx(), Offset(x, y))
                            }
                        }
                    }

                    // Bottom distance + live cursor readout
                    val readout = scrubFraction?.let { frac ->
                        val distKm = frac * track.meters / 1000.0
                        val pt = track.at(frac)
                        val eleText = pt.height?.let { "${it.roundToInt()} m" } ?: "—"
                        val step = 0.004
                        val pA = track.at((frac - step).coerceAtLeast(0.0))
                        val pB = track.at((frac + step).coerceAtMost(1.0))
                        val grade = computeEdgeGradePct(pA, pB, (min(1.0, frac + step) - max(0.0, frac - step)) * track.meters, false)
                        val gText = grade?.let { String.format(Locale.US, " · %+.1f%%", it) }.orEmpty()
                        String.format(Locale.US, "%.2f km · %s%s", distKm, eleText, gText)
                    } ?: String.format(Locale.US, "%.1f km", track.meters / 2000.0)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("0 km", fontSize = 10.sp, color = c.muted, style = TabularStyle)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(readout, fontSize = 10.sp, color = if (scrubFraction != null) c.ink else c.muted, fontWeight = if (scrubFraction != null) FontWeight.SemiBold else FontWeight.Normal, style = TabularStyle)
                            if (scrubFraction != null && onMarkHere != null) {
                                val fracNow = scrubFraction!!
                                Text(
                                    "标在此处",
                                    fontSize = 10.sp,
                                    color = c.green,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(c.green.copy(alpha = 0.12f))
                                        .clickable { onMarkHere(fracNow) }
                                        .padding(horizontal = 5.dp, vertical = 1.dp)
                                )
                            }
                        }
                        Text("${track.km} km", fontSize = 10.sp, color = c.muted, style = TabularStyle)
                    }
                }
            }
        }
    }
}
