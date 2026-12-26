package cn.meridian.pocket

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Dual-mode glass tokens aligned strictly with desktop `src/renderer/src/index.css`.
 * Deliberately avoids `Modifier.blur` / `RenderEffect` on foreground text containers so text
 * remains razor-sharp and scrolling/dragging stays locked at 60/120fps over `SurfaceView`.
 */
internal data class GlassTokens(
    val glassBg: Color,
    val glassStrongBg: Color,
    val glassSheenTop: Color,
    val glassSheenBottom: Color,
    val rimBorder: Color,
    val outerHairline: Color,
    val hairline: Color,
    val slotBg: Color,
    val raisedBg: Color,
    val emeraldFill: Color,
    val keyEdge: Color,
    val handle: Color,
    val shadowSpot: Color,
    val shadowAmbient: Color
)

internal val lightGlass = GlassTokens(
    glassBg = Color(0xEAF8FAFC),        // ~92% frosted cool-white (no blur, razor-sharp over roads)
    glassStrongBg = Color(0xFCFFFFFF),  // ~99% dense text drawer (zero map label ghosting)
    glassSheenTop = Color(0x5CFFFFFF),  // subtle crisp top specular
    glassSheenBottom = Color(0x0A0F172A),
    rimBorder = Color(0xEEFFFFFF),      // 1dp bright rim
    outerHairline = Color(0x260F172A),  // keeps edges legible over white map areas
    hairline = Color(0x160F172A),       // ~9% ultra-fine divider (matches desktop --line)
    slotBg = Color(0x120F172A),         // ~7% whisper-light recessed track (<= 8%)
    raisedBg = Color(0xFFFFFFFF),       // crisp elevated selected pill
    emeraldFill = Color(0xFF07835E),    // exact desktop --button-fill: #07835e
    keyEdge = Color(0x290F172A),        // rgb(15 23 42 / 16%)
    handle = Color(0x52475569),
    shadowSpot = Color(0x280F172A),
    shadowAmbient = Color(0x160F172A)
)

internal val darkGlass = GlassTokens(
    glassBg = Color(0xE816181D),        // ~91% obsidian frosted (blocks busy yellow street bleed)
    glassStrongBg = Color(0xFC14161B),  // ~99% dense text drawer (zero map label ghosting)
    glassSheenTop = Color(0x18FFFFFF),  // soft obsidian top highlight
    glassSheenBottom = Color(0x24000000),
    rimBorder = Color(0x2EFFFFFF),      // rgba(255,255,255,0.18)
    outerHairline = Color(0x66000000),
    hairline = Color(0x1FFFFFFF),       // ~12% subtle dark-mode divider
    slotBg = Color(0x14FFFFFF),         // ~8% whisper-light obsidian track
    raisedBg = Color(0xFF282E38),       // solid raised slate pill for crisp active tab contrast
    emeraldFill = Color(0xFF07835E),    // exact desktop --button-fill: #07835e
    keyEdge = Color(0x33FFFFFF),        // rgba(255,255,255,0.20)
    handle = Color(0x66A1A1AA),
    shadowSpot = Color(0x66000000),
    shadowAmbient = Color(0x40000000)
)

internal val Glass = staticCompositionLocalOf { lightGlass }

/** Shared tabular-numerals text style for distances, ascents, scale bar, and coordinates. */
internal val TabularStyle = TextStyle(fontFeatureSettings = "tnum")

/**
 * Pure GPU-accelerated press micro-interaction matching desktop `--motion: 200ms cubic-bezier(0.2, 0.8, 0.2, 1)`
 * and `scale(0.96f)` feedback without triggering layout passes.
 */
internal fun Modifier.pressScale(
    interactionSource: MutableInteractionSource,
    enabled: Boolean = true,
    pressedScale: Float = 0.96f
): Modifier = composed {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (enabled && pressed) pressedScale else 1f,
        animationSpec = tween(durationMillis = 160, easing = FastOutSlowInEasing),
        label = "pressScale"
    )
    graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * Non-clickable crisp glass panel (no `RenderEffect` blur, no M3 `Surface(onClick)` 48dp border clash).
 * Layers: elevation shadow -> translucent tint -> top specular sheen -> 1dp glass highlight rim.
 */
@Composable
internal fun GlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(14.dp),
    elevation: Dp = 6.dp,
    strong: Boolean = false,
    content: @Composable BoxScope.() -> Unit
) {
    val g = Glass.current
    val base = if (strong) g.glassStrongBg else g.glassBg
    val sheen = remember(g) {
        Brush.verticalGradient(listOf(g.glassSheenTop, Color.Transparent, g.glassSheenBottom))
    }
    Box(
        modifier = modifier
            .shadow(
                elevation = elevation,
                shape = shape,
                ambientColor = g.shadowAmbient,
                spotColor = g.shadowSpot
            )
            .clip(shape)
            .background(base)
            .background(sheen)
            .border(1.dp, g.outerHairline, shape)
            .padding(1.dp)
            .border(0.75.dp, g.rimBorder, shape),
        content = content
    )
}

/** Pressable glass icon button meeting `>= 44dp` minimum touch target and `scale(0.96f)` feedback. */
@Composable
internal fun GlassIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(12.dp),
    size: Dp = 44.dp,
    enabled: Boolean = true,
    accentBorder: Color? = null,
    elevation: Dp = 5.dp,
    content: @Composable BoxScope.() -> Unit
) {
    val g = Glass.current
    val interaction = remember { MutableInteractionSource() }
    val sheen = remember(g) {
        Brush.verticalGradient(listOf(g.glassSheenTop, Color.Transparent, g.glassSheenBottom))
    }
    Box(
        modifier = modifier
            .size(size)
            .pressScale(interaction, enabled)
            .shadow(
                elevation = elevation,
                shape = shape,
                ambientColor = g.shadowAmbient,
                spotColor = g.shadowSpot
            )
            .clip(shape)
            .background(g.glassBg)
            .background(sheen)
            .border(1.dp, accentBorder ?: g.outerHairline, shape)
            .padding(1.dp)
            .border(0.75.dp, g.rimBorder, shape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center,
        content = content
    )
}

enum class DrawerDetent { PEEK, HALF, EXPANDED }

/** Pure math for the portrait 3-detent damped drawer and root double-back guard. */
internal object DrawerMath {
    fun peekDp(): Float = 112f

    fun halfDp(maxHeightDp: Float): Float =
        (maxHeightDp * 0.42f).coerceIn(250f, maxHeightDp * 0.50f)

    fun expandedDp(maxHeightDp: Float): Float {
        val half = halfDp(maxHeightDp)
        return (maxHeightDp * 0.75f).coerceIn(half + 80f, (maxHeightDp * 0.80f).coerceAtLeast(half + 40f))
    }

    fun heightFor(detent: DrawerDetent, maxHeightDp: Float): Float = when (detent) {
        DrawerDetent.PEEK -> peekDp()
        DrawerDetent.HALF -> halfDp(maxHeightDp)
        DrawerDetent.EXPANDED -> expandedDp(maxHeightDp)
    }

    fun settleDetent(
        currentHeightDp: Float,
        velocityDpPerSec: Float,
        peekDp: Float,
        halfDp: Float,
        expandedDp: Float
    ): DrawerDetent {
        // Negative velocity = dragging UP (expanding drawer); positive = dragging DOWN (collapsing).
        if (velocityDpPerSec < -380f) {
            return when {
                currentHeightDp < halfDp - 12f -> DrawerDetent.HALF
                else -> DrawerDetent.EXPANDED
            }
        }
        if (velocityDpPerSec > 380f) {
            return when {
                currentHeightDp > halfDp + 12f -> DrawerDetent.HALF
                else -> DrawerDetent.PEEK
            }
        }
        val dPeek = abs(currentHeightDp - peekDp)
        val dHalf = abs(currentHeightDp - halfDp)
        val dExp = abs(currentHeightDp - expandedDp)
        return when {
            dPeek <= dHalf && dPeek <= dExp -> DrawerDetent.PEEK
            dHalf <= dExp -> DrawerDetent.HALF
            else -> DrawerDetent.EXPANDED
        }
    }

    fun nextTapDetent(current: DrawerDetent): DrawerDetent = when (current) {
        DrawerDetent.PEEK -> DrawerDetent.HALF
        DrawerDetent.HALF -> DrawerDetent.EXPANDED
        DrawerDetent.EXPANDED -> DrawerDetent.PEEK
    }

    fun shouldExitOnDoubleBack(nowMs: Long, lastBackMs: Long, windowMs: Long = 1500L): Boolean =
        lastBackMs > 0L && (nowMs - lastBackMs) in 0L..windowMs
}

/**
 * Portrait 3-detent damped glass bottom drawer (`PEEK ~112dp` / `HALF ~42%` / `EXPANDED ~75%`).
 * Uses an independent `Animatable<Float>` so dragging the handle smoothly follows the finger
 * and springs into the target detent without causing map `onCameraMove` recompositions.
 */
@Composable
internal fun ThreeDetentGlassDrawer(
    detent: DrawerDetent,
    onDetentChange: (DrawerDetent) -> Unit,
    maxHeightDp: Float,
    onSettledHeightPx: (Int) -> Unit,
    modifier: Modifier = Modifier,
    header: @Composable ColumnScope.(dragModifier: Modifier) -> Unit,
    body: @Composable ColumnScope.() -> Unit
) {
    val g = Glass.current
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val peek = DrawerMath.peekDp()
    val half = DrawerMath.halfDp(maxHeightDp)
    val expanded = DrawerMath.expandedDp(maxHeightDp)
    val targetDp = DrawerMath.heightFor(detent, maxHeightDp)

    val heightDp = remember { Animatable(targetDp) }
    var lastVelocityDp by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(targetDp) {
        heightDp.animateTo(
            targetValue = targetDp,
            animationSpec = spring(dampingRatio = 0.84f, stiffness = Spring.StiffnessMediumLow)
        )
        onSettledHeightPx(with(density) { targetDp.dp.roundToPx() })
    }

    val drawerShape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
    val sheen = remember(g) {
        Brush.verticalGradient(listOf(g.glassSheenTop, Color.Transparent, g.glassSheenBottom))
    }

    val dragModifier = Modifier.pointerInput(peek, half, expanded) {
        var lastMoveTime = 0L
        detectVerticalDragGestures(
            onDragStart = {
                lastVelocityDp = 0f
                lastMoveTime = System.nanoTime()
                // Interrupt any running spring animation immediately so gesture never feels locked.
                scope.launch { heightDp.stop() }
            },
            onDragEnd = {
                val next = DrawerMath.settleDetent(heightDp.value, lastVelocityDp, peek, half, expanded)
                if (next != detent) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onDetentChange(next)
                val dest = DrawerMath.heightFor(next, maxHeightDp)
                scope.launch {
                    heightDp.animateTo(
                        dest,
                        spring(dampingRatio = 0.88f, stiffness = Spring.StiffnessMediumLow)
                    )
                    onSettledHeightPx(with(density) { dest.dp.roundToPx() })
                }
            },
            onDragCancel = {
                scope.launch {
                    heightDp.animateTo(
                        targetDp,
                        spring(dampingRatio = 0.84f, stiffness = Spring.StiffnessMediumLow)
                    )
                }
            }
        ) { change, dragAmount ->
            change.consume()
            val deltaDp = dragAmount / density.density
            val now = System.nanoTime()
            val dtSec = ((now - lastMoveTime) / 1_000_000_000f).coerceAtLeast(0.004f)
            lastVelocityDp = deltaDp / dtSec
            lastMoveTime = now
            val nextH = (heightDp.value - deltaDp).coerceIn(peek - 10f, expanded + 18f)
            scope.launch { heightDp.snapTo(nextH) }
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(heightDp.value.dp)
            .shadow(
                elevation = 14.dp,
                shape = drawerShape,
                ambientColor = g.shadowAmbient,
                spotColor = g.shadowSpot
            )
            .clip(drawerShape)
            .background(g.glassStrongBg)
            .background(sheen)
            .border(1.dp, g.outerHairline, drawerShape)
            .padding(top = 1.dp, start = 1.dp, end = 1.dp)
            .border(0.75.dp, g.rimBorder, drawerShape)
    ) {
        Column(Modifier.fillMaxSize()) {
            // Grab handle strip
            Box(
                Modifier
                    .fillMaxWidth()
                    .then(dragModifier)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { onDetentChange(DrawerMath.nextTapDetent(detent)) }
                    .padding(top = 8.dp, bottom = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    Modifier
                        .width(38.dp)
                        .height(4.dp)
                        .background(g.handle, CircleShape)
                )
            }
            header(dragModifier)
            body()
        }
    }
}
