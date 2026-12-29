package cn.meridian.pocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.*

data class ViewportInsets(
    val leftPx: Int = 0,
    val topPx: Int = 0,
    val rightPx: Int = 0,
    val bottomPx: Int = 0
)

data class CameraPadding(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
)

data class ScaleBarSpec(
    val label: String,
    val widthDp: Float,
    val meters: Double
)

object MapViewport {
    private val STEPS = doubleArrayOf(
        0.01, 0.02, 0.05, 0.1, 0.2, 0.5, 1.0, 2.0, 5.0,
        10.0, 20.0, 50.0,
        100.0, 200.0, 500.0,
        1000.0, 2000.0, 5000.0,
        10_000.0, 20_000.0, 50_000.0,
        100_000.0, 200_000.0, 500_000.0,
        1_000_000.0, 2_000_000.0, 5_000_000.0
    )

    fun normalizeBearing(bearing: Double): Double {
        var b = bearing % 360.0
        if (b > 180.0) b -= 360.0
        if (b < -180.0) b += 360.0
        return b
    }

    /**
     * Port of desktop `map-viewport.ts`: computes dynamic safe-area padding for `fitBounds`
     * so routes, start/end pins, and search targets are never occluded by floating panels.
     */
    fun computeCameraPadding(
        viewWidth: Int,
        viewHeight: Int,
        density: Float,
        insets: ViewportInsets,
        extraMarginDp: Float = 24f
    ): CameraPadding {
        if (viewWidth <= 0 || viewHeight <= 0) return CameraPadding(0, 0, 0, 0)
        val safeLeft = insets.leftPx.coerceIn(0, (viewWidth * 0.55f).roundToInt())
        val safeRight = insets.rightPx.coerceIn(0, (viewWidth * 0.28f).roundToInt())
        val safeTop = insets.topPx.coerceIn(0, (viewHeight * 0.30f).roundToInt())
        val safeBottom = insets.bottomPx.coerceIn(0, (viewHeight * 0.52f).roundToInt())

        val availW = (viewWidth - safeLeft - safeRight).coerceAtLeast(1)
        val availH = (viewHeight - safeTop - safeBottom).coerceAtLeast(1)
        val margin = min(extraMarginDp * density, min(availW, availH) / 5f).roundToInt().coerceAtLeast(8)
        return CameraPadding(
            left = safeLeft + margin,
            top = safeTop + margin,
            right = safeRight + margin,
            bottom = safeBottom + margin
        )
    }

    /**
     * Port of desktop `inProfileView`: checks whether a screen point lies comfortably
     * inside the unoccluded viewport (with 15% inner safety margin).
     */
    fun isPointInSafeProfileView(
        x: Float,
        y: Float,
        viewWidth: Int,
        viewHeight: Int,
        insets: ViewportInsets
    ): Boolean {
        val left = insets.leftPx.coerceIn(0, (viewWidth * 0.55f).roundToInt()).toFloat()
        val right = insets.rightPx.coerceIn(0, (viewWidth * 0.28f).roundToInt()).toFloat()
        val top = insets.topPx.coerceIn(0, (viewHeight * 0.30f).roundToInt()).toFloat()
        val bottom = insets.bottomPx.coerceIn(0, (viewHeight * 0.52f).roundToInt()).toFloat()
        val innerW = (viewWidth - left - right).coerceAtLeast(1f)
        val innerH = (viewHeight - top - bottom).coerceAtLeast(1f)
        val dx = innerW * 0.15f
        val dy = innerH * 0.15f
        return x in (left + dx)..(viewWidth - right - dx) &&
            y in (top + dy)..(viewHeight - bottom - dy)
    }

    /**
     * Uses the measured ground distance per screen pixel. Native map zoom is
     * based on a 512-dp world, so the fallback already returns metres per dp.
     */
    fun computeScaleBar(
        lat: Double,
        zoom: Double,
        density: Float,
        metersPerPixel: Double? = null,
        maxWidthDp: Float = 96f
    ): ScaleBarSpec {
        val safeDensity = density.coerceAtLeast(0.5f)
        val mPerDp = if (metersPerPixel != null && metersPerPixel.isFinite() && metersPerPixel > 0.0) {
            metersPerPixel * safeDensity
        } else {
            78271.51696 * cos(Math.toRadians(lat.coerceIn(-85.0, 85.0))) / 2.0.pow(zoom)
        }
        val maxMeters = mPerDp * maxWidthDp
        val chosen = STEPS.lastOrNull { it <= maxMeters } ?: STEPS.first()
        val widthDp = (chosen / mPerDp).toFloat()
        val label = if (chosen >= 1000.0) {
            val km = chosen / 1000.0
            if (km % 1.0 == 0.0) "${km.toInt()} km" else "${"%.1f".format(java.util.Locale.US, km)} km"
        } else if (chosen < 1.0) {
            "${(chosen * 100).roundToInt()} cm"
        } else {
            "${chosen.toInt()} m"
        }
        return ScaleBarSpec(label = label, widthDp = widthDp, meters = chosen)
    }
}

/** Project a known physical span along the scale bar itself. This also accounts for tilt.
 *  Zero delegates to the zoom/latitude fallback before the first layout pass. */
internal fun NativeMap.scaleResolution(): Double {
    val bar = labelObstacles["scale"] ?: return 0.0
    val left = bar.left + density * 7f
    val y = bar.bottom - density * 16f
    val width = min(view.width - left, density * 96f)
    if (width < 1f || y !in 0f..view.height.toFloat()) return 0.0
    val start = screenToWgs84(left, y) ?: return 0.0
    val end = screenToWgs84(left + width, y) ?: return 0.0
    return start.distance(end) / width
}

internal fun NativeMap.focusStop(point: Place) {
    userMovedCamera = true
    center(point)
}

@Composable
internal fun MapScaleBar(spec: ScaleBarSpec, modifier: Modifier = Modifier) {
    val c = Skin.current
    GlassSurface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        elevation = 3.dp
    ) {
        Column(Modifier.padding(horizontal = 7.dp, vertical = 4.dp)) {
            Text(
                text = spec.label,
                color = c.ink,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                style = TabularStyle
            )
            Spacer(Modifier.height(2.dp))
            Box(
                Modifier
                    .width(spec.widthDp.dp)
                    .height(6.dp)
            ) {
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(2.dp)
                        .background(c.ink.copy(alpha = 0.9f))
                )
                Box(
                    Modifier
                        .align(Alignment.BottomStart)
                        .width(2.dp)
                        .height(6.dp)
                        .background(c.ink.copy(alpha = 0.9f))
                )
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .width(2.dp)
                        .height(6.dp)
                        .background(c.ink.copy(alpha = 0.9f))
                )
            }
        }
    }
}

@Composable
internal fun MapCompassButton(bearing: Double, onResetNorth: () -> Unit) {
    val normalized = MapViewport.normalizeBearing(bearing)
    val rotated = abs(normalized) > 1.0
    AnimatedVisibility(visible = rotated, enter = fadeIn(), exit = fadeOut()) {
        val c = Skin.current
        GlassIconButton(
            onClick = onResetNorth,
            shape = CircleShape,
            size = 44.dp,
            accentBorder = c.green.copy(alpha = 0.7f),
            modifier = Modifier.semantics { contentDescription = "回正正北" }
        ) {
            Box(
                Modifier
                    .size(22.dp)
                    .graphicsLayer { rotationZ = (-normalized).toFloat() },
                contentAlignment = Alignment.Center
            ) {
                Mark("compass", c.green, 20)
            }
        }
    }
}
