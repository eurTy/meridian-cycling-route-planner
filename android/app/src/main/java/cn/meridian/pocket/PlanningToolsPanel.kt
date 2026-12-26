package cn.meridian.pocket

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

/**
 * Compact 5-key editing toolbar aligned with desktop `PlannerSidebar.tsx`:
 * Undo / Redo / Reverse / Clear / Freehand.
 */
@Composable
internal fun EditToolbar5(vm: Planner) {
    val g = Glass.current
    val c = Skin.current
    val hasPins = vm.data.plan.pins.isNotEmpty()
    val hasRoute = vm.data.plan.pins.size >= 2
    val editable = vm.initialized && vm.canEdit && !vm.editing

    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            ToolbarKey("撤销", "undo", vm.canUndo && !vm.editing, false, vm::undo)
            ToolbarKey("重做", "redo", vm.canRedo && !vm.editing, false, vm::redo)
            ToolbarKey("返程", "reverse", editable && hasRoute, false, vm::reverseRoute)
            ToolbarKey("清空", "trash", editable && hasPins, false, vm::reset)
            ToolbarKey("手动", "freehand", editable, vm.freehandMode, vm::toggleFreehand)
        }

        if (vm.freehandMode) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, bottom = 6.dp)
                    .height(32.dp)
                    .border(1.dp, g.hairline, RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(Modifier.size(6.dp).background(c.green, CircleShape))
                Text(
                    if (vm.freehandPoints.isEmpty()) "手动连线 · 点击地图选点"
                    else "手动连线 · 已选 ${vm.freehandPoints.size} 点",
                    color = c.ink,
                    fontSize = 11.5.sp,
                    style = TabularStyle,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    "取消",
                    color = c.muted,
                    fontSize = 11.5.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .clickable { vm.cancelFreehand() }
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
                Text(
                    "完成",
                    color = if (vm.freehandPoints.size >= 2) c.green else c.muted.copy(alpha = 0.45f),
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .clickable(enabled = vm.freehandPoints.size >= 2) { vm.finishFreehand() }
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }
        HorizontalDivider(color = g.hairline, thickness = 1.dp)
    }
}

@Composable
private fun RowScope.ToolbarKey(
    label: String,
    icon: String,
    enabled: Boolean,
    active: Boolean,
    onClick: () -> Unit
) {
    val c = Skin.current
    val interaction = remember { MutableInteractionSource() }
    val fg = when {
        active -> c.green
        enabled -> c.muted
        else -> c.muted.copy(alpha = 0.4f)
    }
    Column(
        Modifier
            .weight(1f)
            .height(44.dp)
            .pressScale(interaction, enabled)
            .clip(RoundedCornerShape(6.dp))
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick
            )
            .semantics(mergeDescendants = true) { role = Role.Button },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Mark(icon, fg, 16)
        Spacer(Modifier.height(2.dp))
        Text(label, color = fg, fontSize = 11.sp, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1)
    }
}

/** Cardless grouped risk audit list with focus, one-tap 150m No-Go reroute, dismiss, and restore. */
@Composable
internal fun RiskReviewSection(vm: Planner, native: NativeMap) {
    val c = Skin.current
    val g = Glass.current
    val track = vm.current ?: return
    val dismissed = vm.data.plan.dismissedRisks
    val activeRisks = remember(track, dismissed) {
        track.risks.filter { it.dismissKey !in dismissed }
    }
    val dismissedCount = track.risks.size - activeRisks.size
    if (activeRisks.isEmpty() && dismissedCount == 0) return

    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(Modifier.fillMaxWidth().padding(bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Mark("warning", Color(0xFFEA580C), 14)
            Spacer(Modifier.width(5.dp))
            Text(
                "注意事项",
                color = c.ink,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "${activeRisks.size} 处",
                color = c.muted,
                fontSize = 11.sp,
                style = TabularStyle
            )
            Spacer(Modifier.weight(1f))
            if (dismissedCount > 0) {
                Text(
                    "恢复忽略($dismissedCount)",
                    color = c.green,
                    fontSize = 11.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .clickable { vm.restoreDismissedRisks() }
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                )
            }
        }

        val grouped = activeRisks.groupBy { it.groupName }
        for ((group, items) in grouped) {
            Text(group, color = c.muted, fontSize = 10.5.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 4.dp))
            for ((idx, risk) in items.take(12).withIndex()) {
                val isFocused = vm.focusedRisk?.id == risk.id
                val badgeColor = when {
                    risk.access == "prohibited" || risk.kind == "contraflow" -> Color(0xFFDC2626)
                    risk.kind == "ferry" -> Color(0xFF0891B2)
                    risk.kind == "direct" -> Color(0xFFEC4899)
                    else -> Color(0xFFEA580C)
                }
                if (idx > 0) HorizontalDivider(color = g.hairline, thickness = 1.dp)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(if (isFocused) badgeColor.copy(alpha = 0.12f) else Color.Transparent)
                        .clickable {
                            vm.focusRisk(risk)
                            native.center(risk.midPoint, zoomLevel = 15.0)
                        }
                        .padding(vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(Modifier.size(6.dp).background(badgeColor, CircleShape))
                    Column(Modifier.weight(1f)) {
                        Text(risk.label, color = c.ink, fontSize = 12.5.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            String.format(Locale.US, "%.2f–%.2f km", risk.startDistM / 1000.0, risk.endDistM / 1000.0),
                            color = c.muted,
                            fontSize = 11.sp,
                            style = TabularStyle
                        )
                    }
                    if (vm.canEdit && risk.kind != "direct" && risk.kind != "ferry") {
                        Text(
                            "150m 避让",
                            color = Color(0xFFDC2626),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .clickable { vm.addAvoidPoint(risk.midPoint, risk.label) }
                                .padding(horizontal = 6.dp, vertical = 3.dp)
                        )
                    }
                    Box(
                        Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .clickable { vm.dismissRisk(risk) },
                        contentAlignment = Alignment.Center
                    ) { Mark("eyeOff", c.muted, 13) }
                }
            }
        }
    }
}

/** Cardless 150 m No-Go avoid points management section. */
@Composable
internal fun AvoidPointsSection(vm: Planner, native: NativeMap) {
    val c = Skin.current
    val g = Glass.current
    val avoids = vm.data.plan.avoid
    if (avoids.isEmpty()) return

    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(Modifier.fillMaxWidth().padding(bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Mark("ban", Color(0xFFDC2626), 14)
            Spacer(Modifier.width(5.dp))
            Text("避让区 (${avoids.size})", color = c.ink, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, style = TabularStyle)
            Spacer(Modifier.weight(1f))
            if (vm.canEdit) {
                Text(
                    "清空全部",
                    color = Color(0xFFDC2626),
                    fontSize = 11.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .clickable { vm.clearAvoidPoints() }
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                )
            }
        }
        avoids.forEachIndexed { idx, a ->
            if (idx > 0) HorizontalDivider(color = g.hairline, thickness = 1.dp)
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { native.center(a.point, zoomLevel = 15.5) }
                    .padding(vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(a.label.ifBlank { "避让点" }, color = c.ink, fontSize = 12.5.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        String.format(Locale.US, "%d m · %.4f, %.4f", a.radiusM.toInt(), a.point.lon, a.point.lat),
                        color = c.muted,
                        fontSize = 11.sp,
                        style = TabularStyle
                    )
                }
                if (vm.canEdit) {
                    Box(
                        Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .clickable { vm.removeAvoidPoint(a.id) },
                        contentAlignment = Alignment.Center
                    ) { Mark("trash", c.muted, 14) }
                }
            }
        }
    }
}

/** Cardless cue points list (lodging / water / food / summit / generic) synced to FIT course_point export. */
@Composable
internal fun CuePointsSection(vm: Planner, native: NativeMap) {
    val c = Skin.current
    val g = Glass.current
    val cues = vm.data.plan.cues
    val route = vm.current

    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(Modifier.fillMaxWidth().padding(bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Mark("flag", c.green, 14)
            Spacer(Modifier.width(5.dp))
            Text("提示点 (${cues.size})", color = c.ink, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, style = TabularStyle)
            Spacer(Modifier.weight(1f))
            if (route != null && vm.canEdit) {
                Text(
                    "+ 添加",
                    color = c.green,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .clickable {
                            val pt = native.target() ?: route.at(0.5)
                            vm.editingCue = CuePoint(point = pt)
                        }
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                )
            }
        }
        if (cues.isEmpty()) {
            Text("长按路线记录补水/补给/住宿/垭口，导出时自动写入", color = c.muted, fontSize = 11.sp, modifier = Modifier.padding(vertical = 2.dp))
        } else {
            cues.forEachIndexed { idx, cp ->
                if (idx > 0) HorizontalDivider(color = g.hairline, thickness = 1.dp)
                val badge = Color(android.graphics.Color.parseColor(cp.kind.colorHex))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { native.center(cp.point, zoomLevel = 15.0) }
                        .padding(vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(Modifier.size(7.dp).background(badge, CircleShape))
                    Column(Modifier.weight(1f)) {
                        Text(formatCueDisplayText(cp.kind, cp.text), color = c.ink, fontSize = 12.5.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            String.format(Locale.US, "%.4f, %.4f", cp.point.lon, cp.point.lat),
                            color = c.muted,
                            fontSize = 11.sp,
                            style = TabularStyle
                        )
                    }
                    if (vm.canEdit) {
                        Box(
                            Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .clickable { vm.editingCue = cp },
                            contentAlignment = Alignment.Center
                        ) { Mark("pencil", c.muted, 13) }
                        Box(
                            Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .clickable { vm.removeCue(cp.id) },
                            contentAlignment = Alignment.Center
                        ) { Mark("trash", c.muted, 14) }
                    }
                }
            }
        }
    }
}

/** Modal bottom sheet to create or edit a Cue Point with automatic keyword classification. */
@Composable
internal fun CueEditorSheet(vm: Planner, initial: CuePoint) {
    val c = Skin.current
    var kind by remember(initial.id) { mutableStateOf(initial.kind) }
    var manualKind by remember(initial.id) { mutableStateOf(initial.kind != CueKind.GENERIC) }
    var text by remember(initial.id) { mutableStateOf(initial.text) }

    Sheet(if (vm.data.plan.cues.any { it.id == initial.id }) "编辑提示点" else "添加提示点", { vm.editingCue = null }) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (k in CueKind.entries) {
                    val col = Color(android.graphics.Color.parseColor(k.colorHex))
                    val active = kind == k
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (active) col.copy(alpha = 0.16f) else c.panel,
                        border = BorderStroke(if (active) 1.5.dp else 1.dp, if (active) col else c.rule),
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                kind = k
                                manualKind = true
                            }
                    ) {
                        Column(
                            Modifier.padding(vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Box(Modifier.size(8.dp).background(col, CircleShape))
                            Text(k.label, fontSize = 11.5.sp, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal, color = if (active) col else c.ink)
                        }
                    }
                }
            }
            OutlinedTextField(
                value = text,
                onValueChange = { next ->
                    text = next.take(40)
                    if (!manualKind) {
                        inferCueKindFromText(next)?.let { kind = it }
                    }
                },
                label = { Text("备注（如：便利店补水 / 垭口观景台）", fontSize = 12.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Text("位置：${initial.point.pair()}（导出 FIT 自动对齐最近轨迹点）", color = c.muted, fontSize = 11.sp, style = TabularStyle)
            Button(
                onClick = {
                    vm.saveCue(initial.copy(kind = kind, text = text.trim()))
                    vm.editingCue = null
                },
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().height(44.dp)
            ) {
                Text("保存提示", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
