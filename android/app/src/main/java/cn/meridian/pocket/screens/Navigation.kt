package cn.meridian.pocket

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*

enum class AppTab(val label:String,val icon:String) {
    HOME("主页","home"), MAP("地图","map"), RECORDS("记录","activity"), SETTINGS("设置","settings");
    val showsMap get() = this == MAP
}

internal data class TabTransition(val to: AppTab, val endEdit: Boolean, val dismissPreview:Boolean)
internal fun tabTransition(from:AppTab,to:AppTab,editing:Boolean) =
    TabTransition(to,from == AppTab.MAP && to != from && editing,from==AppTab.MAP && to!=from)

@Composable
internal fun BottomTabs(selected:AppTab, select:(AppTab)->Unit) {
    val c=Skin.current
    val haptic=LocalHapticFeedback.current
    val layout = LocalWorkspace.current
    val classic = layout == WorkspaceLayout.CLASSIC
    val tabsHeight = when (layout) {
        WorkspaceLayout.ATLAS -> 50.dp
        WorkspaceLayout.CLASSIC -> 62.dp
        else -> 56.dp
    }
    Column(Modifier.fillMaxWidth().background(Glass.current.glassStrongBg)) {
        Spacer(Modifier.fillMaxWidth().height(1.dp).background(Glass.current.hairline))
        Row(Modifier.fillMaxWidth().selectableGroup().heightIn(min=tabsHeight)) {
            AppTab.entries.forEach { tab ->
                val active=tab==selected
                val strength by animateFloatAsState(if(active)1f else 0f,spring(.83f,650f),label="Tab")
                Column(Modifier.weight(1f).selectable(selected=active,role=Role.Tab) {
                    if(!active) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        select(tab)
                    }
                }.heightIn(min = tabsHeight).padding(vertical = if (classic) 6.dp else 2.dp),
                    verticalArrangement=Arrangement.Center, horizontalAlignment=Alignment.CenterHorizontally) {
                    val color=if(active)c.green else c.muted
                    Box(Modifier.size(48.dp, if (classic) 31.dp else 25.dp),contentAlignment=Alignment.Center) {
                        if (classic) Box(Modifier.matchParentSize().graphicsLayer {
                            scaleX=.52f+.48f*strength
                            alpha=strength.coerceIn(0f,1f)
                        }.background(c.green.copy(alpha=.12f),RoundedCornerShape(16.dp)))
                        Mark(tab.icon,color,21)
                    }
                    Text(tab.label,color=color,fontWeight=if(active)FontWeight.Bold else FontWeight.Medium,fontSize=12.sp,lineHeight=18.sp)
                    if (!classic) Box(Modifier.size(20.dp, 2.dp).graphicsLayer {
                        scaleX = strength.coerceIn(0f,1f)
                    }.background(c.green, RoundedCornerShape(2.dp)))
                }
            }
        }
    }
}
