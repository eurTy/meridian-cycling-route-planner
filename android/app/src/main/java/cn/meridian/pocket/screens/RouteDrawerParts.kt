package cn.meridian.pocket

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun ControlsHeader(
    vm: Planner,
    detent: DrawerDetent,
    onToggleDetent: () -> Unit,
    sideMode: Boolean = false,
    onCollapseSide: (() -> Unit)? = null,
    dragModifier: Modifier = Modifier
) {
    val c = Skin.current
    val current = vm.current
    var draftTitle by remember(vm.data.plan.title, vm.renamingTitle) { mutableStateOf(vm.data.plan.title) }

    Row(
        Modifier
            .fillMaxWidth()
            .then(dragModifier)
            .heightIn(min = if (sideMode) 48.dp else 44.dp)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (vm.renamingTitle && !vm.editing && vm.readOnly == null) {
            BasicTextField(
                value = draftTitle,
                onValueChange = { draftTitle = it.take(48) },
                singleLine = true,
                textStyle = TextStyle(color = c.ink, fontWeight = FontWeight.Bold, fontSize = 16.sp),
                cursorBrush = SolidColor(c.green),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = {
                    vm.rename(draftTitle)
                    vm.renamingTitle = false
                }),
                modifier = Modifier.weight(1f).padding(end = 4.dp)
            )
            Box(
                Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { vm.rename(draftTitle); vm.renamingTitle = false }
                    .semantics { contentDescription = "保存名称" },
                contentAlignment = Alignment.Center
            ) { Mark("check", c.green, 16) }
            Box(
                Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { vm.renamingTitle = false }
                    .semantics { contentDescription = "取消重命名" },
                contentAlignment = Alignment.Center
            ) { Mark("close", c.muted, 15) }
            return@Row
        }

        Row(
            Modifier
                .weight(1f)
                .clickable(enabled = !sideMode && !vm.editing, onClick = onToggleDetent),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                if (vm.editing) "改道预览" else vm.data.plan.title,
                color = c.ink,
                fontWeight = FontWeight.Bold,
                fontSize = 16.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (!vm.editing && vm.readOnly == null && (sideMode || detent != DrawerDetent.PEEK)) {
                Box(
                    Modifier
                        .padding(start = 2.dp)
                        .size(32.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable {
                            draftTitle = vm.data.plan.title
                            vm.renamingTitle = true
                        }
                        .semantics { contentDescription = "重命名路线" },
                    contentAlignment = Alignment.Center
                ) { Mark("pencil", c.muted.copy(alpha = 0.72f), 13) }
            }
        }
        if (vm.working) {
            CircularProgressIndicator(Modifier.size(15.dp), color = c.green, strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
        }
        if (vm.editing) {
            Text(
                if (vm.preview != null && current != null) delta(current, vm.preview!!)
                else if (vm.working) "更新中" else "保留原线",
                color = c.green,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
                style = TabularStyle
            )
        } else if (sideMode && onCollapseSide != null) {
            val collapseInteraction = remember { MutableInteractionSource() }
            Box(
                Modifier
                    .size(40.dp)
                    .pressScale(collapseInteraction)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(interactionSource = collapseInteraction, indication = null, onClick = onCollapseSide)
                    .semantics { contentDescription = "收起侧栏" },
                contentAlignment = Alignment.Center
            ) { Mark("chevronLeft", c.muted, 18) }
        } else if (!sideMode) {
            val toggleInteraction = remember { MutableInteractionSource() }
            Box(
                Modifier
                    .size(40.dp)
                    .pressScale(toggleInteraction)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(interactionSource = toggleInteraction, indication = null, onClick = onToggleDetent)
                    .semantics {
                        contentDescription = when (detent) {
                            DrawerDetent.PEEK -> "展开面板"
                            DrawerDetent.HALF -> "展开详情"
                            DrawerDetent.EXPANDED -> "收起面板"
                        }
                    },
                contentAlignment = Alignment.Center
            ) { Mark(if (detent == DrawerDetent.EXPANDED) "chevronDown" else "chevronUp", c.muted, 17) }
        }
    }
}

/**
 * Isolated calm single-line offline status component.
 * Reads only `OfflineRouteState` so throttled progress updates never recompose the map or drawer.
 */
@Composable
internal fun OfflineStatusBadge(
    state: OfflineRouteState,
    modifier: Modifier = Modifier
) {
    val c = Skin.current
    if (state.kind == OfflineStateKind.IDLE) return

    AnimatedContent(
        targetState = state.kind,
        transitionSpec = {
            fadeIn(tween(180)) togetherWith fadeOut(tween(140))
        },
        modifier = modifier,
        label = "offlineStatus"
    ) { kind ->
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (kind == OfflineStateKind.PREPARING) {
                CircularProgressIndicator(
                    modifier = Modifier.size(12.dp),
                    color = c.green,
                    trackColor = c.green.copy(alpha = 0.22f),
                    strokeWidth = 1.8.dp
                )
            }
            val text = OfflineCopy.label(state)
            val tint = when (kind) {
                OfflineStateKind.READY -> c.green
                OfflineStateKind.LOW_SPACE -> Color(0xFFD97706)
                else -> c.muted
            }
            Text(
                text = text,
                color = tint,
                fontSize = 11.5.sp,
                style = TabularStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

internal fun resolveDrawerOfflineState(vm: Planner): OfflineRouteState {
    val cur = vm.offlineState
    if (vm.current == null) return OfflineRouteState(OfflineStateKind.IDLE)
    if (cur.kind != OfflineStateKind.IDLE) return cur
    return if (vm.missing.isEmpty()) OfflineRouteState(OfflineStateKind.READY, 100)
    else OfflineRouteState(OfflineStateKind.NEEDS_WIFI, 0)
}

@Composable
internal fun MinimalStrategyBar(vm: Planner) {
    val c = Skin.current
    val g = Glass.current
    val haptics = LocalHapticFeedback.current
    val plan = vm.data.plan
    val enabled = vm.initialized && vm.canEdit && !vm.working
    Row(
        Modifier
            .fillMaxWidth()
            .height(38.dp)
            .background(g.slotBg, RoundedCornerShape(10.dp))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        for (s in Strategy.entries) {
            val active = !plan.isMixedStrategy && plan.mode == s
            val interaction = remember { MutableInteractionSource() }
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .pressScale(interaction, enabled)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (active) g.emeraldFill else Color.Transparent)
                    .clickable(interactionSource = interaction, indication = null, enabled = enabled) {
                        if (!active) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        vm.strategy(s)
                    },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    s.title,
                    fontSize = 12.5.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    color = when {
                        active -> Color.White
                        enabled -> c.ink.copy(alpha = 0.80f)
                        else -> c.muted.copy(alpha = 0.45f)
                    },
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
internal fun PeekTextAction(label: String, tint: Color, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        Modifier
            .heightIn(min = 44.dp)
            .pressScale(interaction)
            .clip(RoundedCornerShape(8.dp))
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = tint, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
internal fun PeekPrimaryPill(label: String, enabled: Boolean, onClick: () -> Unit) {
    val c = Skin.current
    val haptics = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    Box(
        Modifier
            .height(38.dp)
            .pressScale(interaction, enabled)
            .clip(RoundedCornerShape(9.dp))
            .background(if (enabled) c.green else c.green.copy(alpha = 0.45f))
            .clickable(interactionSource = interaction, indication = null, enabled = enabled) {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = MaterialTheme.colorScheme.onPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun FlatLink(label: String, onClick: () -> Unit) {
    val c = Skin.current
    val interaction = remember { MutableInteractionSource() }
    Box(
        Modifier
            .heightIn(min = 44.dp)
            .pressScale(interaction)
            .clip(RoundedCornerShape(6.dp))
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = c.muted, fontSize = 12.5.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
internal fun Metric(v: String, u: String, title: String, compact: Boolean) {
    val c = Skin.current
    Column {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                v,
                color = c.ink,
                fontSize = if (compact) 19.sp else 22.sp,
                fontWeight = FontWeight.Bold,
                style = TabularStyle,
                maxLines = 1
            )
            Text(" $u", Modifier.padding(bottom = 2.dp), color = c.muted, fontSize = 11.sp)
        }
        Text(title, color = c.muted, fontSize = 11.sp)
    }
}
