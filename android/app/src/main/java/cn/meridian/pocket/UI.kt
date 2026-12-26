package cn.meridian.pocket

import android.os.SystemClock
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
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
    native: NativeMap,
    onExport: (ExportRequest) -> Unit,
    onImport: () -> Unit,
    openBook: () -> Unit,
    openGpx: () -> Unit = {}
) {
    val c = if (vm.dark) night else day
    val g = if (vm.dark) darkGlass else lightGlass
    val view = LocalView.current
    val activity = view.context as ComponentActivity
    SideEffect {
        WindowCompat.getInsetsController(activity.window, view).apply {
            isAppearanceLightStatusBars = !vm.dark
            isAppearanceLightNavigationBars = !vm.dark
        }
    }
    LaunchedEffect(vm.startupCenter) {
        native.moveToStartup(vm.startupCenter)
    }
    LaunchedEffect(vm.recenterRequest) {
        if (vm.recenterRequest > 0) native.recenterStartup(vm.startupCenter)
    }
    val scheme = if (vm.dark) darkColorScheme() else lightColorScheme()
    var showIntro by rememberSaveable { mutableStateOf(true) }
    var drawerDetent by rememberSaveable { mutableStateOf(DrawerDetent.PEEK) }
    var sideCollapsed by rememberSaveable { mutableStateOf(false) }
    var lastBackAt by remember { mutableLongStateOf(0L) }

    // Smoothly lift drawer to HALF when a fresh route is produced; drop to PEEK on reset.
    val hasRoute = vm.current != null
    LaunchedEffect(hasRoute) {
        if (hasRoute && drawerDetent == DrawerDetent.PEEK) drawerDetent = DrawerDetent.HALF
    }
    LaunchedEffect(vm.recenterRequest) {
        if (vm.recenterRequest > 0) drawerDetent = DrawerDetent.PEEK
    }
    LaunchedEffect(vm.showPins) {
        if (vm.showPins) {
            drawerDetent = DrawerDetent.EXPANDED
            sideCollapsed = false
            vm.showPins = false
        }
    }
    val introReady = vm.initialized && vm.startupLocationReady && native.mapReady

    CompositionLocalProvider(Skin provides c, Glass provides g, LocalContentColor provides c.ink) {
        MaterialTheme(
            colorScheme = scheme.copy(
                primary = c.green,
                onPrimary = if (vm.dark) Color(0xff08291f) else Color.White,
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
            // Keep screen on during active ride tracking / camera follow so handlebar map stays visible.
            val keepScreenOn = vm.rideTrackingActive || vm.followMode != FollowMode.FREE
            DisposableEffect(keepScreenOn) {
                val win = activity.window
                if (keepScreenOn) win.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else win.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                onDispose { win.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            }

            // Layered back dismissal + double-back-to-exit at root map screen (prevents accidental exit).
            BackHandler(enabled = true) {
                when {
                    vm.showSyncSheet -> vm.showSyncSheet = false
                    vm.showMyBooks -> vm.showMyBooks = false
                    vm.showRidesSheet -> vm.showRidesSheet = false
                    vm.previewingRide != null -> vm.previewingRide = null
                    vm.renamingTitle -> vm.renamingTitle = false
                    vm.editingCue != null -> vm.editingCue = null
                    vm.showLayersSheet -> vm.showLayersSheet = false
                    vm.routeMenuPoint != null -> vm.routeMenuPoint = null
                    vm.pinMenuIndex >= 0 -> vm.pinMenuIndex = -1
                    vm.freehandMode -> vm.cancelFreehand()
                    vm.editing -> vm.cancel()
                    vm.showSearch -> vm.cancelSearch()
                    vm.focusedRisk != null -> vm.focusRisk(null)
                    vm.immersiveMap -> vm.immersiveMap = false
                    drawerDetent != DrawerDetent.PEEK -> drawerDetent = DrawerDetent.PEEK
                    else -> {
                        val now = SystemClock.uptimeMillis()
                        if (DrawerMath.shouldExitOnDoubleBack(now, lastBackAt)) {
                            activity.finish()
                        } else {
                            lastBackAt = now
                            Toast.makeText(activity, "再按一次返回退出", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }

            LaunchedEffect(vm.previewingRide) {
                native.refreshRidePreview()
            }
            var cursor by remember { mutableStateOf<Double?>(null) }
            var topBarHeightPx by remember { mutableIntStateOf(0) }
            var rightToolsWidthPx by remember { mutableIntStateOf(0) }
            var drawerHeightPx by remember { mutableIntStateOf(0) }
            var sideWidthPx by remember { mutableIntStateOf(0) }

            val onProfileHover: (Double?) -> Unit = { frac ->
                cursor = frac
                if (frac != null) {
                    val active = vm.preview ?: vm.current
                    if (active != null) native.ensureVisible(active.at(frac))
                }
            }

            Box(Modifier.fillMaxSize().background(c.paper)) {
                BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                    val wide = maxWidth > maxHeight && maxWidth > 560.dp
                    val maxH = maxHeight.value
                    val density = LocalDensity.current
                    val bottomDrawerDp = with(density) { drawerHeightPx.toDp() }
                    val leftSideDp = with(density) { sideWidthPx.toDp() }

                    LaunchedEffect(wide, sideCollapsed, vm.immersiveMap, topBarHeightPx, rightToolsWidthPx, drawerHeightPx, sideWidthPx) {
                        native.updateViewportInsets(
                            when {
                                vm.immersiveMap -> ViewportInsets()
                                wide -> ViewportInsets(
                                    leftPx = if (sideCollapsed) 0 else sideWidthPx,
                                    topPx = topBarHeightPx,
                                    rightPx = rightToolsWidthPx,
                                    bottomPx = 0
                                )
                                else -> ViewportInsets(
                                    leftPx = 0,
                                    topPx = topBarHeightPx,
                                    rightPx = rightToolsWidthPx,
                                    bottomPx = drawerHeightPx
                                )
                            }
                        )
                    }

                    Box(Modifier.fillMaxSize()) {
                        Cartography(
                            vm = vm,
                            native = native,
                            cursor = cursor,
                            modifier = Modifier.fillMaxSize(),
                            bottomPadding = when {
                                vm.immersiveMap || wide -> 0.dp
                                drawerHeightPx > 0 -> bottomDrawerDp
                                else -> DrawerMath.peekDp().dp
                            },
                            startPadding = if (wide && !vm.immersiveMap && !sideCollapsed) leftSideDp else 0.dp,
                            hideRightTools = !wide && !vm.immersiveMap && drawerDetent == DrawerDetent.EXPANDED,
                            onTopBarHeight = { topBarHeightPx = it },
                            onRightToolsWidth = { rightToolsWidthPx = it }
                        )

                        if (wide) {
                            // Desktop-style floating glass left workbench (collapsible to compact pill)
                            AnimatedVisibility(
                                visible = !vm.immersiveMap && !sideCollapsed,
                                enter = slideInHorizontally { -it } + fadeIn(),
                                exit = slideOutHorizontally { -it } + fadeOut(),
                                modifier = Modifier
                                    .align(Alignment.CenterStart)
                                    .padding(12.dp)
                                    .fillMaxHeight()
                                    .width(minOf(336.dp, this@BoxWithConstraints.maxWidth * 0.42f))
                                    .onSizeChanged { sideWidthPx = it.width + with(density) { 12.dp.roundToPx() } }
                            ) {
                                GlassSurface(
                                    shape = RoundedCornerShape(16.dp),
                                    elevation = 12.dp,
                                    strong = true,
                                    modifier = Modifier.fillMaxSize()
                                ) {
                                    Column(Modifier.fillMaxSize()) {
                                        ControlsHeader(
                                            vm = vm,
                                            detent = DrawerDetent.EXPANDED,
                                            onToggleDetent = {},
                                            sideMode = true,
                                            onCollapseSide = { sideCollapsed = true }
                                        )
                                        ControlsBody(
                                            vm = vm,
                                            native = native,
                                            compact = true,
                                            detent = DrawerDetent.EXPANDED,
                                            openBook = openBook,
                                            openGpx = openGpx,
                                            onExpandDetails = { sideCollapsed = false },
                                            sideMode = true,
                                            hover = onProfileHover
                                        )
                                    }
                                }
                            }
                            if (!vm.immersiveMap && sideCollapsed) {
                                GlassIconButton(
                                    onClick = { sideCollapsed = false },
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(start = 12.dp, top = 68.dp)
                                        .semantics { contentDescription = "展开工作台" }
                                ) {
                                    Mark("chevronRight", c.ink, 18)
                                }
                            }
                        } else if (!vm.immersiveMap) {
                            // Portrait 3-detent damped glass drawer (PEEK ~112dp / HALF ~42% / EXPANDED ~75%)
                            ThreeDetentGlassDrawer(
                                detent = drawerDetent,
                                onDetentChange = { drawerDetent = it },
                                maxHeightDp = maxH,
                                onSettledHeightPx = { drawerHeightPx = it },
                                modifier = Modifier.align(Alignment.BottomCenter),
                                header = { dragModifier ->
                                    ControlsHeader(
                                        vm = vm,
                                        detent = drawerDetent,
                                        onToggleDetent = { drawerDetent = DrawerMath.nextTapDetent(drawerDetent) },
                                        sideMode = false,
                                        dragModifier = dragModifier
                                    )
                                },
                                body = {
                                    ControlsBody(
                                        vm = vm,
                                        native = native,
                                        compact = maxH < 710f,
                                        detent = drawerDetent,
                                        openBook = openBook,
                                        openGpx = openGpx,
                                        onExpandDetails = { drawerDetent = DrawerDetent.EXPANDED },
                                        sideMode = false,
                                        hover = onProfileHover
                                    )
                                }
                            )
                        }
                    }
                }

                when {
                    vm.opening -> OpenBookDialog(vm)
                    vm.library.visible -> SegmentsSheet(vm, native, onImport)
                    vm.showLayersSheet -> MapLayersSheet(vm)
                    vm.showSyncSheet -> DeviceSyncSheet(vm)
                    vm.showMyBooks -> MyBooksSheet(vm, openBook, openGpx)
                    vm.showRidesSheet -> RidesSheet(vm, openBook)
                    vm.about -> About(vm, native, openBook)
                    vm.showCopies -> CopiesSheet(vm)
                }
                if (vm.previewingRide != null && !vm.immersiveMap) {
                    RidePreviewBanner(
                        vm = vm,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .windowInsetsPadding(WindowInsets.statusBars)
                            .padding(top = 66.dp, start = 16.dp, end = 16.dp)
                    )
                }
                val handoff = vm.incomingHandoff
                if (handoff != null && !vm.immersiveMap) {
                    GlassSurface(
                        shape = RoundedCornerShape(12.dp),
                        elevation = 8.dp,
                        strong = true,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .windowInsetsPadding(WindowInsets.statusBars)
                            .padding(top = 66.dp, start = 16.dp, end = 16.dp)
                            .clickable { vm.acceptHandoff() }
                    ) {
                        Row(
                            Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(Modifier.size(7.dp).background(c.green, CircleShape))
                            Text(
                                "电脑已推送《${handoff.title.ifBlank { "路线" }}》，点击立即打开",
                                color = c.ink,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            Text("打开", color = c.green, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                if (vm.sharing && vm.current != null) ExportSheet(vm, onExport)
                if (vm.pending != null) PlaceSheet(vm)
                if (vm.selectedPin >= 0) GuideSheet(vm)
                if (vm.editingCue != null) CueEditorSheet(vm, vm.editingCue!!)
                if (vm.routeMenuPoint != null) {
                    val pt = vm.routeMenuPoint!!
                    Sheet("路线操作", { vm.routeMenuPoint = null }) {
                        if (vm.current != null) {
                            LineAction("标记我在这里", "定位", "设为当前骑行进度") {
                                vm.routeMenuPoint = null
                                vm.setManualProgressAt(pt)
                            }
                        }
                        LineAction("在此插入途经点", "插入") {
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
                        LineAction("设为起点", "起") {
                            vm.routeMenuPoint = null
                            vm.pending = SearchHit(pt, "")
                            vm.place(0)
                        }
                        LineAction("设为终点", "终") {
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

                if (showIntro) {
                    MeridianIntro(dark = vm.dark, ready = introReady) {
                        showIntro = false
                    }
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
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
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
