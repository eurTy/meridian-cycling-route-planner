package cn.meridian.pocket

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal const val DRAWING_TOOL_DP = 48
internal enum class DrawingAction { POINT, PLACE, CROSSHAIR, FREEHAND, PROGRESS, ISSUE, PINS, MORE, CANCEL, APPLY }

/** The same compact row is used in either orientation. Its middle slot reflects
 * the current operation, including errors when the previous route is retained. */
internal fun drawingActions(
    freehand: Boolean, preview: Boolean, hasPins: Boolean, hasRoute: Boolean, busy: Boolean, issue: Boolean
) = buildList {
    if (freehand || preview) {
        add(DrawingAction.CANCEL)
    } else {
        add(DrawingAction.POINT)
        add(if (hasRoute) DrawingAction.CROSSHAIR else DrawingAction.PLACE)
        add(DrawingAction.FREEHAND)
    }
    if (!freehand) {
        when {
            hasPins && busy -> add(DrawingAction.PROGRESS)
            hasPins && issue -> add(DrawingAction.ISSUE)
            !preview -> add(DrawingAction.PINS)
        }
    }
    add(if (freehand || preview) DrawingAction.APPLY else DrawingAction.MORE)
}

@Composable
private fun DrawingModeTool(
    text: String, description: String, icon: String, enabled: Boolean = true,
    active: Boolean = false, color: Color = Skin.current.ink, onClick: () -> Unit
) {
    val c = Skin.current
    val tint = when {
        !enabled -> c.muted.copy(alpha = .6f)
        active -> c.green
        else -> color
    }
    IconButton(
        onClick = onClick, enabled = enabled,
        modifier = Modifier.size(DRAWING_TOOL_DP.dp)
            .background(if (active) c.green.copy(alpha = .12f) else Color.Transparent, CircleShape)
            .semantics { contentDescription = description; if (active) selected = true }
    ) {
        if (LocalWorkspace.current == WorkspaceLayout.CLASSIC || icon == "check" || icon == "warning") {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Mark(icon, tint, 18)
                Text(text, color = tint, fontSize = 10.sp, lineHeight = 13.sp, maxLines = 1)
            }
        } else Mark(icon, tint, 21)
    }
}

@Composable
internal fun DrawingTool(
    label: String, icon: String, enabled: Boolean = true, tint: Color = Skin.current.ink,
    onClick: () -> Unit
) {
    IconButton(
        onClick = onClick, enabled = enabled,
        modifier = Modifier.size(DRAWING_TOOL_DP.dp).semantics { contentDescription = label }
    ) {
        Mark(icon, if (enabled) tint else Skin.current.muted.copy(alpha = .45f), 21)
    }
}

@Composable
internal fun DrawingToolbar(
    vm: Planner, native: NativeMap, modifier: Modifier,
    expanded: Boolean, expand: (Boolean) -> Unit, clear: () -> Unit
) {
    val c = Skin.current
    val plan = vm.data.plan
    val hasPins = plan.pins.isNotEmpty()
    val current = vm.current
    val preview = vm.preview
    val noRoute = current == null && plan.legCount > 0
    val unavailable = if (vm.editing) preview == null else noRoute || vm.hasRouteIssue()
    val busy = vm.working || vm.preparingRoads()
    val ready = vm.initialized && vm.canEdit
    val canAdopt = !vm.working && preview != null && preview.via == vm.center
    val placing = native.placingWithCrosshair
    val error = MaterialTheme.colorScheme.error
    LaunchedEffect(hasPins) { if (!hasPins && expanded) expand(false) }

    val toolbarShape = when (LocalWorkspace.current) {
        WorkspaceLayout.CLASSIC, WorkspaceLayout.ATLAS -> CircleShape
        else -> androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
    }
    GlassSurface(modifier.wrapContentWidth(), shape = toolbarShape, elevation = 6.dp, strong = true) {
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically
        ) {
            for (action in drawingActions(vm.freehandMode, vm.editing || placing, hasPins, current != null, busy, unavailable)) {
                when (action) {
                    DrawingAction.POINT -> DrawingModeTool("点选", "点选，轻点地图添加路点", "map", ready, active = true) {
                        vm.message = "轻点地图添加路点，长按可选择用途"
                    }
                    DrawingAction.PLACE -> DrawingModeTool("准星", "准星放置路点", "locate", ready && !busy) {
                        native.placingWithCrosshair = true
                    }
                    DrawingAction.CROSSHAIR -> DrawingModeTool("准星", "准星改道", "locate", ready && !busy) {
                        native.sampleCrosshair()?.let(vm::edit)
                    }
                    DrawingAction.FREEHAND -> DrawingModeTool("手绘", "手绘连线", "freehand", ready && !busy, onClick = vm::toggleFreehand)
                    DrawingAction.PROGRESS -> IconButton(
                        onClick = { expand(true) },
                        modifier = Modifier.size(DRAWING_TOOL_DP.dp).semantics { contentDescription = "查看规划进度" }
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(Modifier.size(17.dp), color = c.green, strokeWidth = 2.dp)
                            Text("规划", color = c.green, fontSize = 10.sp, lineHeight = 13.sp, maxLines = 1)
                        }
                    }
                    DrawingAction.ISSUE -> DrawingModeTool("问题",
                        if (vm.editing) "查看改道失败原因" else "查看规划失败原因、重试或管理路点",
                        "warning", color = error
                    ) { expand(true) }
                    DrawingAction.PINS -> DrawingModeTool("路点", "管理路点", "list", hasPins) { expand(true) }
                    DrawingAction.MORE -> MapMore(vm, native, expanded, expand, clear)
                    DrawingAction.CANCEL -> DrawingModeTool("取消", "取消当前操作", "close") {
                        when {
                            placing -> native.placingWithCrosshair = false
                            vm.freehandMode -> vm.cancelFreehand()
                            else -> vm.cancel()
                        }
                    }
                    DrawingAction.APPLY -> when {
                        placing -> DrawingModeTool("落点", "确认准星落点", "check", ready && !native.cameraMoving, color = c.green) {
                            native.sampleCrosshair()?.let {
                                native.placingWithCrosshair = false
                                vm.addPoint(it)
                            }
                        }
                        vm.freehandMode -> DrawingModeTool("完成", "完成手绘连线，已有 ${vm.freehandPoints.size} 点",
                            "check", enabled = vm.freehandPoints.size >= 2, color = c.green, onClick = vm::finishFreehand)
                        else -> DrawingModeTool("采用", "采用改道", "check", canAdopt, color = c.green, onClick = vm::adopt)
                    }
                }
            }
        }
    }
    if (expanded && hasPins) {
        val title = when {
            vm.editing -> "准星改道"
            busy -> vm.routeStage.ifEmpty { "正在规划路线" }
            noRoute -> "路线尚未生成"
            unavailable -> "已保留原路线"
            else -> "管理路点"
        }
        Sheet(title, { expand(false) }, opaque = true) {
            if (vm.working) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else if (unavailable) {
                RouteIssueText(vm, expanded = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RouteRecoveryActions(vm) { expand(false) }
                }
            }
            if (vm.editing) {
                if (canAdopt && current != null) Text(delta(current, preview), color = c.ink)
            } else {
                if (unavailable) Text("管理路点", style = MaterialTheme.typography.titleMedium)
                EditableWaypoints(vm, native) { expand(false) }
            }
        }
    }
}

@Composable
internal fun EditableWaypoints(vm: Planner, native: NativeMap, close: () -> Unit) {
    val plan = vm.data.plan
    if (plan.pins.any { it.shape }) {
        TextButton(onClick = vm::clearBends) { Text("清除全部改道点 (${plan.pins.count { it.shape }})") }
    }
    WorkbenchWaypoints(vm) { point ->
        close()
        native.center(point)
    }
    if (vm.current != null || plan.cues.isNotEmpty()) CuePointsSection(vm, native)
    if (plan.avoid.isNotEmpty()) AvoidPointsSection(vm, native)
}

internal fun Planner.hasRouteIssue() = routeIssue.isNotBlank() || missing.isNotEmpty()

private fun Planner.preparingRoads() =
    missing.isNotEmpty() && offlineState.kind == OfflineStateKind.PREPARING && !offlineState.roads.complete

@Composable
internal fun RouteIssueText(vm: Planner, expanded: Boolean) {
    val plan = vm.data.plan
    val distanceHint = if (vm.current == null) remember(plan) { routeDistanceHint(plan) } else null
    val text = routeIssueMessage(
        vm.routeIssue, vm.missing.isNotEmpty(), vm.offlineState, vm.preparingRoads(),
        vm.downloadRestriction.isNotEmpty(), vm.editing
    )
    Text(
        when {
            distanceHint == null -> text
            vm.routeIssue.isBlank() || "250 km" in text -> distanceHint
            else -> "$distanceHint\n$text"
        }, color = Skin.current.ink, fontSize = 14.sp,
        maxLines = if (expanded) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis
    )
}

@Composable
internal fun RouteRecoveryActions(vm: Planner, close: () -> Unit) {
    if (!vm.editing) {
        TextButton(
            onClick = { close(); vm.retry() },
            enabled = vm.initialized && vm.canEdit && !vm.working && !vm.preparingRoads()
        ) { Text("重试") }
    }
    if (vm.missing.isNotEmpty()) {
        TextButton(onClick = { close(); vm.showOfflineDetails = true }) { Text("离线数据") }
    }
}
