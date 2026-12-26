package cn.meridian.pocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun ControlsBody(
    vm: Planner,
    native: NativeMap,
    compact: Boolean,
    detent: DrawerDetent,
    openBook: () -> Unit,
    openGpx: () -> Unit,
    onExpandDetails: () -> Unit = {},
    sideMode: Boolean = false,
    hover: (Double?) -> Unit
) {
    val c = Skin.current
    val g = Glass.current
    val haptics = LocalHapticFeedback.current
    val current = vm.current
    val active = vm.preview ?: current
    val ready = !vm.working && vm.initialized
    val isPeek = !sideMode && detent == DrawerDetent.PEEK
    val isExpanded = sideMode || detent == DrawerDetent.EXPANDED
    var showMoreMenu by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        if (isPeek) {
            if (!vm.editing && vm.rideProgress.status != RideStatus.IDLE) {
                RidePeekBar(vm)
                return@Column
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (vm.editing) {
                    Text("移动准星对准道路", Modifier.weight(1f), color = c.muted, fontSize = 12.5.sp, maxLines = 1)
                    PeekTextAction("取消", c.muted, vm::cancel)
                    PeekPrimaryPill("采用", ready && vm.preview != null && vm.center == vm.preview?.via, vm::adopt)
                } else if (active != null) {
                    Box(
                        Modifier
                            .size(8.dp)
                            .background(Color(android.graphics.Color.parseColor(RoutePalette.colorForStrategy(vm.data.plan.mode))), CircleShape)
                    )
                    Text(
                        "${active.km} km",
                        color = c.ink,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        style = TabularStyle
                    )
                    if (active.complete) {
                        Text(
                            "+${active.ascent} m",
                            color = c.muted,
                            fontSize = 12.5.sp,
                            style = TabularStyle
                        )
                    }
                    OfflineStatusBadge(
                        state = resolveDrawerOfflineState(vm),
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Spacer(Modifier.weight(1f))
                    PeekPrimaryPill(ExportCatalog.SHEET_TITLE, ready && vm.readOnly == null) { vm.sharing = true }
                } else {
                    val count = vm.data.plan.pins.size
                    Text(
                        when {
                            !vm.initialized -> "准备中…"
                            vm.working -> "更新路线中…"
                            count == 0 -> if (vm.desktopInputMode) "双击地图设起点" else "长按地图设起点"
                            count == 1 -> if (vm.desktopInputMode) "点击地图设终点" else "长按地图设终点"
                            else -> "请调整路点"
                        },
                        Modifier.weight(1f),
                        color = c.muted,
                        fontSize = 12.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (count > 0 && vm.canUndo) {
                        PeekTextAction("撤销", c.green, vm::undo)
                    }
                    if (count > 0 && vm.canEdit) {
                        PeekTextAction("清空", MaterialTheme.colorScheme.error, vm::reset)
                    } else {
                        PeekTextAction("我的路线", c.green) { vm.showMyBooks = true }
                        PeekTextAction("导入", c.muted, openGpx)
                    }
                }
            }
            return@Column
        }

        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (!vm.canEdit) {
                Text(
                    vm.readOnly ?: "长路线可查看和导出，编辑前请在原端拆分",
                    color = c.muted,
                    fontSize = 12.sp
                )
            }

            if (!vm.editing) {
                MinimalStrategyBar(vm)
            }

            if (vm.freehandMode && !vm.editing) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(34.dp)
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

            if (active == null) {
                val count = vm.data.plan.pins.size
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        when {
                            !vm.initialized -> "正在初始化本地数据…"
                            vm.offlineState.kind == OfflineStateKind.PREPARING -> OfflineCopy.label(vm.offlineState)
                            vm.working -> "正在更新路线…"
                            count == 0 -> if (vm.desktopInputMode) "双击地图设起点，单击添加途经点" else "长按地图或搜索设起点，点击路点可编辑或删除"
                            count == 1 -> if (vm.desktopInputMode) "点击地图设终点" else "长按地图或搜索设终点，点击路点可编辑或删除"
                            else -> vm.message ?: "未找到可行路线，可删除或移动下方路点"
                        },
                        Modifier.weight(1f),
                        color = if (vm.dark) c.ink.copy(alpha = 0.86f) else c.muted,
                        fontSize = 12.5.sp,
                        maxLines = 2
                    )
                    if (count > 1) {
                        Text(
                            "重试",
                            color = when {
                                ready -> c.green
                                vm.dark -> c.ink.copy(alpha = 0.48f)
                                else -> c.muted.copy(alpha = 0.45f)
                            },
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(enabled = ready, onClick = vm::retry)
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
                // Show waypoints immediately in Half mode when unrouted so there is no dead blank gap.
                if (count > 0 && !isExpanded && !vm.editing) {
                    HorizontalDivider(color = g.hairline, thickness = 1.dp)
                    WorkbenchWaypoints(vm, native)
                }
            } else {
                val dismissed = vm.data.plan.dismissedRisks
                val activeRiskCount = remember(active, dismissed) {
                    active.risks.count { it.dismissKey !in dismissed }
                }
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Metric(active.km, "km", "总里程", compact)
                    Metric(if (active.complete) active.ascent.toString() else "—", "m", "累计爬升", compact)
                    Metric(if (active.complete) active.descent.toString() else "—", "m", "累计下降", compact)
                }

                // Single merged status line: calm offline indicator + merged risk pill
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OfflineStatusBadge(state = resolveDrawerOfflineState(vm))
                    Spacer(Modifier.weight(1f))
                    if (activeRiskCount > 0 && !vm.editing) {
                        Text(
                            "注意 $activeRiskCount 处",
                            color = Color(0xFFEA580C),
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            style = TabularStyle,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color(0xFFEA580C).copy(alpha = 0.12f))
                                .clickable(onClick = onExpandDetails)
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }

                HorizontalDivider(color = g.hairline, thickness = 1.dp)

                ElevationSheet(
                    track = active,
                    compact = compact || !isExpanded,
                    oldTrack = if (vm.preview != null) current else null,
                    focusedRisk = vm.focusedRisk,
                    dismissedKeys = vm.data.plan.dismissedRisks,
                    onFocusRisk = { r ->
                        vm.focusRisk(r)
                        native.center(r.midPoint, zoomLevel = 15.0)
                    },
                    onDismissRisk = vm::dismissRisk,
                    onClearFocusedRisk = { vm.focusRisk(null) },
                    onMarkHere = { frac -> vm.setManualProgressAlong(frac * active.meters) },
                    onHover = hover
                )
            }

            if (isExpanded && !vm.editing) {
                if (vm.data.plan.pins.any { it.shape } && vm.canEdit) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        Text(
                            "清除全部改道点 (${vm.data.plan.pins.count { it.shape }})",
                            color = c.green,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            style = TabularStyle,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { vm.clearBends() }
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                if (vm.data.plan.pins.isNotEmpty()) {
                    WorkbenchWaypoints(vm, native)
                }
                if (vm.current != null || vm.data.plan.cues.isNotEmpty()) {
                    HorizontalDivider(color = g.hairline, thickness = 1.dp)
                    CuePointsSection(vm, native)
                }
                val hasRisks = vm.current?.risks?.isNotEmpty() == true
                val hasAvoid = vm.data.plan.avoid.isNotEmpty()
                if (hasRisks || hasAvoid) {
                    HorizontalDivider(color = g.hairline, thickness = 1.dp)
                    if (hasRisks) RiskReviewSection(vm, native)
                    if (hasAvoid) AvoidPointsSection(vm, native)
                }
            }
        }

        // Fixed single-row action footer: Half has only [发给码表] [撤销] [⋯ 更多]
        HorizontalDivider(color = g.hairline, thickness = 1.dp)
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            if (vm.editing) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = vm::cancel,
                        modifier = Modifier.weight(1f).height(42.dp),
                        shape = RoundedCornerShape(10.dp)
                    ) { Text("取消") }
                    val adoptInteraction = remember { MutableInteractionSource() }
                    Button(
                        enabled = ready && vm.preview != null && vm.center == vm.preview?.via,
                        onClick = vm::adopt,
                        interactionSource = adoptInteraction,
                        modifier = Modifier.weight(1.3f).height(42.dp).pressScale(adoptInteraction),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Mark("check", MaterialTheme.colorScheme.onPrimary, 17)
                        Text(" 采用改道", fontWeight = FontWeight.SemiBold)
                    }
                }
            } else if (active != null) {
                val editable = vm.initialized && vm.canEdit && !vm.editing
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val exportInteraction = remember { MutableInteractionSource() }
                    Box(
                        Modifier
                            .weight(1.6f)
                            .height(42.dp)
                            .pressScale(exportInteraction, ready && vm.readOnly == null)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (ready && vm.readOnly == null) c.green else c.green.copy(alpha = 0.45f))
                            .clickable(
                                interactionSource = exportInteraction,
                                indication = null,
                                enabled = ready && vm.readOnly == null
                            ) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                vm.sharing = true
                            }
                            .semantics(mergeDescendants = true) { role = Role.Button },
                        contentAlignment = Alignment.Center
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Mark("send", MaterialTheme.colorScheme.onPrimary, 15)
                            Text(
                                " ${ExportCatalog.SHEET_TITLE}",
                                color = MaterialTheme.colorScheme.onPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                        }
                    }

                    OutlinedButton(
                        enabled = vm.canUndo,
                        onClick = vm::undo,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        modifier = Modifier.height(42.dp)
                    ) {
                        Mark("undo", if (vm.canUndo) c.ink else c.muted.copy(alpha = 0.4f), 15)
                        Spacer(Modifier.width(4.dp))
                        Text("撤销", fontSize = 12.5.sp)
                    }

                    Box {
                        val moreInteraction = remember { MutableInteractionSource() }
                        Box(
                            Modifier
                                .size(42.dp)
                                .pressScale(moreInteraction)
                                .clip(RoundedCornerShape(10.dp))
                                .background(g.slotBg)
                                .clickable(interactionSource = moreInteraction, indication = null) { showMoreMenu = true }
                                .semantics { contentDescription = "更多操作" },
                            contentAlignment = Alignment.Center
                        ) { Mark("more", c.ink, 18) }

                        DropdownMenu(
                            expanded = showMoreMenu,
                            onDismissRequest = { showMoreMenu = false },
                            containerColor = g.glassStrongBg.copy(alpha = 1f)
                        ) {
                            DropdownMenuItem(
                                text = { Text("重做") },
                                enabled = vm.canRedo,
                                onClick = { showMoreMenu = false; vm.redo() }
                            )
                            DropdownMenuItem(
                                text = { Text("返程（反转起终点）") },
                                enabled = editable && vm.data.plan.pins.size >= 2,
                                onClick = { showMoreMenu = false; vm.reverseRoute() }
                            )
                            DropdownMenuItem(
                                text = { Text(if (vm.freehandMode) "结束手动连线" else "手动连线") },
                                enabled = editable,
                                onClick = { showMoreMenu = false; vm.toggleFreehand() }
                            )
                            DropdownMenuItem(
                                text = { Text("拖动改道") },
                                enabled = ready && vm.canEdit,
                                onClick = { showMoreMenu = false; native.target()?.let(vm::edit) }
                            )
                            if (vm.data.other != null || vm.data.amap != null) {
                                DropdownMenuItem(
                                    text = { Text("切换备选线") },
                                    enabled = ready && vm.readOnly == null,
                                    onClick = { showMoreMenu = false; vm.swap() }
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("全屏看图") },
                                onClick = { showMoreMenu = false; vm.immersiveMap = true }
                            )
                            DropdownMenuItem(
                                text = { Text("我的路线") },
                                onClick = { showMoreMenu = false; vm.showMyBooks = true }
                            )
                            HorizontalDivider(color = g.hairline)
                            DropdownMenuItem(
                                text = { Text("清空路线", color = MaterialTheme.colorScheme.error) },
                                enabled = editable && vm.data.plan.pins.isNotEmpty(),
                                onClick = { showMoreMenu = false; vm.reset() }
                            )
                        }
                    }
                }
            } else if (vm.data.plan.pins.isNotEmpty()) {
                val editable = vm.initialized && vm.canEdit && !vm.editing
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        enabled = vm.canUndo,
                        onClick = vm::undo,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        modifier = Modifier.weight(1f).height(42.dp)
                    ) {
                        Mark("undo", if (vm.canUndo) c.ink else c.muted.copy(alpha = 0.4f), 15)
                        Spacer(Modifier.width(4.dp))
                        Text("撤销", fontSize = 12.5.sp)
                    }
                    OutlinedButton(
                        enabled = editable,
                        onClick = { vm.showSearch = true },
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        modifier = Modifier.weight(1.2f).height(42.dp)
                    ) {
                        Mark("plus", if (editable) c.green else c.muted.copy(alpha = 0.4f), 15)
                        Spacer(Modifier.width(4.dp))
                        Text("加点", color = if (editable) c.ink else c.muted.copy(alpha = 0.4f), fontSize = 12.5.sp)
                    }
                    TextButton(
                        enabled = editable,
                        onClick = vm::reset,
                        modifier = Modifier.height(42.dp)
                    ) {
                        Text(
                            "清空",
                            color = if (editable) MaterialTheme.colorScheme.error else c.muted.copy(alpha = 0.4f),
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            } else {
                Row(
                    Modifier.fillMaxWidth().height(36.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FlatLink("我的路线") { vm.showMyBooks = true }
                    FlatLink("导入", openBook)
                }
            }
        }
    }
}
