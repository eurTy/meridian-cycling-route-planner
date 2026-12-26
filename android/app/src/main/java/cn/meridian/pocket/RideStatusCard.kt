package cn.meridian.pocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

private fun fmtRideDist(m: Double): String =
    if (m >= 1000.0) String.format(Locale.US, "%.1f km", m / 1000.0)
    else "${m.toInt().coerceAtLeast(0)} m"

/**
 * Minimalist Peek "骑行下一阶段仪" shown when ride tracking or manual progress anchor is active.
 * Keeps cardless glass aesthetic with `tnum` metrics and 80%+ map visible.
 */
@Composable
internal fun RidePeekBar(vm: Planner) {
    val c = Skin.current
    val g = Glass.current
    val haptics = LocalHapticFeedback.current
    val p = vm.rideProgress
    val nextWp = p.nextWaypoint
    val canSkip = nextWp != null && nextWp.visibleIndex < vm.data.plan.legCount

    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            val badgeText = when {
                p.status == RideStatus.ARRIVED -> "已抵达"
                p.totalLegs > 0 -> "第 ${p.currentLegIndex + 1}/${p.totalLegs} 段"
                else -> "随行中"
            }
            val badgeColor = when (p.status) {
                RideStatus.OFF_ROUTE -> Color(0xFFDC2626)
                RideStatus.ARRIVED -> c.green
                else -> c.green
            }
            Text(
                badgeText,
                color = badgeColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                style = TabularStyle,
                modifier = Modifier
                    .background(badgeColor.copy(alpha = 0.13f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            )
            if (p.status == RideStatus.ARRIVED) {
                Text(
                    "已到达终点 · ${fmtRideDist(p.riddenM)}",
                    color = c.ink,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    style = TabularStyle,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            } else if (nextWp != null) {
                // Keep label truncatable while distance and ascent stay crisp & never clip.
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text(
                        "距${nextWp.label}",
                        color = c.muted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Text(
                        fmtRideDist(nextWp.remainingM),
                        color = c.ink,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        style = TabularStyle,
                        maxLines = 1
                    )
                    val ascText = nextWp.remainingAscentM?.let { "+${it} m" } ?: "—"
                    Text(
                        ascText,
                        color = c.muted,
                        fontSize = 11.5.sp,
                        style = TabularStyle,
                        maxLines = 1
                    )
                }
            } else {
                Text(
                    "余 ${fmtRideDist(p.remainingM)}",
                    color = c.ink,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    style = TabularStyle,
                    modifier = Modifier.weight(1f)
                )
            }

            if (p.status == RideStatus.OFF_ROUTE && vm.canEdit) {
                PeekTextAction("接回", Color(0xFFDC2626)) {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    vm.rejoinFromCurrent()
                }
            } else if (canSkip && vm.canEdit) {
                PeekTextAction("跳过", c.muted) { vm.skipNextWaypoint() }
            }
            if (p.manualAnchor && !vm.rideTrackingActive) {
                PeekTextAction("退出", c.muted) { vm.clearRideProgress() }
            }
        }

        val hint = buildString {
            val cue = p.nextCue
            val risk = p.nextRisk
            when {
                cue != null && risk != null && risk.remainingM < cue.remainingM ->
                    append("注意 ${fmtRideDist(risk.remainingM)} · ${risk.risk.label}")
                cue != null ->
                    append("前方 ${fmtRideDist(cue.remainingM)} · ${formatCueDisplayText(cue.cue.kind, cue.cue.text)}")
                risk != null ->
                    append("注意 ${fmtRideDist(risk.remainingM)} · ${risk.risk.label}")
                vm.locationStatus != null ->
                    append(vm.locationStatus)
            }
        }
        if (hint.isNotEmpty()) {
            val isRisk = p.nextRisk != null && (p.nextCue == null || p.nextRisk.remainingM < p.nextCue.remainingM)
            Text(
                hint,
                color = if (isRisk) Color(0xFFD97706) else c.muted,
                fontSize = 11.sp,
                style = TabularStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        } else if (p.status != RideStatus.ARRIVED) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(g.hairline))
        }
    }
}

/** Slim top floating glass pill shown when the rider deviates > 80 m for 3 consecutive fixes. */
@Composable
internal fun OffRouteBanner(
    vm: Planner,
    modifier: Modifier = Modifier
) {
    val p = vm.rideProgress
    if (p.status != RideStatus.OFF_ROUTE) return
    val c = Skin.current
    val haptics = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    GlassSurface(
        shape = CircleShape,
        elevation = 8.dp,
        strong = true,
        modifier = modifier
            .border(1.dp, Color(0x66DC2626), CircleShape)
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(Modifier.size(7.dp).background(Color(0xFFDC2626), CircleShape))
            Text(
                "已偏离路线 ${p.offRouteDistanceM.toInt()} m",
                color = c.ink,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                style = TabularStyle,
                maxLines = 1
            )
            if (vm.canEdit) {
                Text(
                    "接回下一站",
                    color = c.green,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .pressScale(interaction)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(interactionSource = interaction, indication = null) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            vm.rejoinFromCurrent()
                        }
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                )
            }
        }
    }
}
