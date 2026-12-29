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
    green = Color(0xff07835e),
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
    "layout" to "M3,4H21V20H3ZM3,10H21M10,10V20",
    "summit" to "M2,19L8,9L11,13L16,4L22,19ZM13,9L16,11L18,9",
    "bookmark" to "M5,3H19V21L12,16L5,21Z",
    "bookmarkSaved" to "M5,3H19V21L12,16L5,21ZM8.5,9L11,11.5L15.5,7",
    "home" to "M3,10L12,3L21,10V20Q21,21 20,21H15V14H9V21H4Q3,21 3,20Z",
    "map" to "M2,5L9,2L15,5L22,2V19L15,22L9,19L2,22ZM9,2V19M15,5V22",
    "ride" to "M12,2L21,21L12,16L3,21Z",
    "activity" to "M2,13H6L10,4L14,20L18,10L20,13H22",
    "settings" to "M3,6H8M12,6H21M3,18H12M16,18H21M10,3A3,3 0,1 1,9.99 3M14,15A3,3 0,1 1,13.99 15",
    "desktop" to "M3,4H21V17H3ZM12,17V21M8,21H16",
    "disk" to "M4,4H20L22,15V20H2V15ZM2,14H22M6,17H8",
    "zoomMenu" to "M10,3A7,7 0,1 1,9.99 3M15,15L21,21M7,10H13M10,7V13",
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
    "close" to "M6,6L18,18M18,6L6,18",
    "minus" to "M5,12H19",
    "fitRoute" to "M3,9V4H8M16,4H21V9M21,15V20H16M8,20H3V15M7,16C8,9 15,15 17,8M6,16L8,16M16,8L18,8",
    "fullscreen" to "M4,9V4H9M15,4H20V9M20,15V20H15M9,20H4V15",
    "exitFullscreen" to "M9,4V9H4M20,9H15V4M15,20V15H20M4,15H9V20",
    "compass" to "M12,2L15.5,12L12,22L8.5,12Z",
    "chevronLeft" to "M15,6L9,12L15,18",
    "chevronRight" to "M9,6L15,12L9,18",
    "redo" to "M20,10L15,5M20,10L15,15M20,10H10C2,10 2,20 10,20H13",
    "reverse" to "M7,4L3,8L7,12M3,8H17M17,12L21,16L17,20M21,16H7",
    "freehand" to "M4,20L9,15L14,17L20,5M3,21L7,21",
    "ban" to "M12,3A9,9 0,1 1,11.99 3M6,6L18,18",
    "flag" to "M5,3V21M5,4H16L14,8.5L16,13H5",
    "warning" to "M12,3L2,20H22L12,3ZM12,10V14M12,17V17.5",
    "eyeOff" to "M3,3L21,21M10,6A8,8 0,0 1,21 12M3,12A8,8 0,0 0,14 18",
    "pencil" to "M4,20H8L19,9L15,5L4,16V20Z",
    "more" to "M5,12A1,1 0,1 0,5.01 12M12,12A1,1 0,1 0,12.01 12M19,12A1,1 0,1 0,19.01 12",
    "send" to "M22,2L11,13M22,2L15,22L11,13L2,9L22,2Z"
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
