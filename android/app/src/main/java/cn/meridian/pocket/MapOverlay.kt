package cn.meridian.pocket

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.*

@Composable
internal fun Cartography(
    vm: Planner,
    native: NativeMap,
    cursor: Double?,
    modifier: Modifier,
    bottomPadding: Dp = 0.dp,
    startPadding: Dp = 0.dp,
    hideRightTools: Boolean = false,
    onTopBarHeight: (Int) -> Unit = {},
    onRightToolsWidth: (Int) -> Unit = {}
) {
    val c = Skin.current
    val g = Glass.current
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val locPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val ok = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        vm.onLocationPermissionResult(ok)
    }
    val edit = vm.editing
    val immersive = vm.immersiveMap
    var query by remember { mutableStateOf("") }
    var tried by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    val styleRev = vm.mapStyleRevision
    val basemap = vm.basemap
    val dark = vm.dark
    val online = vm.onlineMap
    val showAlt = vm.showAlternatives
    val showHeat = vm.showHeatmap
    val showContours = vm.showContours

    LaunchedEffect(vm.recenterRequest) {
        if (vm.recenterRequest > 0) query = ""
    }
    LaunchedEffect(vm.showSearch) {
        if (vm.showSearch) {
            focusRequester.requestFocus()
            keyboard?.show()
        } else {
            focusManager.clearFocus()
            keyboard?.hide()
            tried = false
        }
    }

    fun closeSearch() {
        query = ""
        tried = false
        focusManager.clearFocus()
        keyboard?.hide()
        vm.cancelSearch()
    }

    fun runSearch() {
        if (query.isBlank()) return
        tried = true
        vm.search(query)
        keyboard?.hide()
    }

    val scaleSpec = remember(native.cameraLat, native.cameraZoom, native.metersPerPixel, density) {
        MapViewport.computeScaleBar(
            lat = native.cameraLat,
            zoom = native.cameraZoom,
            density = density,
            metersPerPixel = native.metersPerPixel.takeIf { it > 0.0 }
        )
    }

    // Proactively retry online basemap style whenever network or style revision recovers.
    LaunchedEffect(online, styleRev, basemap) {
        if (online) native.ensureOnlineStyleIfNeeded()
    }
    // Auto-dismiss transient toast messages after 3 seconds (no persistent error banner).
    LaunchedEffect(vm.message) {
        if (vm.message != null) {
            kotlinx.coroutines.delay(3000L)
            vm.message = null
        }
    }
    // Push elevation cursor to MapLibre native layer (zero Compose Canvas recomposition).
    val hoverTrack = vm.preview ?: vm.current
    LaunchedEffect(cursor, hoverTrack, native.activeCrs) {
        native.updateCursorMarker(if (cursor != null && hoverTrack != null) hoverTrack.at(cursor) else null)
    }
    // Keep rider dot, accuracy ring, and follow camera synced with native MapLibre thread.
    LaunchedEffect(vm.riderFix, native.activeCrs) {
        native.updateRiderOverlay(vm.riderFix)
        val fix = vm.riderFix
        if (fix != null && vm.followMode != FollowMode.FREE && !edit) {
            native.applyFollowCamera(fix, vm.followMode)
        }
    }
    LaunchedEffect(vm.followMode) {
        val fix = vm.riderFix
        if (fix != null && vm.followMode != FollowMode.FREE && !edit) {
            native.applyFollowCamera(fix, vm.followMode)
        }
    }
    LaunchedEffect(vm.current) {
        vm.refreshRideProgressForCurrentTrack()
    }

    Box(modifier.background(c.paper)) {
        AndroidView(
            factory = { native.view },
            modifier = Modifier.fillMaxSize(),
            update = {
                @Suppress("UNUSED_EXPRESSION")
                listOf(
                    styleRev, basemap, dark, online, showAlt, showHeat, showContours,
                    vm.data.plan.avoid, vm.data.plan.cues, vm.focusedRisk?.id,
                    vm.freehandMode, vm.freehandPoints,
                    vm.rideProgress.status, vm.rideProgress.alongM
                )
                native.plot(vm.data, edit, vm.preview, vm.focusRequest)
            }
        )

        // Floating alternative delta bubble (updated strictly on camera idle -> 0 move recompositions).
        val altHint = native.altHint
        if (!edit && !immersive && vm.showAlternatives && altHint != null) {
            val dx = (altHint.xPx / density - 78f).coerceIn(6f, max(6f, native.view.width / density - 162f))
            val dy = altHint.yPx / density - 52f
            val swapInteraction = remember { MutableInteractionSource() }
            Box(
                Modifier
                    .offset(dx.dp, dy.dp)
                    .width(156.dp)
                    .heightIn(min = 44.dp)
                    .pressScale(swapInteraction)
                    .clickable(interactionSource = swapInteraction, indication = null) { vm.swap() },
                contentAlignment = Alignment.Center
            ) {
                GlassSurface(shape = RoundedCornerShape(12.dp), elevation = 5.dp, strong = true) {
                    Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Mark("swap", c.green, 16)
                        Text(
                            " " + altHint.label,
                            color = c.ink,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            style = TabularStyle,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        // Top unified glass floating island (hidden in edit or immersive fullscreen mode)
        AnimatedVisibility(
            visible = !edit && !immersive,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopStart)
                .fillMaxWidth()
                .padding(start = startPadding)
                .onSizeChanged { onTopBarHeight(it.height) }
        ) {
            GlassSurface(
                modifier = Modifier
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                elevation = 8.dp
            ) {
                Row(
                    Modifier
                        .height(48.dp)
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val brandInteraction = remember { MutableInteractionSource() }
                    Row(
                        Modifier
                            .height(38.dp)
                            .pressScale(brandInteraction, vm.initialized)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(
                                interactionSource = brandInteraction,
                                indication = null,
                                enabled = vm.initialized
                            ) { vm.about = true }
                            .padding(horizontal = 4.dp)
                            .semantics { contentDescription = "设置" },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier
                                .size(28.dp)
                                .background(c.green, RoundedCornerShape(8.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Mark("logo", MaterialTheme.colorScheme.onPrimary, 17)
                        }
                        Spacer(Modifier.width(5.dp))
                        val dotColor = when {
                            LinkCopy.isConnectedDot(vm.linkState) -> c.green
                            LinkCopy.isWarningDot(vm.linkState) -> Color(0xFFF59E0B)
                            else -> c.muted.copy(alpha = 0.65f)
                        }
                        Box(Modifier.size(6.dp).background(dotColor, CircleShape))
                    }

                    Spacer(Modifier.width(4.dp))
                    Box(Modifier.width(1.dp).height(20.dp).background(g.keyEdge))
                    Spacer(Modifier.width(8.dp))

                    Row(
                        Modifier
                            .weight(1f)
                            .height(38.dp)
                            .clickable(enabled = vm.initialized) {
                                vm.showSearch = true
                                focusRequester.requestFocus()
                            },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Mark("search", c.muted, 16)
                        Spacer(Modifier.width(7.dp))
                        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                            if (query.isEmpty()) {
                                Text(
                                    "搜索地点或 经度,纬度",
                                    color = c.muted,
                                    fontSize = 13.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            BasicTextField(
                                value = query,
                                onValueChange = {
                                    query = it
                                    tried = false
                                    if (!vm.showSearch && vm.initialized) vm.showSearch = true
                                },
                                enabled = vm.initialized,
                                singleLine = true,
                                textStyle = TextStyle(color = c.ink, fontSize = 13.5.sp),
                                cursorBrush = SolidColor(c.green),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = { runSearch() }),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(focusRequester)
                                    .onFocusChanged { state ->
                                        if (state.isFocused && vm.initialized && !vm.showSearch) {
                                            vm.showSearch = true
                                        }
                                    }
                                    .semantics { contentDescription = "搜索地点" }
                            )
                        }
                    }

                    if (vm.showSearch) {
                        val closeInteraction = remember { MutableInteractionSource() }
                        Box(
                            Modifier
                                .size(38.dp)
                                .pressScale(closeInteraction)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(interactionSource = closeInteraction, indication = null) { closeSearch() }
                                .semantics { contentDescription = "关闭搜索" },
                            contentAlignment = Alignment.Center
                        ) {
                            Mark("close", c.muted, 17)
                        }
                    }
                }
            }
        }

        // Inline compact glass search dropdown directly under the top island
        if (!edit && !immersive && vm.showSearch && (query.isNotBlank() || vm.searching || tried)) {
            GlassSurface(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(top = 66.dp, start = startPadding + 12.dp, end = 12.dp)
                    .fillMaxWidth()
                    .heightIn(max = 260.dp),
                shape = RoundedCornerShape(14.dp),
                elevation = 10.dp,
                strong = true
            ) {
                Column(Modifier.fillMaxWidth()) {
                    if (vm.searching) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().height(2.dp),
                            color = c.green,
                            trackColor = g.slotBg
                        )
                    }
                    when {
                        !tried && query.isNotBlank() -> {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { runSearch() }
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Mark("search", c.green, 16)
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    "搜索 “$query”",
                                    color = c.ink,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        vm.searching -> {
                            Text(
                                "正在搜索…",
                                color = c.muted,
                                fontSize = 12.5.sp,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
                            )
                        }
                        vm.results.isEmpty() -> {
                            Text(
                                "未找到结果",
                                color = c.muted,
                                fontSize = 12.5.sp,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
                            )
                        }
                        else -> {
                            Column(Modifier.verticalScroll(rememberScrollState())) {
                                vm.results.forEachIndexed { idx, r ->
                                    if (idx > 0) HorizontalDivider(color = g.outerHairline)
                                    Column(
                                        Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                val hit = r
                                                query = ""
                                                tried = false
                                                focusManager.clearFocus()
                                                keyboard?.hide()
                                                vm.cancelSearch()
                                                native.center(hit.point)
                                                vm.pending = hit
                                            }
                                            .padding(horizontal = 14.dp, vertical = 10.dp)
                                    ) {
                                        Text(
                                            r.label,
                                            color = c.ink,
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        val sub = r.detail.ifBlank { r.point.pair() }
                                        if (sub.isNotBlank()) {
                                            Text(
                                                sub,
                                                color = c.muted,
                                                fontSize = 11.5.sp,
                                                style = TabularStyle,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Right-edge ergonomic glass control stack (faded out & touch-disabled when portrait drawer is EXPANDED)
        AnimatedVisibility(
            visible = !vm.showSearch && !hideRightTools,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = if (immersive || edit) 16.dp else 68.dp, end = 12.dp)
                .onSizeChanged { onRightToolsWidth(it.width + (12 * density).roundToInt()) }
        ) {
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                MapCompassButton(native.cameraBearing) { native.resetNorth() }
                if (immersive) {
                    GlassIconButton(
                        onClick = { vm.immersiveMap = false },
                        modifier = Modifier.semantics { contentDescription = "退出全图" }
                    ) { Mark("exitFullscreen", c.ink, 18) }
                } else {
                    GlassIconButton(
                        onClick = { vm.showLayersSheet = true },
                        modifier = Modifier.semantics { contentDescription = "底图与图层" }
                    ) { Mark("layers", c.ink, 18) }
                    GlassIconButton(
                        onClick = { native.fit() },
                        modifier = Modifier.semantics { contentDescription = "查看全线" }
                    ) { Mark("locate", c.ink, 18) }
                    GlassIconButton(
                        onClick = {
                            if (RideLocationProvider.hasLocationPermission(context)) {
                                vm.cycleRideFollowMode()
                            } else {
                                locPermLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.ACCESS_FINE_LOCATION,
                                        Manifest.permission.ACCESS_COARSE_LOCATION
                                    )
                                )
                            }
                        },
                        modifier = Modifier.semantics {
                            contentDescription = when (vm.followMode) {
                                FollowMode.FREE -> "随行定位"
                                FollowMode.CENTERED -> "居中定位"
                                FollowMode.FOLLOW_NORTH -> "正北随行"
                                FollowMode.FOLLOW_HEADING -> "车头随行"
                            }
                        }
                    ) {
                        val tint = when {
                            vm.followMode == FollowMode.FOLLOW_HEADING -> Color(0xFF2563EB)
                            vm.followMode != FollowMode.FREE -> c.green
                            vm.rideTrackingActive -> Color(0xFF2563EB).copy(alpha = 0.72f)
                            else -> c.ink
                        }
                        val label = when (vm.followMode) {
                            FollowMode.FOLLOW_HEADING -> "↑"
                            FollowMode.FOLLOW_NORTH -> "N"
                            else -> "◉"
                        }
                        Text(label, color = tint, fontSize = if (label == "◉") 17.sp else 14.sp, fontWeight = FontWeight.Bold)
                    }
                    if (vm.desktopInputMode) {
                        ZoomGlassCapsule(
                            onZoomIn = { native.zoom(1.0) },
                            onZoomOut = { native.zoom(-1.0) }
                        )
                        if (!edit) {
                            GlassIconButton(
                                onClick = { vm.immersiveMap = true },
                                modifier = Modifier.semantics { contentDescription = "沉浸全图" }
                            ) { Mark("fullscreen", c.ink, 18) }
                        }
                    }
                }
            }
        }

        // Bottom-left metric glass ScaleBar
        if (!edit) {
            MapScaleBar(
                spec = scaleSpec,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = startPadding + 12.dp, bottom = if (immersive) 14.dp else bottomPadding + 10.dp)
            )
        }

        // Crosshair + glass hint pill while editing bend
        if (edit) {
            Canvas(Modifier.size(48.dp).align(Alignment.Center)) {
                for ((color, width) in listOf(Color.White to 4.dp, c.ink to 2.dp)) {
                    drawCircle(color, 12.dp.toPx(), style = Stroke(width.toPx()))
                    for (i in listOf(-1, 1)) {
                        drawLine(color, center + Offset(i * 8.dp.toPx(), 0f), center + Offset(i * 20.dp.toPx(), 0f), width.toPx())
                        drawLine(color, center + Offset(0f, i * 8.dp.toPx()), center + Offset(0f, i * 20.dp.toPx()), width.toPx())
                    }
                }
                drawCircle(c.green, 4.dp.toPx())
            }
            GlassSurface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = bottomPadding + 16.dp),
                shape = CircleShape,
                elevation = 6.dp,
                strong = true
            ) {
                Text("移动地图对准道路", Modifier.padding(14.dp, 8.dp), color = c.ink, fontSize = 13.sp)
            }
        }

        // Off-route top pill (shown when rider deviates > 80 m for 3 consecutive fixes)
        if (!edit && !immersive && !vm.showSearch && vm.rideProgress.status == RideStatus.OFF_ROUTE) {
            OffRouteBanner(
                vm = vm,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 68.dp, start = startPadding + 12.dp, end = 64.dp)
            )
        }

        // Transient 3-second glass toast (no permanent top error banner)
        val toastMsg = vm.message
        if (toastMsg != null && !vm.showSearch && !immersive && vm.rideProgress.status != RideStatus.OFF_ROUTE) {
            val toastInteraction = remember { MutableInteractionSource() }
            GlassSurface(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 68.dp, start = startPadding + 16.dp, end = 64.dp)
                    .pressScale(toastInteraction)
                    .clickable(interactionSource = toastInteraction, indication = null) { vm.message = null },
                shape = RoundedCornerShape(12.dp),
                elevation = 6.dp,
                strong = true
            ) {
                Text(toastMsg, Modifier.padding(12.dp, 8.dp), color = c.ink, fontSize = 12.5.sp, maxLines = 2)
            }
        }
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
