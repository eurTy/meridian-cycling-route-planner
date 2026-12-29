package cn.meridian.pocket

import androidx.compose.animation.core.spring

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlin.math.*

import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.draw.rotate

@Composable
internal fun Modifier.avoidMapLabels(native:NativeMap,key:String):Modifier {
    DisposableEffect(native,key){onDispose{native.labelObstacles.remove(key)}}
    return onGloballyPositioned { native.labelObstacles[key]=it.boundsInParent() }
}

internal val Planner.drawingMap get() = mapEditing || editing || freehandMode

internal fun Plan.shortStrategyLabel() = if (isMixedStrategy) "混合" else when (mode) {
    Strategy.SHORT -> "最短"
    Strategy.MAIN -> "大路"
    Strategy.CLIMB -> "少爬"
}

@Composable
internal fun MapTabScreen(vm:Planner,native:NativeMap){
    val c=Skin.current
    val density=LocalDensity.current.density
    var top by remember{mutableIntStateOf(0)}
    var bottom by remember{mutableIntStateOf(0)}
    var scaleHeight by remember{mutableIntStateOf(0)}
    var right by remember{mutableIntStateOf(0)}
    var expanded by remember{mutableStateOf(false)}
    var risks by remember{mutableStateOf(false)}
    val layout = LocalWorkspace.current
    val classic = layout == WorkspaceLayout.CLASSIC
    val immersive=vm.immersiveMap
    val edit=vm.editing
    BoxWithConstraints(Modifier.fillMaxSize()){
        val drawing=vm.drawingMap
        val hasOverview = vm.current != null && !expanded && !vm.working && !vm.hasRouteIssue() && vm.previewingRide == null
        val side=!drawing && maxWidth>680.dp && maxWidth>maxHeight
        val sideWidth=if(side)minOf(maxWidth*.41f,384.dp) else 0.dp
        val docked = !drawing && !side && !classic && layout != WorkspaceLayout.ATLAS
        val dockPx=if(side || vm.previewingRide!=null)0 else bottom
        val dock=(dockPx/density).dp
        val upper=(top/density).dp
        val freeHeight=(maxHeight-dock-upper).coerceAtLeast(80.dp)
        val searchHeight=maxHeight*.62f
        val showScale=!expanded && (drawing || freeHeight>136.dp)
        val scalePx=if(showScale)maxOf(scaleHeight,((if(drawing) 11 else 34)*density).roundToInt()) else 0
        val insets=if(immersive)ViewportInsets() else ViewportInsets(
            leftPx=(sideWidth.value*density).roundToInt(),topPx=top,rightPx=right,bottomPx=dockPx+scalePx)
        LaunchedEffect(native,insets,vm.tab,vm.showSearch) {
            if(vm.tab==AppTab.MAP && !vm.showSearch)native.updateViewportInsets(insets)
        }
        if(!immersive && !vm.showSearch){
            if(!drawing && !vm.working && vm.showAlternatives && !expanded && vm.previewingRide==null && vm.progressLine==null){
                AlternativeHint(vm,native, constraints.maxWidth, constraints.maxHeight)
            }
            val spec=remember(native.cameraLat,native.cameraZoom,native.metersPerPixel,density){
                MapViewport.computeScaleBar(native.cameraLat,native.cameraZoom,density,native.metersPerPixel.takeIf{it>0})
            }
            if(showScale) {
                Column(Modifier.align(Alignment.BottomStart).padding(start=sideWidth+12.dp,bottom=dock)
                    .onSizeChanged{scaleHeight=it.height}.avoidMapLabels(native,"scale")) {
                    if(!drawing)MapScaleBar(spec)
                    Text((if(native.offlineDisplay)BasemapId.OSM else vm.basemap).attribution,Modifier.background(c.paper.copy(.62f),RoundedCornerShape(3.dp))
                        .padding(horizontal=3.dp),fontSize=8.sp,lineHeight=10.sp,color=c.ink,maxLines=1)
                }
            }
            if(!expanded || side)MapActionRail(vm,native,Modifier.align(Alignment.BottomEnd)
                .padding(bottom=dock+6.dp,end=12.dp).heightIn(max=freeHeight-8.dp)
                .onSizeChanged{right=it.width+(12*density).roundToInt()}.avoidMapLabels(native,"rail"),freeHeight)
            if(edit || native.placingWithCrosshair)Crosshair(Modifier.align(Alignment.Center).avoidMapLabels(native,"crosshair"))
            if(vm.previewingRide==null)MapRouteDrawer(vm,native,expanded,{expanded=it},
                modifier=Modifier.align(if(side)Alignment.CenterStart else Alignment.BottomCenter)
                    .then(if(side) Modifier.width(sideWidth) else if(drawing) Modifier.wrapContentWidth() else Modifier.fillMaxWidth())
                    .then(if (docked) Modifier else Modifier.padding(horizontal=10.dp,vertical=8.dp))
                    .onSizeChanged{bottom=it.height+if (docked) 0 else (16*density).roundToInt()}.avoidMapLabels(native,"card"),
                maxHeight=(if(side)maxHeight-22.dp else maxHeight-upper-60.dp).coerceAtLeast(104.dp),
                small=maxHeight<635.dp && !side)
        }
        if(immersive){
            if(vm.desktopInputMode)GlassIconButton({vm.immersiveMap=false},
                Modifier.align(Alignment.TopEnd).padding(12.dp).semantics{contentDescription="退出全图"},CircleShape){
                Mark("exitFullscreen",c.ink)
            }
        }else {
            val smallHeader=drawing && !vm.showSearch
            Column(Modifier.align(if(smallHeader)Alignment.TopEnd else Alignment.TopCenter)
                .padding(start=sideWidth+10.dp,end=10.dp,top=8.dp)
                .then(if(smallHeader)Modifier.wrapContentWidth() else Modifier.fillMaxWidth()).onSizeChanged{if(!vm.showSearch)top=it.height+(10*density).roundToInt()}.avoidMapLabels(native,"heading")) {
                androidx.compose.animation.Crossfade(smallHeader,
                    animationSpec=spring(.91f,760f),label="MapEditHeader") { editing ->
                    when {
                        editing -> EditHeading(vm,native.placingWithCrosshair)
                        classic || vm.showSearch -> MapSearchBar(vm,native,searchHeight)
                        else -> WorkspaceBar(vm, showDevice = !hasOverview || layout != WorkspaceLayout.RELAY)
                    }
                }
                if(!vm.showSearch && !drawing && vm.previewingRide==null)
                    MapStatsRow(vm,native,showOffline = !hasOverview || layout != WorkspaceLayout.EXPEDITION) { risks=true }
                else if(drawing && !vm.showSearch && native.baseMissing) MissingMapChip(vm,native)
            }
        }
    }
    if(risks)Sheet("路线提醒",{risks=false}){
        if(vm.current?.risks.isNullOrEmpty())Text("这条路线暂无提醒",color=c.muted)
        else RiskReviewSection(vm,native)
    }
    LaunchedEffect(vm.focusedRisk){if(vm.focusedRisk!=null){risks=false;expanded=false}}
    LaunchedEffect(vm.editing,vm.mapEditing,vm.immersiveMap){expanded=false}
    DisposableEffect(native) { onDispose { native.placingWithCrosshair = false } }
    LaunchedEffect(vm.mapEditing,vm.editing,vm.freehandMode,vm.current,vm.showSearch,immersive){
        if(!vm.mapEditing || vm.editing || vm.freehandMode || vm.current!=null || vm.showSearch || immersive)
            native.placingWithCrosshair=false
    }
    androidx.activity.compose.BackHandler(enabled=native.placingWithCrosshair){native.placingWithCrosshair=false}
    androidx.activity.compose.BackHandler(enabled=expanded){expanded=false}
}

@Composable
private fun MissingMapChip(vm: Planner, native: NativeMap) {
    val retry = vm.onlineMap
    MapStat(missingMapCaption(retry, vm.data.isolated)) {
        if(retry) native.retryBasemap()
        else if(vm.current!=null) vm.showOfflineDetails=true
        else vm.showLayersSheet=true
    }
}

@Composable
private fun MapStatsRow(vm:Planner,native:NativeMap,showOffline:Boolean,risks:()->Unit){
    val c=Skin.current
    val track=vm.current
    var menu by remember{mutableStateOf(false)}
    val haptics=LocalHapticFeedback.current
    val classic = LocalWorkspace.current == WorkspaceLayout.CLASSIC
    val dismissed=vm.data.plan.dismissedRisks
    val riskCount=remember(track,dismissed){track?.risks?.count{it.dismissKey !in dismissed}?:0}
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical=if (classic) 7.dp else 0.dp),
        horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        Box{
            MapStat(vm.data.plan.shortStrategyLabel(),"chevronDown"){ menu=true }
            DropdownMenu(expanded=menu,onDismissRequest={menu=false}) {
                Strategy.entries.forEach { mode ->
                    val selected=mode==vm.data.plan.mode && !vm.data.plan.isMixedStrategy
                    DropdownMenuItem(text={Text(mode.title,color=if(selected)c.green else c.ink)},
                        leadingIcon={if(selected)Mark("check",c.green,16)},enabled=vm.canEdit && !vm.working,
                        onClick={
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            menu=false
                            vm.strategyScope=StrategyScope.ALL
                            vm.strategy(mode)
                        })
                }
            }
        }
        if(native.baseMissing) MissingMapChip(vm,native)
        if(track!=null){
            val state=vm.offlineState
            if(showOffline && (!native.baseMissing || state.kind==OfflineStateKind.PREPARING)) MapStat(state.caption,if(state.kind==OfflineStateKind.READY)"check" else null) {
                vm.showOfflineDetails=true
            }
            MapStat(if (vm.working) "原路线提醒 $riskCount" else "提醒 $riskCount 处",action=risks)
        }
    }
}

@Composable
private fun MapStat(text:String,icon:String?=null,action:()->Unit){
    val c=Skin.current
    val classic = LocalWorkspace.current == WorkspaceLayout.CLASSIC
    Box(Modifier.heightIn(min=if (classic) 30.dp else 48.dp).clickable(onClick=action), contentAlignment=Alignment.Center) {
      GlassSurface(shape=RoundedCornerShape(if (classic) 11.dp else 8.dp), elevation=3.dp){
        Row(Modifier.heightIn(min=if (classic) 30.dp else 32.dp).padding(horizontal=8.dp),
            horizontalArrangement=Arrangement.spacedBy(3.dp),verticalAlignment=Alignment.CenterVertically) {
            if(icon=="check")Mark(icon,c.green,13)
            Text(text,color=c.ink,fontSize=12.sp,maxLines=1,style=TabularStyle,fontWeight=FontWeight.Medium)
            if(icon=="chevronDown")Mark(icon,c.muted,13)
        }
      }
    }
}

@Composable
private fun EditHeading(vm:Planner,placing:Boolean){
    val feedback=LocalHapticFeedback.current
    val c=Skin.current
    if(vm.editing || vm.freehandMode || placing)return
    GlassSurface(shape=CircleShape,elevation=4.dp,strong=true){
        Row(verticalAlignment=Alignment.CenterVertically) {
            Box {
                var open by remember{mutableStateOf(false)}
                Row(Modifier.clickable { open=true }.height(48.dp)
                    .semantics { contentDescription = "路线策略，"+vm.data.plan.strategyLabel() }
                    .padding(start=15.dp,end=7.dp), verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(3.dp)){
                    Text(vm.data.plan.shortStrategyLabel(),color=c.ink,fontSize=13.sp,fontWeight=FontWeight.Medium)
                    Mark("chevronDown",c.muted,14)
                }
                DropdownMenu(open,{open=false}){
                    Strategy.entries.forEach{ mode->
                        val selected=mode==vm.data.plan.mode && !vm.data.plan.isMixedStrategy
                        DropdownMenuItem(text={Text(mode.title,color=if(selected)c.green else c.ink)},
                            leadingIcon={if(selected)Mark("check",c.green,16)},enabled=vm.canEdit && !vm.working,
                            onClick={open=false;vm.strategyScope=StrategyScope.ALL;vm.strategy(mode)})
                    }
                }
            }
            DrawingTool("搜索","search"){vm.showSearch=true}
            DrawingTool("撤销","undo",vm.canUndo,onClick=vm::undo)
            DrawingTool(if(vm.data.plan.portable!=null && !vm.routeSaved)"保存" else "完成","check",!vm.working,tint=c.green){
                feedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                if(vm.data.plan.portable!=null && !vm.routeSaved)vm.saveCurrentRoute()
                vm.finishMapEdit()
            }
        }
    }
}

@Composable
private fun MapActionRail(vm:Planner,native:NativeMap,modifier:Modifier,space:Dp) {
    val c=Skin.current
    val haptics=LocalHapticFeedback.current
    val layout = LocalWorkspace.current
    val classic = layout == WorkspaceLayout.CLASSIC
    val compact=vm.drawingMap || space<290.dp
    val size=if(compact && classic)44.dp else 48.dp
    val railShape=if(classic || layout==WorkspaceLayout.ATLAS)CircleShape else RoundedCornerShape(12.dp)
    Column(modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(if(compact)4.dp else 8.dp),
        horizontalAlignment=Alignment.CenterHorizontally){
        @Composable fun Tool(text:String,key:String,active:Boolean=false,action:()->Unit){
            val ink=if(active)c.green else c.ink
            GlassIconButton(onClick=action,modifier=Modifier.semantics{contentDescription=text},shape=railShape,
                size=size,accentBorder=if(active)c.green else null) {
                Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
                    when(key){
                        "compass"->Canvas(Modifier.size(19.dp).rotate(-native.cameraBearing.toFloat())){
                            val w=this.size.width
                            drawPath(Path().apply{moveTo(w*.5f,w*.03f);lineTo(w*.92f,w*.94f);lineTo(w*.5f,w*.73f)
                                lineTo(w*.08f,w*.94f);close()},ink)
                        }
                        "locate"->Canvas(Modifier.size(18.dp)){
                            val r=this.size.width*.36f
                            drawCircle(ink,r,style=Stroke(1.5.dp.toPx()))
                            drawCircle(ink,r*.53f)
                            for(i in listOf(-1,1)){
                                drawLine(ink,center+Offset(r*i,0f),center+Offset(r*i*1.4f,0f),1.5.dp.toPx())
                                drawLine(ink,center+Offset(0f,r*i),center+Offset(0f,r*i*1.4f),1.5.dp.toPx())
                            }
                        }
                        else->Mark(key,ink,18)
                    }
                    if(classic && !vm.drawingMap)Text(text,color=ink,fontSize=10.sp,lineHeight=12.sp,maxLines=1)
                }
            }
        }
        Tool("图层","layers"){vm.showLayersSheet=true}
        val tilted=native.tilted
        GlassIconButton({native.togglePerspective()},Modifier.semantics{
            contentDescription="3D 视角"
            stateDescription=if(tilted)"已开启" else "已关闭"
        },railShape,size=size,accentBorder=if(tilted)c.green else null) {
            Box(Modifier.fillMaxSize().background(if(tilted)c.green.copy(alpha=.14f) else Color.Transparent,railShape),
                contentAlignment=Alignment.Center) {
                Text(if (tilted && !classic) "2D" else "3D",color=if(tilted)c.green else c.ink,fontWeight=FontWeight.SemiBold,fontSize=14.sp)
            }
        }
        if(showOrientation(native.cameraBearing,tilted))Tool("朝向","compass",false){
            native.resetNorth()
        }
        Tool("全线","fitRoute"){native.fit()}
        if(!vm.drawingMap)Tool("修改","pencil"){
            if(vm.beginMapEdit())haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
        if(vm.desktopInputMode && !vm.drawingMap){
            if (classic) {
                ZoomGlassCapsule({native.zoom(1.0)},{native.zoom(-1.0)})
                Tool("全图","fullscreen"){vm.immersiveMap=true}
            } else {
                var open by remember { mutableStateOf(false) }
                Box {
                    Tool("缩放与全屏","zoomMenu"){open=true}
                    DropdownMenu(expanded=open,onDismissRequest={open=false}) {
                        DropdownMenuItem(text={ Text("放大地图") },leadingIcon={ Mark("plus",c.ink,18) },
                            onClick={ open=false;native.zoom(1.0) })
                        DropdownMenuItem(text={ Text("缩小地图") },leadingIcon={ Mark("minus",c.ink,18) },
                            onClick={ open=false;native.zoom(-1.0) })
                        DropdownMenuItem(text={ Text("全屏看图") },leadingIcon={ Mark("fullscreen",c.ink,18) },
                            onClick={ open=false;vm.immersiveMap=true })
                    }
                }
            }
        }
    }
}

@Composable
private fun Crosshair(modifier:Modifier){
    val c=Skin.current
    Canvas(modifier.size(48.dp)) {
        for ((color, width) in listOf(Color.White to 4.dp, c.ink to 2.dp)) {
            drawCircle(color, 12.dp.toPx(), style = Stroke(width.toPx()))
            for (i in listOf(-1, 1)) {
                drawLine(color, center + Offset(i * 8.dp.toPx(), 0f), center + Offset(i * 20.dp.toPx(), 0f), width.toPx())
                drawLine(color, center + Offset(0f, i * 8.dp.toPx()), center + Offset(0f, i * 20.dp.toPx()), width.toPx())
            }
        }
        drawCircle(c.green, 4.dp.toPx())
    }
}

@Composable
private fun ZoomGlassCapsule(onZoomIn: () -> Unit, onZoomOut: () -> Unit) {
    val c = Skin.current
    val g = Glass.current
    val inInteraction = remember { MutableInteractionSource() }
    val outInteraction = remember { MutableInteractionSource() }
    GlassSurface(shape = RoundedCornerShape(12.dp), elevation = 5.dp) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier
                    .size(44.dp)
                    .pressScale(inInteraction)
                    .clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp))
                    .clickable(interactionSource = inInteraction, indication = null, onClick = onZoomIn)
                    .semantics { contentDescription = "放大地图" },
                contentAlignment = Alignment.Center
            ) {
                Mark("plus", c.ink, 18)
            }
            Box(Modifier.width(26.dp).height(1.dp).background(g.keyEdge))
            Box(
                Modifier
                    .size(44.dp)
                    .pressScale(outInteraction)
                    .clip(RoundedCornerShape(bottomStart = 12.dp, bottomEnd = 12.dp))
                    .clickable(interactionSource = outInteraction, indication = null, onClick = onZoomOut)
                    .semantics { contentDescription = "缩小地图" },
                contentAlignment = Alignment.Center
            ) {
                Mark("minus", c.ink, 18)
            }
        }
    }
}

@Composable
private fun WorkspaceBar(vm: Planner, showDevice: Boolean) {
    val layout = LocalWorkspace.current
    val c = Skin.current
    val saved = vm.routeSaved
    val enabled = vm.canEdit && vm.current != null && !vm.working && !saved
    val shape = if (layout == WorkspaceLayout.ATLAS) CircleShape else RoundedCornerShape(12.dp)
    GlassSurface(Modifier.fillMaxWidth(), shape = shape, strong = true, elevation = 5.dp) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            val searchHint = if (layout == WorkspaceLayout.RELAY) "搜索地点或路线" else "搜索地点、路线、坐标"
            Row(Modifier.weight(1f).clip(shape).clickable { vm.showSearch = true }.heightIn(min = 48.dp)
                .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Mark("search", c.green, 20)
                Text(searchHint, color = c.muted, fontSize = 14.sp, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
            Box(Modifier.width(1.dp).height(21.dp).background(c.rule))
            if (showDevice) {
                val connected = LinkCopy.isConnectedDot(vm.linkState)
                Box(Modifier.size(48.dp).clip(shape).clickable { vm.showSyncSheet = true }
                    .semantics { contentDescription = LinkCopy.label(vm.linkState, vm.pairedDesktop?.name.orEmpty()) },
                    contentAlignment = Alignment.Center) {
                    Mark("desktop", if (connected) c.green else c.muted, 21)
                    if (connected) Box(Modifier.align(Alignment.TopEnd).padding(top = 10.dp, end = 10.dp)
                        .size(7.dp).background(c.green, CircleShape))
                }
            }
            IconButton(onClick = vm::saveCurrentRoute, enabled = enabled,
                modifier = Modifier.size(48.dp).semantics { contentDescription = if (saved) "已保存" else "保存路线" }) {
                Mark(if (saved) "bookmarkSaved" else "bookmark",
                    if (saved) c.green else if (enabled) c.ink else c.muted.copy(.6f), 24)
            }
        }
    }
}
