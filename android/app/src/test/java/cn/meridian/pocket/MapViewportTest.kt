package cn.meridian.pocket

import org.junit.Assert.*
import org.junit.Test

class MapViewportTest {
    @Test fun dynamicPaddingRespectsBoundsAndClamps() {
        val pad = MapViewport.computeCameraPadding(
            viewWidth = 1080,
            viewHeight = 2400,
            density = 2.625f,
            insets = ViewportInsets(leftPx = 0, topPx = 180, rightPx = 160, bottomPx = 600)
        )
        assertTrue(pad.top > 180)
        assertTrue(pad.right > 160)
        assertTrue(pad.bottom > 600)
        assertTrue(pad.left > 0)

        val extreme = MapViewport.computeCameraPadding(
            viewWidth = 1000,
            viewHeight = 1000,
            density = 2f,
            insets = ViewportInsets(leftPx = 900, topPx = 900, rightPx = 900, bottomPx = 900)
        )
        assertTrue(extreme.left + extreme.right < 1000)
        assertTrue(extreme.top + extreme.bottom < 1000)
    }

    @Test fun safeProfileViewExcludesOccludedMargins() {
        val insets = ViewportInsets(leftPx = 0, topPx = 160, rightPx = 140, bottomPx = 500)
        assertTrue(MapViewport.isPointInSafeProfileView(450f, 900f, 1080, 2400, insets))
        assertFalse(MapViewport.isPointInSafeProfileView(450f, 2200f, 1080, 2400, insets))
        assertFalse(MapViewport.isPointInSafeProfileView(450f, 100f, 1080, 2400, insets))
        assertFalse(MapViewport.isPointInSafeProfileView(1050f, 900f, 1080, 2400, insets))
    }

    @Test fun scaleBarComputesCleanMetricSteps() {
        val street = MapViewport.computeScaleBar(lat = 31.23, zoom = 15.0, density = 2.625f)
        assertTrue(street.meters in 50.0..500.0)
        assertTrue(street.label.endsWith(" m"))
        assertTrue(street.widthDp in 38f..96f)

        val country = MapViewport.computeScaleBar(lat = 31.23, zoom = 5.0, density = 2.625f)
        assertTrue(country.meters >= 100_000.0)
        assertTrue(country.label.endsWith(" km"))
    }

    @Test fun bearingNormalization() {
        assertEquals(0.0, MapViewport.normalizeBearing(360.0), 1e-6)
        assertEquals(-90.0, MapViewport.normalizeBearing(270.0), 1e-6)
        assertEquals(45.0, MapViewport.normalizeBearing(-315.0), 1e-6)
    }
}
