package cn.meridian.pocket

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Stable IDs are display preferences only. They must not affect route identity or sync. */
internal enum class WorkspaceLayout(
    val id: String, val label: String, val summary: String, val icon: String
) {
    ATLAS("atlas", "山野地图", "展开地图，随手改线", "map"),
    ROADBOOK("roadbook", "分段行程", "按站查看里程，调整路点", "list"),
    SUMMIT("summit", "爬坡分析", "突出海拔曲线和爬升", "summit"),
    EXPEDITION("expedition", "离线远行", "分别查看路网和底图准备情况", "disk"),
    RELAY("relay", "跨端接力", "电脑收发与码表分享", "swap"),
    CLASSIC("classic", "经典布局", "保留原有工具栏与路线面板", "logo");

    companion object {
        const val PREFERENCE_KEY = "workspace-layout"
        fun fromId(id: String?) = entries.firstOrNull { it.id == id } ?: CLASSIC
    }
}

internal val LocalWorkspace = staticCompositionLocalOf { WorkspaceLayout.CLASSIC }

/** The experimental entry is hidden and the classic layout is locked. The stored
 *  preference is never rewritten or cleared, so a later re-enable still sees it. */
internal val workspaceEntryEnabled = false

/** Always resolves to the locked classic layout, whatever the stored preference is. */
@Suppress("UNUSED_PARAMETER")
internal fun resolveLayout(stored: String?): WorkspaceLayout = WorkspaceLayout.CLASSIC
internal val Palette.isDark get() = paper.luminance() < .35f
internal val Palette.onAccent get() = if (isDark) Color(0xff06191d) else Color.White

internal fun WorkspaceLayout.palette(dark: Boolean): Palette {
    return when (this) {
        WorkspaceLayout.ATLAS -> if (dark)
            Palette(Color(0xfff1f8f3), Color(0xffa7c2b9), Color(0xff64debd), Color(0xff163c31),
                Color(0xff101e19), Color(0xff33483f), Color(0xfffac482), Color(0xff182a22))
        else Palette(Color(0xff162d28), Color(0xff48645c), Color(0xff006850), Color(0xffd9f1e7),
            Color(0xfffdfcf7), Color(0xffd3dfd9), Color(0xff9b4d13), Color(0xffedf2eb))
        WorkspaceLayout.ROADBOOK -> if (dark)
            Palette(Color(0xfff6f6fa), Color(0xffb3bdce), Color(0xffacc7ff), Color(0xff243454),
                Color(0xff171e2c), Color(0xff37445c), Color(0xffffbe80), Color(0xff222c40))
        else Palette(Color(0xff192941), Color(0xff535f73), Color(0xff233f73), Color(0xffe3ebf7),
            Color(0xfffffdf8), Color(0xffd5d8d8), Color(0xff974523), Color(0xffefeee9))
        WorkspaceLayout.SUMMIT -> if (dark)
            Palette(Color(0xfff1f7fb), Color(0xffa9bdc8), Color(0xff63ddf9), Color(0xff133643),
                Color(0xff0b1219), Color(0xff324453), Color(0xffffbf58), Color(0xff15212d))
        else Palette(Color(0xff15242d), Color(0xff435865), Color(0xff006987), Color(0xffd4f1f8),
            Color(0xfff9fcfd), Color(0xffc9d8dd), Color(0xff985100), Color(0xffe8eff2))
        WorkspaceLayout.EXPEDITION -> if (dark)
            Palette(Color(0xfff7f7e9), Color(0xffb9c9b8), Color(0xff9bdebe), Color(0xff204334),
                Color(0xff101f1b), Color(0xff3d534a), Color(0xffffaa64), Color(0xff1c3029))
        else Palette(Color(0xff1e3027), Color(0xff506452), Color(0xff214d3a), Color(0xffdcecdf),
            Color(0xfffcfcf4), Color(0xffd2dacd), Color(0xffa13f00), Color(0xffeef1e5))
        WorkspaceLayout.RELAY -> if (dark)
            Palette(Color(0xfff5f8ff), Color(0xffadbed9), Color(0xff92bbff), Color(0xff1b345d),
                Color(0xff111a2b), Color(0xff324566), Color(0xffffb474), Color(0xff1b2840))
        else Palette(Color(0xff142541), Color(0xff475c7a), Color(0xff1944a2), Color(0xffdfedff),
            Color.White, Color(0xffd1dff4), Color(0xff9c470e), Color(0xffeef5ff))
        WorkspaceLayout.CLASSIC -> if (dark) night else day
    }
}

internal fun WorkspaceLayout.surfaces(dark: Boolean, c: Palette): GlassTokens {
    val original = if (dark) darkGlass else lightGlass
    if (this == WorkspaceLayout.CLASSIC) return original
    return original.copy(
        glassBg = c.paper.copy(alpha = .96f), glassStrongBg = c.paper,
        glassSheenTop = Color.Transparent, glassSheenBottom = Color.Transparent,
        rimBorder = Color.Transparent, outerHairline = Color.Transparent,
        hairline = c.rule, slotBg = c.panel, raisedBg = c.paper,
        emeraldFill = c.green, keyEdge = c.rule, handle = c.muted.copy(alpha = .48f)
    )
}

@Composable
internal fun LayoutPicker(select: (WorkspaceLayout) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val selected = LocalWorkspace.current
    val c = Skin.current
    val haptics = LocalHapticFeedback.current
    Row(Modifier.fillMaxWidth().padding(bottom = 12.dp).clip(RoundedCornerShape(12.dp))
        .background(c.paper).clickable { open = true }.heightIn(min = 56.dp).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Mark("layout", c.green, 19)
        Text("界面方案", Modifier.weight(1f), color = c.ink, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        Text(selected.label, color = c.green, fontSize = 14.sp)
        Mark("chevronRight", c.muted, 17)
    }
    if (open) Sheet("界面方案", { open = false }, opaque = true) {
        Column(Modifier.selectableGroup()) {
            WorkspaceLayout.entries.forEach { layout ->
                val palette = layout.palette(c.isDark)
                val active = selected == layout
                Row(Modifier.fillMaxWidth().selectable(active, role = Role.RadioButton) {
                    open = false
                    if (!active) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        select(layout)
                    }
                }.heightIn(min = 64.dp).padding(vertical = 8.dp, horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.size(40.dp).background(palette.pale, RoundedCornerShape(10.dp)),
                        contentAlignment = Alignment.Center) { Mark(layout.icon, palette.green, 22) }
                    Column(Modifier.weight(1f)) {
                        Text(layout.label, color = c.ink, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        Text(layout.summary, color = c.muted, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    if (active) Mark("check", c.green, 20)
                }
                if (layout != WorkspaceLayout.entries.last()) HorizontalDivider(color = c.rule)
            }
        }
    }
}

/** The road cache and the 300 MB basemap cache each have their own eviction policy. */
internal fun storageFraction(used: Long, limit: Long): Float =
    if (limit <= 0L) 0f else (used.toFloat() / limit).coerceIn(0f, 1f)
