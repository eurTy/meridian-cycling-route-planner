package cn.meridian.pocket

import android.os.SystemClock
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.spring
import androidx.compose.animation.Crossfade
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import kotlinx.coroutines.delay
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.core.view.WindowCompat

@Composable
fun MeridianUI(
    vm: Planner,
    map: NativeMap?,
    onExport: (ExportRequest) -> Unit,
    onImport: () -> Unit,
    openBook: () -> Unit
) {
    val view = LocalView.current
    val activity = view.context as ComponentActivity
    val appearance = remember(activity) {
        activity.getSharedPreferences("meridian-appearance", android.content.Context.MODE_PRIVATE)
    }
    var workspace by remember(appearance) {
        mutableStateOf(resolveLayout(appearance.getString(WorkspaceLayout.PREFERENCE_KEY, null)))
    }
    val c = remember(workspace, vm.dark) { workspace.palette(vm.dark) }
    val g = remember(c, workspace) { workspace.surfaces(vm.dark, c) }
    SideEffect {
        WindowCompat.getInsetsController(activity.window, view).apply {
            isAppearanceLightStatusBars = !vm.dark
            isAppearanceLightNavigationBars = !vm.dark
        }
    }
    val scheme = if (vm.dark) darkColorScheme() else lightColorScheme()
    val tab = vm.tab
    val holder = rememberSaveableStateHolder()
    val landscape = androidx.compose.ui.platform.LocalConfiguration.current.orientation ==
        android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val hideTabs = tab == AppTab.MAP && (vm.immersiveMap || landscape && vm.drawingMap)
    var confirmNew by rememberSaveable { mutableStateOf(false) }
    val newRoute: () -> Unit = {
        vm.reset()
        vm.navigate(AppTab.MAP)
        vm.mapEditing = true
    }
    val onPreview: (MeridianDb.RideRow) -> Unit = { vm.previewLibraryRide(it) }
    BackHandler(enabled = tab != AppTab.HOME || vm.opening) {
        when {
            vm.opening -> vm.dismissBook()
            vm.previewingRide != null -> { vm.previewingRide = null; vm.navigate(AppTab.RECORDS) }
            vm.freehandMode -> vm.cancelFreehand()
            vm.editing -> vm.cancel()
            vm.showSearch -> vm.cancelSearch()
            vm.immersiveMap -> vm.immersiveMap = false
            vm.mapEditing -> vm.finishMapEdit()
            else -> vm.navigate(AppTab.HOME)
        }
    }
    val navigationStart = remember(tab) { SystemClock.elapsedRealtime() }
    LaunchedEffect(tab) {
        withFrameNanos {}
        android.util.Log.i(TAG, "tabFrame=$tab elapsedMs=" + (SystemClock.elapsedRealtime()-navigationStart))
    }
    LaunchedEffect(vm.message) {
        if (vm.message != null) { delay(3000); vm.message = null }
    }
    val numerals = remember {
        val base = Typography()
        fun TextStyle.numeric() = copy(fontFeatureSettings = "tnum")
        Typography(
            displayLarge=base.displayLarge.numeric(), displayMedium=base.displayMedium.numeric(),
            displaySmall=base.displaySmall.numeric(), headlineLarge=base.headlineLarge.numeric(),
            headlineMedium=base.headlineMedium.numeric(), headlineSmall=base.headlineSmall.numeric(),
            titleLarge=base.titleLarge.numeric(), titleMedium=base.titleMedium.numeric(),
            titleSmall=base.titleSmall.numeric(), bodyLarge=base.bodyLarge.numeric(),
            bodyMedium=base.bodyMedium.numeric(), bodySmall=base.bodySmall.numeric(),
            labelLarge=base.labelLarge.numeric(), labelMedium=base.labelMedium.numeric(),
            labelSmall=base.labelSmall.numeric()
        )
    }
    CompositionLocalProvider(LocalWorkspace provides workspace, Skin provides c, Glass provides g, LocalContentColor provides c.ink) {
        MaterialTheme(
            typography = numerals,
            colorScheme = scheme.copy(
                primary = c.green,
                onPrimary = if (workspace == WorkspaceLayout.CLASSIC && vm.dark) Color(0xff08291f) else c.onAccent,
                onSurface = c.ink,
                onSurfaceVariant = c.muted,
                background = c.paper,
                surface = c.paper,
                surfaceContainer = c.paper,
                outlineVariant = c.rule,
                secondaryContainer = c.pale,
                onSecondaryContainer = c.ink
            )
        ) {
            Box(Modifier.fillMaxSize().background(c.paper).windowInsetsPadding(WindowInsets.safeDrawing)) {
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxWidth().weight(1f)) {
                        if (map != null) {
                            MapSurface(vm, map)
                            LaunchedEffect(map, vm.startupCenter) { map.moveToStartup(vm.startupCenter) }
                            LaunchedEffect(map, vm.recenterRequest) {
                                if (vm.recenterRequest > 0) map.recenterStartup(vm.startupCenter)
                            }
                            LaunchedEffect(map, vm.previewingRide) { map.refreshRidePreview() }
                        }
                        Crossfade(tab, Modifier.fillMaxSize(), animationSpec=spring(.9f,720f),label="page") { screen ->
                            holder.SaveableStateProvider(screen.name) {
                                val background = if (screen.showsMap) Modifier else Modifier
                                    .background(c.panel).pointerInput(Unit) { awaitPointerEventScope { while(true) awaitPointerEvent() } }
                                Box(Modifier.fillMaxSize().then(background)) {
                                    when (screen) {
                                        AppTab.HOME -> HomeTabScreen(vm,
                                            onConnect={ vm.showSyncSheet = true },
                                            onManage={ vm.navigate(AppTab.SETTINGS); vm.storageRequested = true },
                                            onNewRoute={ if(vm.data.plan.pins.isEmpty()) newRoute() else confirmNew=true },
                                            onPreviewRide=onPreview, onImport=openBook,
                                            onStop={ point -> vm.navigate(AppTab.MAP); map?.focusStop(point) })
                                        AppTab.MAP -> if(map != null) MapTabScreen(vm,map)
                                        AppTab.RECORDS -> RidesTabScreen(vm,openBook,onPreview)
                                        AppTab.SETTINGS -> if(map != null) SettingsTabScreen(vm,map) { next ->
                                            if (workspaceEntryEnabled) {
                                                workspace = next
                                                appearance.edit().putString(WorkspaceLayout.PREFERENCE_KEY, next.id).apply()
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (vm.previewingRide != null && tab==AppTab.MAP && !hideTabs) {
                            RidePreviewBanner(vm, Modifier.align(Alignment.TopCenter).padding(top=65.dp,start=16.dp,end=16.dp))
                        }
                        vm.message?.let { text ->
                            val placement = when {
                                tab != AppTab.MAP || vm.showSearch -> Modifier.align(Alignment.BottomCenter).padding(bottom = 64.dp)
                                vm.immersiveMap -> Modifier.align(Alignment.TopCenter).padding(top = 12.dp)
                                else -> {
                                    val bottom = map?.labelObstacles?.get("heading")?.bottom
                                    val offset = bottom?.let { with(LocalDensity.current) { it.toDp() } }
                                        ?: if (vm.drawingMap) 60.dp else 104.dp
                                    Modifier.align(Alignment.TopCenter).padding(top = offset + 8.dp)
                                }
                            }
                            GlassSurface(placement.padding(horizontal = 16.dp).clickable { vm.message=null }, strong=true) {
                                Text(publicNotice(text), Modifier.padding(horizontal=16.dp,vertical=10.dp),color=c.ink,fontSize=14.sp)
                            }
                        }
                    }
                    if(!hideTabs) BottomTabs(tab, vm::navigate)
                }
                if(confirmNew) AlertDialog(
                    onDismissRequest={confirmNew=false},title={Text("开始新路线？")},
                    text={Text("当前规划会保留在本机副本中。")},
                    confirmButton={TextButton(onClick={confirmNew=false;vm.preserveDraft(newRoute)}){Text("新建")}},
                    dismissButton={TextButton(onClick={confirmNew=false}){Text("取消")}})
                if(map != null) PlannerDialogs(vm,map,onExport,onImport)
                if (vm.stravaOffer != null) AlertDialog(
                    onDismissRequest = { vm.stravaOffer = null },
                    title = { Text("接收 Strava 应用配置？") },
                    text = { Text("来自已配对电脑「" + vm.pairedDesktop?.name.orEmpty() +
                        "」。仅接收个人应用编号和密钥，随后在手机浏览器中独立授权。") },
                    confirmButton = { TextButton(onClick = vm::receiveStravaOffer, enabled = !vm.strava.busy) { Text("接收并授权") } },
                    dismissButton = { TextButton(onClick = { vm.stravaOffer = null }) { Text("取消") } }
                )
                vm.incomingHandoff?.let { event ->
                    val row = vm.receivedRow
                    val busy = vm.working || vm.editing || vm.freehandMode || vm.opening
                    AlertDialog(
                        onDismissRequest = { vm.incomingHandoff = null },
                        title = { Text("收到新路线") },
                        text = {
                            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(event.title.ifBlank { "未命名路线" }, fontWeight = FontWeight.SemiBold,
                                    maxLines = 3, overflow = TextOverflow.Ellipsis)
                                if (row != null) {
                                    Text(row.incomingSummary(event.sections.size))
                                    if (vm.data.hasUnsavedPlanning(vm.mapEditing, vm.routeSaved)) {
                                        Text("打开后当前未保存规划将自动保留")
                                    }
                                    if (busy) Text("请完成当前操作后再打开路线")
                                } else if (vm.receiptIssue.isEmpty()) {
                                    LinearProgressIndicator(Modifier.fillMaxWidth())
                                }
                                if (vm.receiptIssue.isNotEmpty()) {
                                    Text(vm.receiptIssue)
                                    TextButton(onClick = vm::retryReceipt) { Text("重试") }
                                }
                            }
                        },
                        confirmButton = {
                            Column(Modifier.fillMaxWidth()) {
                                Button(onClick = vm::acceptHandoff, enabled = row != null && !busy,
                                    modifier = Modifier.fillMaxWidth()) { Text("打开路线") }
                                OutlinedButton(onClick = vm::shareHandoff, enabled = row != null,
                                    modifier = Modifier.fillMaxWidth()) { Text(ExportCatalog.SHEET_TITLE) }
                                TextButton(onClick = { vm.incomingHandoff = null }, modifier = Modifier.fillMaxWidth()) {
                                    Text("稍后查看")
                                }
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun PlannerDialogs(vm:Planner,native:NativeMap,onExport:(ExportRequest)->Unit,onImport:()->Unit) {
    val c=Skin.current
    val haptic=androidx.compose.ui.platform.LocalHapticFeedback.current
    when {
        vm.opening -> OpenBookDialog(vm)
        vm.showOfflineDetails -> OfflineDetails(vm)
        vm.library.visible -> SegmentsSheet(vm,native,onImport)
        vm.showLayersSheet -> MapLayersSheet(vm)
        vm.showSyncSheet -> DeviceSyncSheet(vm)
        vm.showCopies -> CopiesSheet(vm)
        vm.sharing -> ExportSheet(vm){ haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove);onExport(it);if(vm.relay==null)vm.closeShare() }
    }
    if (vm.pending != null) PlaceSheet(vm)
    if (vm.selectedPin >= 0) GuideSheet(vm)
    if (vm.editingCue != null) CueEditorSheet(vm, vm.editingCue!!)
    if (vm.routeMenuPoint != null) {
        val pt = vm.routeMenuPoint!!
        Sheet("路线操作", { vm.routeMenuPoint = null }) {
            if (vm.canEdit) LineAction("在此插入途经点", "插入") {
                vm.routeMenuPoint = null
                vm.insertViaAt(pt)
            }
            if (vm.canEdit) {
                LineAction("设 150 m 禁行避让点", "避让") {
                    vm.routeMenuPoint = null
                    vm.addAvoidPoint(pt)
                }
                LineAction("添加提示点", "添加") {
                    vm.routeMenuPoint = null
                    vm.editingCue = CuePoint(point = pt)
                }
            }
            if (vm.data.plan.pins.any { it.shape } && vm.canEdit) {
                LineAction("清除本段改道", "清除") {
                    vm.routeMenuPoint = null
                    vm.clearLegBendsAt(pt)
                }
            }
            if (vm.canEdit) LineAction("设为起点", "起") {
                vm.routeMenuPoint = null
                vm.pending = SearchHit(pt, "")
                vm.place(0)
            }
            if (vm.canEdit) LineAction("设为终点", "终") {
                vm.routeMenuPoint = null
                vm.pending = SearchHit(pt, "")
                vm.place(2)
            }
        }
    }
    if (vm.pinMenuIndex in vm.data.plan.pins.indices) {
        val idx = vm.pinMenuIndex
        val pin = vm.data.plan.pins[idx]
        val visIndices = vm.data.plan.pins.indices.filterNot { vm.data.plan.pins[it].shape }
        val visPos = visIndices.indexOf(idx)
        val title = when {
            pin.shape -> "改道点操作"
            visPos == 0 -> "起点操作"
            visPos == visIndices.lastIndex && visIndices.size >= 2 -> "终点操作"
            visPos > 0 -> "途经点 $visPos 操作"
            else -> "路点操作"
        }
        var labelDraft by remember(idx, pin.label) { mutableStateOf(pin.label) }
        Sheet(title, { vm.pinMenuIndex = -1 }, opaque = true) {
            Text(
                String.format(java.util.Locale.US, "%.4f, %.4f", pin.point.lon, pin.point.lat),
                color = c.muted,
                fontSize = 12.sp,
                style = TabularStyle,
                modifier = Modifier.padding(horizontal = 8.dp)
            )
            Spacer(Modifier.height(8.dp))
            if (vm.canEdit) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    androidx.compose.foundation.text.BasicTextField(
                        value = labelDraft,
                        onValueChange = { labelDraft = it.take(48) },
                        singleLine = true,
                        textStyle = androidx.compose.ui.text.TextStyle(color = c.ink, fontSize = 13.5.sp),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(c.green),
                        decorationBox = { inner ->
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .border(1.dp, Glass.current.hairline, RoundedCornerShape(8.dp))
                                    .padding(horizontal = 10.dp, vertical = 9.dp)
                            ) {
                                if (labelDraft.isEmpty()) {
                                    Text("输入名称或备注", color = c.muted, fontSize = 13.sp)
                                }
                                inner()
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        "保存",
                        color = c.green,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                vm.labelPin(idx, labelDraft)
                                vm.pinMenuIndex = -1
                            }
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                    )
                }
                HorizontalDivider(color = Glass.current.hairline, thickness = 1.dp)
            }
            if (vm.canEdit && !pin.shape) {
                LineAction("在此添加提示点", "标注", "设为补给、垭口或地标提醒") {
                    vm.pinMenuIndex = -1
                    vm.editingCue = CuePoint(point = pin.point, text = pin.label)
                }
                if (visPos > 0) {
                    LineAction("设为起点", "起") {
                        vm.pinMenuIndex = -1
                        vm.movePinToEndpoint(idx, asStart = true)
                    }
                }
                if (visPos in 0 until visIndices.lastIndex) {
                    LineAction("设为终点", "终") {
                        vm.pinMenuIndex = -1
                        vm.movePinToEndpoint(idx, asStart = false)
                    }
                }
                if (visPos > 0) {
                    LineAction("上移一位", "↑") {
                        vm.pinMenuIndex = -1
                        vm.reorderPin(idx, visIndices[visPos - 1])
                    }
                }
                if (visPos in 0 until visIndices.lastIndex) {
                    LineAction("下移一位", "↓") {
                        vm.pinMenuIndex = -1
                        vm.reorderPin(idx, visIndices[visPos + 1])
                    }
                }
            }
            if (pin.shape && vm.canEdit) {
                LineAction("转为正式途经点", "保留") {
                    vm.pinMenuIndex = -1
                    vm.changePin(idx, true)
                }
            }
            LineAction("定位到此点", "查看") {
                vm.pinMenuIndex = -1
                native.center(pin.point)
            }
            if (vm.canEdit) {
                HorizontalDivider(color = Glass.current.hairline, thickness = 1.dp)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 50.dp)
                        .clip(shape)
                        .clickable {
                            vm.pinMenuIndex = -1
                            vm.changePin(idx, false)
                        }
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "删除此路点",
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f)
                    )
                    Text("删除", color = MaterialTheme.colorScheme.error, fontSize = 12.5.sp)
                }
            }
        }
    }

}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Sheet(
    title: String,
    dismiss: () -> Unit,
    opaque: Boolean = false,
    body: @Composable ColumnScope.() -> Unit
) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val sheetBg = if (opaque) Glass.current.glassStrongBg.copy(alpha = 1f) else Glass.current.glassStrongBg
    ModalBottomSheet(
        onDismissRequest = dismiss,
        sheetState = state,
        containerColor = sheetBg,
        shape = if (LocalWorkspace.current == WorkspaceLayout.CLASSIC) RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
            else RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp)
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(start = 18.dp, end = 18.dp, bottom = 20.dp)
        ) {
            Text(title, color = Skin.current.ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(12.dp))
            body()
        }
    }
}

@Composable
internal fun LineAction(name: String, action: String, detail: String = "", tap: () -> Unit) {
    val c = Skin.current
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(shape)
            .clickable(onClick = tap)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(name, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (detail.isNotBlank()) Text(detail, color = c.muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(6.dp))
        Text(action, color = c.green, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
    }
}
