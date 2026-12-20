package cn.meridian.pocket

import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.core.view.WindowCompat

@Composable
fun MeridianUI(
    vm: Planner,
    native: NativeMap,
    onExport: (String, Boolean) -> Unit,
    onImport: () -> Unit,
    openBook: () -> Unit,
    openGpx: () -> Unit = {}
) {
    val c = if (vm.dark) night else day
    val view = LocalView.current
    SideEffect {
        val window = (view.context as ComponentActivity).window
        WindowCompat.getInsetsController(window, view).apply {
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
    var expanded by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(vm.showPins) {
        if (vm.showPins) {
            expanded = true
            vm.showPins = false
        }
    }
    val introReady = vm.initialized && vm.startupLocationReady && native.mapReady

    CompositionLocalProvider(Skin provides c, LocalContentColor provides c.ink) {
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
            BackHandler(vm.editing || vm.showSearch || expanded) {
                when {
                    vm.editing -> vm.cancel()
                    vm.showSearch -> vm.cancelSearch()
                    else -> expanded = false
                }
            }
            var cursor by remember { mutableStateOf<Double?>(null) }

            Box(Modifier.fillMaxSize().background(c.paper)) {
                BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                    val wide = maxWidth > maxHeight && maxWidth > 560.dp
                    if (wide) {
                        Row(Modifier.fillMaxSize()) {
                            Surface(
                                modifier = Modifier
                                    .width(minOf(340.dp, this@BoxWithConstraints.maxWidth * 0.44f))
                                    .fillMaxHeight()
                                    .border(1.dp, c.rule),
                                color = c.paper,
                                shadowElevation = 6.dp
                            ) {
                                Controls(
                                    vm = vm,
                                    native = native,
                                    compact = true,
                                    expanded = true,
                                    onToggleExpand = {},
                                    openBook = openBook,
                                    openGpx = openGpx,
                                    sideMode = true
                                ) { cursor = it }
                            }
                            Cartography(vm, native, cursor, Modifier.weight(1f).fillMaxHeight())
                        }
                    } else {
                        val sheetMaxHeight = this@BoxWithConstraints.maxHeight * 0.62f
                        Box(Modifier.fillMaxSize()) {
                            Cartography(
                                vm, native, cursor, Modifier.fillMaxSize(),
                                bottomPadding = if (expanded) sheetMaxHeight else 210.dp
                            )
                            Surface(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .then(if (expanded) Modifier.heightIn(max = sheetMaxHeight) else Modifier)
                                    .animateContentSize(),
                                shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp),
                                color = c.paper.copy(alpha = 0.98f),
                                shadowElevation = 10.dp
                            ) {
                                Controls(
                                    vm = vm,
                                    native = native,
                                    compact = this@BoxWithConstraints.maxHeight < 710.dp,
                                    expanded = expanded,
                                    onToggleExpand = { expanded = !expanded },
                                    openBook = openBook,
                                    openGpx = openGpx,
                                    sideMode = false
                                ) { cursor = it }
                            }
                        }
                    }
                }

                when {
                    vm.opening -> OpenBookDialog(vm)
                    vm.library.visible -> SegmentsSheet(vm, native, onImport)
                    vm.about -> About(vm, native, openBook)
                    vm.showCopies -> CopiesSheet(vm)
                }
                if (vm.sharing && vm.current != null) Share(vm, onExport)
                if (vm.pending != null) PlaceSheet(vm)
                if (vm.selectedPin >= 0) GuideSheet(vm)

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
internal fun Sheet(title: String, dismiss: () -> Unit, body: @Composable ColumnScope.() -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = state, containerColor = Skin.current.paper) {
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
