package cn.meridian.pocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.*

private const val INTRO_DURATION = 3400f
private const val INTRO_HORIZON = 1560f
private const val INTRO_MAX_WAIT_MS = 5000L

private data class IntroColors(
    val sky: Color,
    val mist: Color,
    val glow: Color,
    val sun: Color,
    val ink: Color,
    val sub: Color,
    val ridges: List<Color>,
    val pathStart: Color,
    val pathEnd: Color
)

private val lightIntro = IntroColors(
    sky = Color(0xffdeeeeb),
    mist = Color(0xfff7fbef),
    glow = Color(0xffffe4af),
    sun = Color(0xfffffcdf),
    ink = Color(0xff122e31),
    sub = Color(0xff3d6662),
    ridges = listOf(
        Color(0xffc1dcd2), Color(0xffa2cbc1), Color(0xff84b8ae),
        Color(0xff5d9c94), Color(0xff35827c), Color(0xff1a6260), Color(0xff094645)
    ),
    pathStart = Color(0xfffff6ce),
    pathEnd = Color(0xffffcf82)
)

private val darkIntro = IntroColors(
    sky = Color(0xff05151c),
    mist = Color(0xff265352),
    glow = Color(0xff3b8a77),
    sun = Color(0xffcfefdd),
    ink = Color(0xfff1fcf8),
    sub = Color(0xffbee7da),
    ridges = listOf(
        Color(0xff2d635f), Color(0xff225451), Color(0xff1a4849),
        Color(0xff123c40), Color(0xff0e3037), Color(0xff0a262e), Color(0xff051a21)
    ),
    pathStart = Color(0xffbdffe0),
    pathEnd = Color(0xff45efab)
)

private val ridgeProfiles = listOf(
    listOf(0 to 375, 80 to 356, 158 to 395, 255 to 344, 315 to 390, 411 to 407, 474 to 453, 522 to 441, 630 to 498, 710 to 506, 809 to 431, 840 to 442, 944 to 373, 977 to 390, 1080 to 341, 1158 to 387, 1280 to 327),
    listOf(0 to 312, 94 to 344, 238 to 431, 315 to 420, 355 to 448, 433 to 441, 575 to 493, 682 to 519, 738 to 487, 796 to 478, 914 to 433, 960 to 443, 1115 to 379, 1280 to 418),
    listOf(0 to 438, 125 to 405, 250 to 481, 308 to 470, 428 to 521, 587 to 515, 690 to 538, 831 to 502, 890 to 461, 980 to 466, 1110 to 399, 1280 to 358),
    listOf(0 to 391, 112 to 464, 186 to 484, 257 to 518, 415 to 530, 508 to 552, 660 to 566, 796 to 554, 923 to 504, 1034 to 480, 1192 to 429, 1280 to 435),
    listOf(0 to 536, 107 to 491, 246 to 566, 331 to 571, 460 to 608, 628 to 613, 788 to 597, 900 to 557, 967 to 550, 1034 to 512, 1118 to 501, 1280 to 434),
    listOf(0 to 505, 135 to 582, 262 to 608, 413 to 678, 568 to 694, 809 to 668, 983 to 627, 1100 to 588, 1280 to 581),
    listOf(0 to 607, 114 to 637, 259 to 710, 343 to 723, 495 to 802, 560 to 850, 877 to 789, 1020 to 730, 1151 to 676, 1280 to 621)
)

private val roadCurves = listOf(
    listOf(660f, 520f, 653f, 523f, 650f, 526f),
    listOf(640f, 537f, 700f, 535f, 700f, 545f),
    listOf(700f, 560f, 606f, 551f, 594f, 566f),
    listOf(577f, 590f, 726f, 578f, 728f, 599f),
    listOf(731f, 631f, 504f, 608f, 490f, 641f),
    listOf(468f, 693f, 773f, 672f, 808f, 715f),
    listOf(853f, 770f, 544f, 761f, 544f, 829f)
)

private data class IntroLandscape(
    val stars: List<Pair<Offset, Float>>,
    val ridges: List<List<Offset>>,
    val roadPoints: List<Offset>
)

private val cachedLandscape: IntroLandscape by lazy {
    var seed = 9473L
    fun rand(): Float {
        seed = (seed * 1664525L + 1013904223L) and 0xffffffffL
        return seed.toFloat() / 4294967296f
    }
    val stars = buildList {
        repeat(140) {
            val x = 1280f * rand()
            val y = 470f * rand()
            if (abs(x - 640f) > 165f || y < 75f) add(Offset(x, y) to (1.8f * rand() + 0.6f))
        }
    }
    val ridges = ridgeProfiles.mapIndexed { k, shape ->
        val pts = mutableListOf<Offset>()
        fun divide(ax: Float, ay: Float, bx: Float, by: Float) {
            val w = bx - ax
            if (w < 6f) {
                pts.add(Offset(ax, ay))
                return
            }
            val mx = (ax + bx) * 0.5f
            val my = (ay + by) * 0.5f + (rand() - 0.5f) * w.pow(0.74f) * (if (k < 3) 0.85f else 0.34f)
            divide(ax, ay, mx, my)
            divide(mx, my, bx, by)
        }
        for (i in 1 until shape.size) {
            divide(shape[i - 1].first.toFloat(), shape[i - 1].second.toFloat(), shape[i].first.toFloat(), shape[i].second.toFloat())
        }
        pts.add(Offset(shape.last().first.toFloat(), shape.last().second.toFloat()))
        pts
    }
    val roadPoints = buildList {
        var sx = 672f
        var sy = 518f
        for (c in roadCurves) {
            val steps = 32
            for (i in 0..steps) {
                val t = i.toFloat() / steps
                val u = 1f - t
                val x = u * u * u * sx + 3f * u * u * t * c[0] + 3f * u * t * t * c[2] + t * t * t * c[4]
                val y = u * u * u * sy + 3f * u * u * t * c[1] + 3f * u * t * t * c[3] + t * t * t * c[5]
                add(Offset(x, y))
            }
            sx = c[4]
            sy = c[5]
        }
    }
    IntroLandscape(stars, ridges, roadPoints)
}

@Composable
internal fun MeridianIntro(dark: Boolean, ready: Boolean, onFinish: () -> Unit) {
    val palette = if (dark) darkIntro else lightIntro
    val landscape = remember { cachedLandscape }
    var progress by remember { mutableFloatStateOf(0f) }
    var exiting by remember { mutableStateOf(false) }
    var finished by remember { mutableStateOf(false) }
    var startNs by remember { mutableLongStateOf(0L) }
    var exitStartNs by remember { mutableLongStateOf(0L) }
    var exitFrom by remember { mutableFloatStateOf(0f) }
    var exitMs by remember { mutableFloatStateOf(280f) }
    var size by remember { mutableStateOf(IntSize.Zero) }

    val finishOnce by rememberUpdatedState {
        if (!finished) {
            finished = true
            onFinish()
        }
    }
    val readyState by rememberUpdatedState(ready)

    LaunchedEffect(Unit) {
        while (!finished) {
            withFrameNanos { ns ->
                if (startNs == 0L) startNs = ns
                val elapsedMs = (ns - startNs) / 1_000_000f
                if (!exiting) {
                    progress = INTRO_HORIZON * (1f - (1f + elapsedMs / 1100f).pow(-3f))
                    if (readyState || elapsedMs >= INTRO_MAX_WAIT_MS) {
                        exiting = true
                        exitStartNs = ns
                        exitFrom = progress
                        exitMs = min(320f, 200f + elapsedMs * 0.08f)
                    }
                } else {
                    val t = ((ns - exitStartNs) / 1_000_000f / exitMs).coerceIn(0f, 1f)
                    progress = exitFrom + (INTRO_DURATION - exitFrom) * t
                    if (t >= 1f) finishOnce()
                }
            }
        }
    }

    val exitFraction = ((progress - INTRO_HORIZON) / (INTRO_DURATION - INTRO_HORIZON)).coerceIn(0f, 1f)
    val overlayAlpha = (1f - exitFraction * exitFraction).coerceIn(0f, 1f)
    val brandIn = ((progress - 80f) / 530f).coerceIn(0f, 1f)
    val brandOut = ((progress - 1640f) / 680f).coerceIn(0f, 1f)
    val brandAlpha = (brandIn * (1f - brandOut)).coerceIn(0f, 1f)
    val roadProgress = ((progress - 260f) / 1880f).coerceIn(0f, 1f)

    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = overlayAlpha }
            .onSizeChanged { size = it }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button
            ) { finishOnce() }
            .semantics { contentDescription = "跳过开屏动画" }
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val w = this.size.width
            val h = this.size.height
            drawRect(
                Brush.verticalGradient(
                    0.03f to palette.sky,
                    0.64f to palette.mist
                )
            )
            drawCircle(
                Brush.radialGradient(
                    colors = listOf(palette.glow.copy(alpha = 0.78f), Color.Transparent),
                    center = Offset(w * 0.525f, h * 0.63f),
                    radius = max(w, h) * 0.45f
                ),
                center = Offset(w * 0.525f, h * 0.63f),
                radius = max(w, h) * 0.45f
            )
            if (dark) {
                for ((p, r) in landscape.stars) {
                    drawCircle(
                        Color(0xffdefdf0).copy(alpha = 0.75f),
                        radius = r,
                        center = Offset(p.x / 1280f * w, p.y / 800f * h)
                    )
                }
            }
            val sunRise = (progress / INTRO_DURATION).coerceIn(0f, 1f)
            val sunY = h * (0.645f + (0.018f - 0.047f * sunRise))
            drawCircle(
                color = palette.sun,
                radius = h * 0.051f,
                center = Offset(w * 0.525f, sunY)
            )

            fun drawRidge(index: Int) {
                val depth = index / 6f
                val zoomT = (progress / (3380f - depth * 240f)).coerceIn(0f, 1f)
                val eased = zoomT * zoomT * (3f - 2f * zoomT)
                val zoom = (0.38f + depth * 1.28f) * eased
                val drop = (0.08f + depth * 0.14f) * eased * h
                val pts = landscape.ridges[index]
                val path = Path().apply {
                    moveTo(0f, h)
                    for (pt in pts) {
                        val nx = pt.x / 1280f
                        val ny = (pt.y - 280f) / 520f
                        val px = (nx - 0.525f) * (1f + zoom) * w + 0.525f * w
                        val py = h * 0.35f + ((ny - 0.45f) * (1f + zoom * 0.34f) + 0.45f) * h * 0.65f + drop
                        lineTo(px, py)
                    }
                    lineTo(w, h)
                    close()
                }
                drawPath(path, palette.ridges[index])
            }

            for (i in 0..5) drawRidge(i)

            val visibleCount = (landscape.roadPoints.size * roadProgress).toInt().coerceAtLeast(0)
            if (visibleCount >= 2) {
                val roadScale = 1f + 0.6f * exitFraction
                val roadPath = Path().apply {
                    for (i in 0 until visibleCount) {
                        val pt = landscape.roadPoints[i]
                        val px = ((pt.x / 1280f) - 0.525f) * roadScale * w + 0.525f * w
                        val py = ((pt.y / 800f) - 0.6475f) * roadScale * h + 0.6475f * h
                        if (i == 0) moveTo(px, py) else lineTo(px, py)
                    }
                }
                drawPath(
                    roadPath,
                    Brush.verticalGradient(
                        colors = listOf(palette.pathStart, palette.pathEnd),
                        startY = h * 0.52f,
                        endY = h * 0.90f
                    ),
                    style = Stroke(width = 7.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                    alpha = (1f - exitFraction * 0.7f).coerceIn(0f, 1f)
                )
            }

            drawRidge(6)
        }

        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = if (size.height > 0) (size.height * 0.25f).dp / androidx.compose.ui.platform.LocalDensity.current.density else 180.dp)
                .graphicsLayer {
                    alpha = brandAlpha
                    translationY = (1f - brandIn) * 24f - brandOut * 36f
                },
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                "Meridian",
                color = palette.ink,
                fontSize = 44.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-1.6).sp
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "子午线",
                color = palette.sub,
                fontSize = 15.sp,
                letterSpacing = 6.sp
            )
        }
    }
}
