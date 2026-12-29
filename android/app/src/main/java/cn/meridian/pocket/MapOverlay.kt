package cn.meridian.pocket

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.*

import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.draw.rotate

import android.graphics.RectF
import kotlinx.coroutines.delay
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.SymbolLayer

/** Narrow viewport probes exclude route graphics and avoid decoding every building. */
@Composable
private fun BasemapCoverage(vm:Planner, native:NativeMap) {
    val style=native.style ?: return
    val map=native.map ?: return
    if(!vm.mapVisible || native.disposed)return
    val layers=remember(style) {
        style.layers.mapNotNull { layer ->
            val source = when (layer) {
                is LineLayer -> layer.sourceId
                is FillLayer -> layer.sourceId
                is SymbolLayer -> layer.sourceId
                else -> null
            }
            layer.id.takeIf { source == "openmaptiles" || source == "offline" }
        }.toTypedArray()
    }
    if(layers.isEmpty() || native.cameraMoving)return
    LaunchedEffect(style,native.labelGeneration,vm.offlineState.kind) {
        delay(if(native.offlineDisplay) 950L else 3400L)
        val w=native.view.width.toFloat()
        val h=native.view.height.toFloat()
        if(w<=0 || h<=0)return@LaunchedEffect
        repeat(3) { pass ->
            if(native.disposed || native.style !== style || native.cameraMoving)return@LaunchedEffect
            val visible=listOf(.5f,.25f,.75f).any { fraction ->
                map.queryRenderedFeatures(RectF(0f,h*fraction-2,w,h*fraction+2),*layers).isNotEmpty() ||
                    map.queryRenderedFeatures(RectF(w*fraction-2,0f,w*fraction+2,h),*layers).isNotEmpty()
            }
            if(visible || pass==1)native.reportCoverage(style,visible)
            if(visible)return@LaunchedEffect
            if(pass<2)delay(if(pass==0)1200L else 5000L)
        }
    }
}

@Composable
internal fun MapSurface(vm:Planner,native:NativeMap) {
    AndroidView(factory={ native.view },modifier=Modifier.fillMaxSize())
    if(vm.mapVisible)ProjectedMapLabels(vm,native)
    BasemapCoverage(vm,native)
    LaunchedEffect(vm.onlineMap,vm.mapStyleRevision,vm.basemap,vm.hillshade,vm.showContours,vm.dark){
        native.ensureOnlineStyleIfNeeded()
    }
    LaunchedEffect(vm.data,vm.places,vm.editing,vm.preview,vm.progressLine,vm.focusRequest,vm.showAlternatives,vm.showHeatmap,
        vm.focusedRisk,vm.freehandPoints,vm.freehandMode,vm.mapEditing,vm.tab,
        vm.immersiveMap) {
        native.plot(vm.data,vm.editing,vm.preview,vm.focusRequest)
    }
    val track=vm.preview ?: vm.current
    val cursor=vm.profileCursor
    LaunchedEffect(cursor,track,native.activeCrs,vm.tab){
        val point=if(cursor!=null && vm.tab==AppTab.MAP)track?.at(cursor) else null
        native.updateCursorMarker(point)
        if(point!=null)native.ensureVisible(point)
    }
}

@Composable
internal fun MapSearchBar(vm:Planner,native:NativeMap,maxHeight:Dp){
    val c=Skin.current
    val g=Glass.current
    val opened=vm.showSearch
    val keyboard=LocalSoftwareKeyboardController.current
    val requester=remember{FocusRequester()}
    var query by remember {mutableStateOf("")}
    var sent by remember {mutableStateOf("")}
    val paired=vm.pairedDesktop
    val online=vm.linkState is LinkState.Online
    val saved=vm.routeSaved
    val haptic=LocalHapticFeedback.current
    fun clear(){
        vm.cancelSearch()
        query=""
        sent=""
        keyboard?.hide()
    }
    fun submit(){
        if(query.isBlank())return
        sent=query.trim()
        vm.search(sent)
        keyboard?.hide()
    }
    LaunchedEffect(opened){
        if(opened) {
            requester.requestFocus()
            keyboard?.show()
        } else {
            query=""
            sent=""
        }
    }
    GlassSurface(Modifier.fillMaxWidth(),shape=RoundedCornerShape(14.dp),strong=true){
        Column(Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=4.dp)){
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val narrow=maxWidth<330.dp
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(if(narrow) 5.dp else 8.dp)){
                    if(!opened){
                        Row(Modifier.clip(RoundedCornerShape(10.dp)).clickable { vm.showSyncSheet=true }
                            .background(c.green.copy(.07f)).heightIn(min=44.dp).padding(horizontal=4.dp),
                            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                            Box(Modifier.size(26.dp).background(g.emeraldFill,RoundedCornerShape(7.dp)),contentAlignment=Alignment.Center) {
                                Mark("logo",Color.White,21)
                            }
                            if(!narrow || paired!=null)Column(Modifier.widthIn(max=58.dp)) {
                                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(3.dp)){
                                    Box(Modifier.size(6.dp).background(if(online)c.green else c.muted,CircleShape))
                                    Text(if(online)"已连电脑" else if(paired!=null)"未连接" else "连接电脑",
                                        color=if(online)c.green else c.ink,fontSize=11.sp,maxLines=1,overflow=TextOverflow.Ellipsis,fontWeight=FontWeight.SemiBold)
                                }
                                Text(paired?.name ?: "Meridian",color=c.muted,fontSize=10.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                            }
                        }
                    }
                    Row(Modifier.weight(1f).heightIn(min=40.dp).clip(RoundedCornerShape(10.dp)).background(g.slotBg)
                        .then(if(opened) Modifier else Modifier.clickable{vm.showSearch=true}).padding(horizontal=8.dp),
                        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                        Mark("search",c.muted,17)
                        val hint=if(narrow && !opened)"地点、路线、坐标" else "搜索地点、路线、经纬度"
                        if(!opened)Text(hint,color=c.muted,fontSize=if(narrow)12.sp else 13.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                        else BasicTextField(query,{query=it}, Modifier.weight(1f).focusRequester(requester)
                            .semantics{contentDescription="搜索地点、路线、经纬度"},singleLine=true,
                            cursorBrush=SolidColor(c.green),textStyle=TextStyle(color=c.ink,fontSize=14.sp),
                            keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),
                            keyboardActions=KeyboardActions(onSearch={submit()}),
                            decorationBox={ field -> Box{
                                if(query.isEmpty())Text(hint,color=c.muted,fontSize=13.sp,maxLines=1)
                                field()
                            } })
                        if(opened && query.isNotEmpty())Box(Modifier.size(32.dp).clickable{query="";sent=""},contentAlignment=Alignment.Center){Mark("close",c.muted,17)}
                    }
                    if(opened) {
                        TextButton(onClick=::submit,enabled=query.isNotBlank(),contentPadding=PaddingValues(2.dp),modifier=Modifier.width(44.dp)){Text("搜索")}
                        TextButton(onClick=::clear,contentPadding=PaddingValues(2.dp),modifier=Modifier.width(44.dp)){Text("取消",color=c.muted)}
                    } else Column(
                        Modifier.width(44.dp).heightIn(min=44.dp).clip(RoundedCornerShape(10.dp))
                            .clickable(enabled=vm.current!=null && !vm.working && !saved){
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                vm.saveCurrentRoute()
                            }, horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center
                    ){
                        val tint=if(vm.current==null)c.muted else if(saved)c.green else c.ink
                        Canvas(Modifier.size(19.dp)) {
                            val w=size.width
                            val path=Path().apply{
                                moveTo(w*.2f,w*.93f);lineTo(w*.2f,w*.15f);lineTo(w*.8f,w*.15f)
                                lineTo(w*.8f,w*.93f);lineTo(w*.5f,w*.7f);close()
                            }
                            if(saved)drawPath(path,tint.copy(.18f))
                            drawPath(path,tint,style=Stroke(1.5.dp.toPx(),join=StrokeJoin.Round))
                        }
                        Text(if(saved)"已保存" else "保存",color=tint,fontSize=10.5.sp,maxLines=1)
                    }
                }
            }
            if(opened){
                val matches=remember(vm.myBooks,query) {
                    if(query.isBlank())emptyList() else vm.myBooks.filter{it.title.contains(query.trim(),ignoreCase=true)}.take(4)
                }
                Column(Modifier.heightIn(max=(maxHeight-72.dp).coerceAtLeast(48.dp)).verticalScroll(rememberScrollState())){
                    matches.forEach{row -> MapSearchResult("路线 · "+row.title,"%.2f km".format(row.distanceM/1000.0)){
                        clear()
                        vm.openLibraryRow(row)
                    }}
                    if(sent.isNotBlank() && sent==query.trim()){
                        if(vm.searching)LinearProgressIndicator(Modifier.fillMaxWidth(),color=c.green)
                        else if(vm.results.isEmpty() && matches.isEmpty())Text("没有找到匹配地点或路线",Modifier.padding(12.dp),color=c.muted,fontSize=13.sp)
                        vm.results.forEach{ hit ->
                            MapSearchResult(hit.label,hit.detail){
                                clear()
                                native.center(hit.point)
                                vm.pending=hit
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MapSearchResult(label:String,detail:String,onClick:()->Unit){
    val c=Skin.current
    Column(Modifier.fillMaxWidth().clickable(onClick=onClick).padding(10.dp)) {
        Text(label,fontWeight=FontWeight.SemiBold,color=c.ink,maxLines=1,overflow=TextOverflow.Ellipsis)
        if(detail.isNotBlank())Text(detail,color=c.muted,fontSize=12.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
    }
}
