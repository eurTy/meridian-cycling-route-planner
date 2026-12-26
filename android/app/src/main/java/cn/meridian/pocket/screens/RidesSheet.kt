package cn.meridian.pocket

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun formatRideDate(ms: Long): String {
    if (ms <= 0L) return "未知日期"
    return SimpleDateFormat("M 月 d 日 HH:mm", Locale.CHINA).format(Date(ms))
}

/**
 * Minimalist anti-slop "骑行记录" sheet (L2).
 * Reachable from Settings and `MyBooksSheet` tab toggle — adds zero clutter to L1 map.
 */
@Composable
internal fun RidesSheet(
    vm: Planner,
    openImport: () -> Unit
) {
    val c = Skin.current
    val g = Glass.current
    val haptics = LocalHapticFeedback.current
    var pendingDelete by remember { mutableStateOf<MeridianDb.RideRow?>(null) }

    LaunchedEffect(Unit) { vm.refreshRides() }

    Sheet("骑行记录", { vm.showRidesSheet = false }, opaque = true) {
        // Unified switch row: 我的路线 | 骑行记录 + single 导入 link
        Row(
            Modifier.fillMaxWidth().padding(bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                Modifier
                    .weight(1f)
                    .height(34.dp)
                    .background(g.slotBg, RoundedCornerShape(9.dp))
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(7.dp))
                        .clickable {
                            vm.showRidesSheet = false
                            vm.showMyBooks = true
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        "我的路线",
                        fontSize = 12.sp,
                        color = c.ink.copy(alpha = 0.78f),
                        maxLines = 1
                    )
                }
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(7.dp))
                        .background(g.emeraldFill),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        "骑行记录",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        maxLines = 1
                    )
                }
            }
            Text(
                "导入",
                color = c.green,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .heightIn(min = 40.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        vm.showRidesSheet = false
                        openImport()
                    }
                    .padding(horizontal = 10.dp, vertical = 8.dp)
            )
        }

        HorizontalDivider(color = g.hairline, thickness = 1.dp)

        if (vm.rides.isEmpty()) {
            Column(
                Modifier.fillMaxWidth().padding(vertical = 28.dp, horizontal = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("暂无骑行记录", color = c.ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text(
                    "从码表 App 分享或点击右上角导入骑行记录，连上电脑后自动同步到足迹",
                    color = c.muted,
                    fontSize = 12.sp
                )
            }
        } else {
            vm.rides.forEachIndexed { idx, row ->
                if (idx > 0) HorizontalDivider(color = g.hairline, thickness = 1.dp)
                RideListRow(
                    row = row,
                    onPreview = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        vm.previewingRide = row
                        vm.showRidesSheet = false
                    },
                    onDelete = { pendingDelete = row }
                )
            }
        }
    }

    pendingDelete?.let { row ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = g.glassStrongBg.copy(alpha = 1f),
            title = { Text("删除这条骑行记录？", color = c.ink, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "仅删除手机上的这条记录，不影响电脑上已经归档的足迹。",
                    color = c.muted,
                    fontSize = 13.sp
                )
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("取消", color = c.muted) }
            },
            confirmButton = {
                TextButton(onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    vm.deleteRide(row)
                    pendingDelete = null
                }) {
                    Text("删除", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold)
                }
            }
        )
    }
}

@Composable
private fun RideListRow(
    row: MeridianDb.RideRow,
    onPreview: () -> Unit,
    onDelete: () -> Unit
) {
    val c = Skin.current
    val interaction = remember { MutableInteractionSource() }
    val km = String.format(Locale.US, "%.1f km", row.distanceM / 1000.0)
    val dur = formatRideDuration(row.durationS)
    val asc = row.ascentM?.let { "+${it.toInt()} m" } ?: "—"
    val (syncText, syncTint) = when (row.syncState) {
        "synced" -> "已同步到电脑足迹" to c.green
        else -> "回家后自动同步到电脑" to c.muted
    }

    Row(
        Modifier
            .fillMaxWidth()
            .pressScale(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onPreview)
            .padding(vertical = 12.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    formatRideDate(row.startTimeMs.takeIf { it > 0L } ?: row.importedAtMs),
                    color = c.ink,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    row.sourceFormat.uppercase(Locale.US),
                    color = c.muted,
                    fontSize = 10.sp,
                    style = TabularStyle
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(km, color = c.ink, fontSize = 12.5.sp, fontWeight = FontWeight.Medium, style = TabularStyle)
                Text(dur, color = c.muted, fontSize = 12.sp, style = TabularStyle)
                Text(asc, color = c.muted, fontSize = 12.sp, style = TabularStyle)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Box(Modifier.size(5.dp).background(syncTint, CircleShape))
                Text(syncText, color = syncTint, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Box(
            Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onDelete)
                .semantics { contentDescription = "删除骑行记录" },
            contentAlignment = Alignment.Center
        ) {
            Mark("trash", c.muted, 16)
        }
    }
}

/** Slim top floating pill shown while previewing a ride history trajectory on the map. */
@Composable
internal fun RidePreviewBanner(
    vm: Planner,
    modifier: Modifier = Modifier
) {
    val row = vm.previewingRide ?: return
    val c = Skin.current
    val km = String.format(Locale.US, "%.1f km", row.distanceM / 1000.0)
    val dur = formatRideDuration(row.durationS)
    GlassSurface(
        shape = CircleShape,
        elevation = 8.dp,
        strong = true,
        modifier = modifier
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(Modifier.size(7.dp).background(Color(0xFF0EA5E9), CircleShape))
            Text(
                "$km · $dur",
                color = c.ink,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                style = TabularStyle,
                maxLines = 1
            )
            Text(
                "关闭",
                color = c.green,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { vm.previewingRide = null }
                    .padding(horizontal = 4.dp, vertical = 2.dp)
            )
        }
    }
}
