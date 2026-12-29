package cn.meridian.pocket

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlin.math.*

import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.spring

@Composable
internal fun MapRouteDrawer(vm:Planner,native:NativeMap,expanded:Boolean,onExpand:(Boolean)->Unit,
    modifier:Modifier,maxHeight:Dp,small:Boolean) {
    val c=Skin.current
    val layout = LocalWorkspace.current
    val classic = layout == WorkspaceLayout.CLASSIC
    val atlas = layout == WorkspaceLayout.ATLAS
    val roadbook = layout == WorkspaceLayout.ROADBOOK
    val retained = vm.working || vm.hasRouteIssue()
    val plan=vm.data.plan
    val track=vm.current
    val haptics=LocalHapticFeedback.current
    val visible=remember(plan.pins){plan.visible}
    val canManagePins=track==null && visible.isNotEmpty() && vm.canEdit
    val needsRoute=canManagePins && visible.size>=2
    var confirmClear by remember { mutableStateOf(false) }
    fun flip(next:Boolean){
        if(next!=expanded){
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onExpand(next)
        }
    }
    if(confirmClear)AlertDialog(onDismissRequest={confirmClear=false}, title={Text("清空当前路线？")},
        confirmButton={TextButton(onClick={confirmClear=false;vm.reset();onExpand(false)}){Text("清空")}},
        dismissButton={TextButton(onClick={confirmClear=false}){Text("取消")}})
    if(vm.drawingMap) {
        DrawingToolbar(vm,native,modifier,expanded,::flip){confirmClear=true}
        return
    }
    LaunchedEffect(visible.isEmpty()) { if(visible.isEmpty()) onExpand(false) }
    val corners = when {
        classic -> RoundedCornerShape(17.dp)
        atlas -> RoundedCornerShape(14.dp)
        else -> RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp)
    }
    GlassSurface(modifier.heightIn(max=maxHeight), shape=corners, elevation=if (classic) 9.dp else 5.dp, strong=!classic) {
        Column(Modifier.fillMaxWidth().animateContentSize(spring(.94f,790f))
            .padding(horizontal=14.dp).padding(bottom=if (atlas) 3.dp else 9.dp)) {
            val first=visible.firstOrNull()
            val last=visible.lastOrNull()
            fun name(pin:Pin?,fallback:String)=pin?.label?.ifBlank {
                vm.places[bucket(pin.point)]?.title?.takeIf{it.isNotBlank()} ?: fallback
            } ?: fallback
            val join=if(plan.legCount>0)"${name(first,"起点")} → ${name(last,"终点")}  ·  共 ${plan.legCount} 段" else ""
            Column(Modifier.fillMaxWidth().pointerInput(expanded){
                var dy=0f
                detectVerticalDragGestures(onDragStart={dy=0f},onDragEnd={
                    if(abs(dy)>18.dp.toPx())flip(dy<0)
                }){change,delta->dy+=delta;change.consume()}
            }.clickable(enabled=visible.isNotEmpty()){flip(!expanded)}
                .padding(vertical=if(small)3.dp else 5.dp)) {
                Box(Modifier.align(Alignment.CenterHorizontally).width(30.dp).height(4.dp).background(Glass.current.handle,CircleShape))
                Spacer(Modifier.height(4.dp))
                if(track!=null) {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        val prefix = if (retained) "原路线 · " else ""
                        Text(prefix + plan.title.ifBlank{"骑行路线"},
                            Modifier.weight(1f),fontWeight=FontWeight.Bold,color=c.ink,
                            fontSize=if (classic) 16.sp else 17.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                        if (!classic && !expanded && (layout != WorkspaceLayout.SUMMIT || retained)) {
                            Text("${track.km} km", Modifier.padding(start=8.dp), color=c.ink, fontSize=15.sp,
                                fontWeight=FontWeight.SemiBold, style=TabularStyle, maxLines=1)
                        }
                        if(vm.working)CircularProgressIndicator(modifier=Modifier.padding(start=8.dp).size(14.dp),strokeWidth=2.dp)
                        if (expanded || !classic) Mark(if (expanded) "chevronDown" else "chevronUp", c.muted, 18)
                    }
                    val status = when {
                        vm.working -> vm.routeStage.ifEmpty { "正在规划路线" }
                        vm.hasRouteIssue() -> "修改未完成，点此查看原因"
                        !expanded && (atlas || roadbook) -> ""
                        else -> join
                    }
                    if (status.isNotBlank()) Text(status,
                        color=if (vm.hasRouteIssue() && !vm.working) c.orange else c.muted, fontSize=12.sp,
                        maxLines=1,overflow=TextOverflow.Ellipsis)
                }else if(needsRoute && vm.initialized && !vm.working) {
                    RouteIssueText(vm,expanded)
                }else {
                    Text(when{
                        !vm.initialized -> "正在准备地图"
                        vm.working -> vm.routeStage.ifEmpty { "正在规划路线" }
                        visible.isEmpty() && vm.desktopInputMode -> "双击设起点，单击添加途经点"
                        visible.isEmpty() -> "长按地图或搜索地点开始规划"
                        visible.size==1 && vm.desktopInputMode -> "点击地图设置终点"
                        visible.size==1 -> "长按地图或搜索设置终点"
                        else -> "当前路线仅支持查看"
                    },fontSize=14.sp,color=c.ink,maxLines=2)
                    if(visible.size==1)Text("起点 · "+name(first,"已选位置"),fontSize=12.sp,color=c.muted,maxLines=1,overflow=TextOverflow.Ellipsis)
                }
                if(vm.working)LinearProgressIndicator(Modifier.padding(top=4.dp).fillMaxWidth().height(2.dp),color=c.green)
            }
            if(track!=null && (classic || expanded)) {
                RouteFigures(track,small)
                if(!expanded) Box(Modifier.clickable{flip(true)}.padding(vertical=if(small)2.dp else 5.dp)) {
                    ElevationRibbon(track,if(small)28.dp else 40.dp)
                }
            }
            if (track != null && !expanded && !classic && !retained) {
                RouteOverview(vm, native, track, small) { flip(true) }
            }
            if(expanded){
                Column(Modifier.fillMaxWidth().weight(1f,fill=false).verticalScroll(rememberScrollState()).padding(vertical=6.dp),
                    verticalArrangement=Arrangement.spacedBy(8.dp)){
                    if(track!=null && vm.hasRouteIssue()){
                        RouteIssueText(vm,expanded=true)
                        Row { RouteRecoveryActions(vm){flip(false)} }
                    }
                    if (roadbook && track != null && vm.canEdit && !vm.working) {
                        EditableWaypoints(vm, native) { flip(false) }
                    }
                    if(track!=null)ElevationSheet(
                        track=track,compact=false,focusedRisk=vm.focusedRisk,dismissedKeys=plan.dismissedRisks,
                        onFocusRisk={risk->vm.focusRisk(risk); native.center(risk.midPoint,15.0)},
                        onDismissRisk=vm::dismissRisk,onClearFocusedRisk={vm.focusRisk(null)},
                        onHover={vm.profileCursor=it}
                    )
                    if(canManagePins){
                        EditableWaypoints(vm,native) {
                            flip(false)
                            vm.mapEditing=true
                        }
                    }else if (!roadbook || !vm.canEdit || vm.working) {
                        Text("途经点",color=c.ink,fontWeight=FontWeight.Bold,fontSize=14.sp)
                        visible.forEachIndexed{index,pin->
                            val marker=when(index){0->"起";visible.lastIndex->"终";else->index.toString()}
                            Row(Modifier.fillMaxWidth().heightIn(min=44.dp).clickable{
                                flip(false)
                                native.focusStop(pin.point)
                            },verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                Box(Modifier.size(23.dp).background(c.pale,CircleShape),contentAlignment=Alignment.Center){
                                    Text(marker,color=c.green,fontWeight=FontWeight.Bold,fontSize=12.sp)
                                }
                                Text(name(pin,"途经点 ${index+1}"),Modifier.weight(1f),fontSize=14.sp,color=c.ink,
                                    maxLines=1,overflow=TextOverflow.Ellipsis)
                                Mark("locate",c.muted,15)
                            }
                        }
                        for((i,cue)in plan.cues.withIndex()){
                            Text("${i+1} · "+cue.text.ifBlank{cue.kind.label},Modifier.fillMaxWidth().clickable {
                                flip(false)
                                native.focusStop(cue.point)
                            }.padding(vertical=9.dp),color=c.muted,fontSize=13.sp)
                        }
                    }
                    if(!track?.risks.isNullOrEmpty())RiskReviewSection(vm,native)
                }
            }
            when {
                track!=null && !classic && !expanded -> OverviewActions(vm, native, track, ::flip) { confirmClear=true }
                track!=null -> Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(9.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    BoxWithConstraints(Modifier.weight(1f)) {
                        val compact=maxWidth<228.dp
                        val ready=!vm.working && vm.initialized
                        Button(onClick={
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            vm.sharing=true
                        },enabled=ready,modifier=Modifier.fillMaxWidth().heightIn(min=44.dp),contentPadding=PaddingValues(horizontal=4.dp)){
                            Mark("send",LocalContentColor.current,15)
                            Text(" 发给码表",
                                fontSize=if(compact)14.sp else 12.sp,fontWeight=FontWeight.SemiBold,maxLines=1,
                                overflow=TextOverflow.Ellipsis)
                        }
                    }
                    if(vm.hasRouteIssue()) DrawingTool("查看未完成的修改","warning",tint=MaterialTheme.colorScheme.error) {
                        flip(!expanded)
                    }
                    MapMore(vm,native,expanded,::flip){confirmClear=true}
                }
                canManagePins -> Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement=Arrangement.spacedBy(4.dp),
                    verticalAlignment=Alignment.CenterVertically
                ) {
                    TextButton(onClick={flip(!expanded)}){Text(if(expanded)"收起路点" else "管理路点")}
                    if(needsRoute)RouteRecoveryActions(vm){flip(false)}
                    if(vm.canUndo) TextButton(onClick=vm::undo){Text("撤销")}
                    TextButton(onClick={confirmClear=true}){Text("清空")}
                }
            }
        }
    }
}
