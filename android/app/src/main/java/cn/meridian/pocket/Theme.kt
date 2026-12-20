package cn.meridian.pocket

import android.graphics.Paint
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import androidx.core.graphics.PathParser
import kotlin.math.*

internal data class Palette(
    val ink: Color,
    val muted: Color,
    val green: Color,
    val pale: Color,
    val paper: Color,
    val rule: Color,
    val orange: Color,
    val panel: Color = Color(0xfff1f5f9)
)

internal val day = Palette(
    ink = Color(0xff0f172a),
    muted = Color(0xff475569),
    green = Color(0xff059669),
    pale = Color(0xffecfdf5),
    paper = Color(0xffffffff),
    rule = Color(0xffe2e8f0),
    orange = Color(0xffed9336),
    panel = Color(0xfff1f5f9)
)

internal val night = Palette(
    ink = Color(0xfff3f4f6),
    muted = Color(0xffa1a1aa),
    green = Color(0xff10b981),
    pale = Color(0xff132a23),
    paper = Color(0xff16181c),
    rule = Color(0xff2a2f38),
    orange = Color(0xff36bf93),
    panel = Color(0xff22262e)
)

internal val Skin = staticCompositionLocalOf { day }
internal val shape = RoundedCornerShape(14.dp)

private val paths = mapOf(
    "search" to "M10,3A7,7 0,1 1,9.99 3M15,15L21,21",
    "sun" to "M12,7A5,5 0,1 1,11.99 7M12,1V3M12,21V23M1,12H3M21,12H23M4,4L6,6M18,18L20,20M4,20L6,18M18,6L20,4",
    "moon" to "M20,15A9,9 0,1 1,9 3A9,9 0,0 0,20 15Z",
    "list" to "M9,5H21M9,12H21M9,19H21M3,5H4M3,12H4M3,19H4",
    "undo" to "M4,10L9,5M4,10L9,15M4,10H14C22,10 22,20 14,20H11",
    "edit" to "M2,18C8,18 5,7 12,7S17,17 22,4M2,15L2,21M19,3L23,5",
    "locate" to "M3,9V5Q3,3 5,3H9M15,3H19Q21,3 21,5V9M21,15V19Q21,21 19,21H15M9,21H5Q3,21 3,19V15M10,12H14M12,10V14",
    "export" to "M12,4V16M7,9L12,4L17,9M4,15V19Q4,21 6,21H18Q20,21 20,19V15",
    "swap" to "M3,8H21L16,3M21,16H3L8,21",
    "check" to "M4,12L10,18L21,6",
    "logo" to "M12,2A10,10 0,1 0,12.01 2M17,7L14,14L7,17L10,10Z",
    "chevronUp" to "M6,15L12,9L18,15",
    "chevronDown" to "M6,9L12,15L18,9",
    "layers" to "M12,3L2,8L12,13L22,8L12,3ZM2,13L12,18L22,13M2,17L12,22L22,17",
    "plus" to "M12,5V19M5,12H19",
    "trash" to "M4,7H20M9,7V4H15V7M6,7L7,20H17L18,7",
    "folder" to "M3,6H9L11,8H21V19H3V6Z",
    "close" to "M6,6L18,18M18,6L6,18"
)

@Composable
internal fun Mark(key: String, tint: Color, size: Int = 20) {
    val path = remember(key) { PathParser.createPathFromPathData(paths.getValue(key))!! }
    Canvas(Modifier.size(size.dp)) {
        val scale = this.size.width / 24f
        drawContext.canvas.nativeCanvas.apply {
            save(); scale(scale, scale)
            drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; color = tint.toArgb(); strokeWidth = 1.9f
                strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
            })
            restore()
        }
    }
}
