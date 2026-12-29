package cn.meridian.pocket

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.*
import org.junit.Test

class MapHintTest {
    @Test fun absentBaseNeverAdvertisesCoverageOrSuggestsAnOnlineRetryInIsolation() {
        assertTrue(missingMapCaption(false, true).contains("仅本机"))
        assertTrue(missingMapCaption(false, false).contains("无底图"))
        assertTrue(missingMapCaption(true, false).contains("重试"))
    }
    @Test fun usesSignedDistanceOrCompleteBetterRouteText() {
        assertEquals("⇄ -3.3 km", alternativeLabel(-3272.0, null))
        assertEquals("⇄ +1.2 km", alternativeLabel(1170.0, null))
        assertEquals("⇄ -3 m", alternativeLabel(-3.0, null))
        assertEquals("⇄ 备选路线", alternativeLabel(0.0, null))
        assertEquals("更优路线 · 少爬 46 m", alternativeLabel(-3272.0, "更优路线 · 少爬 46 m"))
    }

    @Test fun measuredTouchTargetAvoidsMarkersAndControlsUsingAnotherVisibleAnchor() {
        val viewport = IntSize(360, 640)
        val target = IntSize(164, 48)
        val blocks = listOf(
            Rect(0f, 0f, 360f, 116f), Rect(0f, 430f, 360f, 640f),
            Rect(295f, 150f, 350f, 410f), Rect(153f, 167f, 181f, 195f),
            Rect(153f, 217f, 181f, 245f), Rect(105f, 260f, 131f, 286f)
        )
        val anchors = listOf(Offset(-60f, 90f), Offset(165f, 204f), Offset(158f, 363f))
        val slot = requireNotNull(alternativeSlot(anchors, viewport, target, blocks, 1f))
        assertEquals(164f, slot.width, 0f)
        assertEquals(48f, slot.height, 0f)
        assertTrue(slot.top > 286)
        assertTrue(blocks.none { slot.overlaps(it.inflate(4f)) })
        assertNull(alternativeSlot(anchors.take(2), viewport, target, blocks, 1f))
        assertNull(alternativeSlot(anchors, viewport, target, listOf(Rect(0f, 0f, 360f, 640f)), 1f))
    }

    @Test fun renderedAndProjectedLabelsUseTheSameLocalizedName() {
        val local = mapOf("name" to "Shanghai", "name_zh" to "上 海", "name:zh-Hans" to "")
        assertEquals("上海", mapLabelKey(MapStyles.resolveLocalizedFeatureName(local, true)))
        assertEquals("上海", mapLabelKey(MapStyles.resolveLocalizedFeatureName(local, false)))
        assertEquals(mapLabelKey("BRIDGE ROAD"), mapLabelKey("Bridge Road"))
        for (china in listOf(true, false)) {
            val expression = MapStyles.localizedNameExpressionForRegion(china)
            val fields = expression.drop(1).dropLast(1).map { it.asJsonArray[1].asString }
            assertEquals(MapStyles.nameFields(china), fields)
        }
    }
}
