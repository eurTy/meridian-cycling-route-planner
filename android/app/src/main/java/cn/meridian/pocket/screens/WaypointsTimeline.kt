package cn.meridian.pocket

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

/** Cardless vertical timeline waypoints. Tap or long-press a leg pill to switch that leg's strategy. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun WorkbenchWaypoints(vm: Planner, native: NativeMap) {
    val c = Skin.current
    val g = Glass.current
    val plan = vm.data.plan
    var editingLeg by remember { mutableStateOf<Int?>(null) }
    val visIndices = remember(plan.pins) { plan.pins.indices.filterNot { plan.pins[it].shape } }
    val lastVisibleIndex = visIndices.lastOrNull() ?: -1

    Column(Modifier.fillMaxWidth()) {
        var viaNum = 0
        plan.pins.forEachIndexed { i, p ->
            val isLast = i == plan.pins.lastIndex
            val isFirst = i == 0
            val address = vm.places[bucket(p.point)]
            val shortCoord = String.format(Locale.US, "%.4f, %.4f", p.point.lon, p.point.lat)
            val title = p.label.ifBlank { address?.title ?: shortCoord }
            val sub = plan.portable?.regions?.get(p.point.pair())?.takeIf { it.isNotBlank() }
                ?: address?.subtitle?.takeIf { it.isNotBlank() }
            val legIdx = if (!p.shape) plan.pins.subList(0, i).count { !it.shape } else -1
            val visPos = visIndices.indexOf(i)
            val number = when {
                p.shape -> "改"
                isFirst -> "起"
                i == lastVisibleIndex -> "终"
                else -> (++viaNum).toString()
            }

            Column(Modifier.fillMaxWidth()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Min)
                        .clickable { native.center(p.point) },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier
                            .width(22.dp)
                            .fillMaxHeight(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(Modifier.fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(
                                Modifier
                                    .width(1.dp)
                                    .weight(1f)
                                    .background(if (!isFirst) g.hairline else Color.Transparent)
                            )
                            Box(
                                Modifier
                                    .size(20.dp)
                                    .background(
                                        when {
                                            p.shape -> c.pale
                                            isFirst -> Color(0xFF29866B)
                                            i == lastVisibleIndex -> Color(0xFFCE5261)
                                            else -> g.slotBg
                                        },
                                        CircleShape
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    number,
                                    color = when {
                                        p.shape -> c.green
                                        isFirst || i == lastVisibleIndex -> Color.White
                                        else -> c.ink
                                    },
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    style = TabularStyle
                                )
                            }
                            Box(
                                Modifier
                                    .width(1.dp)
                                    .weight(1f)
                                    .background(if (!isLast) g.hairline else Color.Transparent)
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                        Text(
                            title,
                            color = c.ink,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium,
                            style = TabularStyle,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (sub != null) {
                            Text(
                                sub,
                                color = c.muted,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    if (vm.canEdit) {
                        if (!p.shape && vm.current != null && !isLast) {
                            Box(
                                Modifier
                                    .size(26.dp)
                                    .clip(CircleShape)
                                    .clickable { vm.setManualProgressAt(p.point) }
                                    .semantics { contentDescription = "设为当前位置" },
                                contentAlignment = Alignment.Center
                            ) {
                                Mark(
                                    "locate",
                                    if (vm.rideProgress.manualAnchor && vm.rideProgress.currentLegIndex == legIdx && vm.rideProgress.status != RideStatus.IDLE) c.green
                                    else c.muted.copy(alpha = 0.72f),
                                    13
                                )
                            }
                        }
                        if (p.shape) {
                            Box(
                                Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .clickable { vm.changePin(i, true) }
                                    .semantics { contentDescription = "转为正式途经点" },
                                contentAlignment = Alignment.Center
                            ) { Mark("plus", c.green, 14) }
                        } else {
                            if (visPos > 0) {
                                Box(
                                    Modifier
                                        .size(26.dp)
                                        .clip(CircleShape)
                                        .clickable { vm.reorderPin(i, visIndices[visPos - 1]) }
                                        .semantics { contentDescription = "上移路点" },
                                    contentAlignment = Alignment.Center
                                ) { Mark("chevronUp", c.muted, 14) }
                            }
                            if (visPos in 0 until visIndices.lastIndex) {
                                Box(
                                    Modifier
                                        .size(26.dp)
                                        .clip(CircleShape)
                                        .clickable { vm.reorderPin(i, visIndices[visPos + 1]) }
                                        .semantics { contentDescription = "下移路点" },
                                    contentAlignment = Alignment.Center
                                ) { Mark("chevronDown", c.muted, 14) }
                            }
                        }
                        Box(
                            Modifier
                                .size(26.dp)
                                .clip(CircleShape)
                                .clickable { vm.changePin(i, false) }
                                .semantics { contentDescription = "删除路点" },
                            contentAlignment = Alignment.Center
                        ) { Mark("trash", c.muted, 13) }
                    }
                }

                if (!p.shape && i < lastVisibleIndex && legIdx in 0 until plan.legCount) {
                    val legMode = plan.modeOf(legIdx)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Min),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(Modifier.width(22.dp).fillMaxHeight(), contentAlignment = Alignment.Center) {
                            Box(Modifier.width(1.dp).fillMaxHeight().background(g.hairline))
                        }
                        Spacer(Modifier.width(8.dp))
                        Row(
                            Modifier.padding(bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                "第 ${legIdx + 1} 段 · ${legMode.title} ▾",
                                color = c.muted,
                                fontSize = 11.sp,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(5.dp))
                                    .border(1.dp, g.hairline, RoundedCornerShape(5.dp))
                                    .combinedClickable(
                                        enabled = vm.canEdit && !vm.editing,
                                        onClick = { editingLeg = if (editingLeg == legIdx) null else legIdx },
                                        onLongClick = { editingLeg = legIdx }
                                    )
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                            if (editingLeg == legIdx) {
                                for (s in Strategy.entries) {
                                    Text(
                                        s.title,
                                        fontSize = 11.sp,
                                        fontWeight = if (s == legMode) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (s == legMode) c.green else c.muted,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .clickable { editingLeg = null; vm.legStrategy(legIdx, s) }
                                            .padding(horizontal = 4.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }
                    }
                }
                if (!isLast) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 30.dp)
                            .height(1.dp)
                            .background(g.hairline)
                    )
                }
            }
        }
    }
}
