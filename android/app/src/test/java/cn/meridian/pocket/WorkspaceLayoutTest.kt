package cn.meridian.pocket

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.*
import org.junit.Test

class WorkspaceLayoutTest {
    @Test fun offlineBudgetsUseIndependentDenominators() {
        val mib = 1_048_576L
        assertEquals(.015625f, storageFraction(16 * mib, 1024 * mib), .0001f)
        assertEquals(.08f, storageFraction(24 * mib, OFFLINE_MAP_LIMIT_BYTES), .0001f)
        assertEquals(1f, storageFraction(1100 * mib, 1024 * mib))
        assertEquals(0f, storageFraction(16 * mib, 0L))
    }

    @Test fun entryIsHiddenAndClassicIsLockedWithoutTouchingTheStoredPreference() {
        assertFalse(workspaceEntryEnabled)
        assertEquals(WorkspaceLayout.CLASSIC, resolveLayout(null))
        for (layout in WorkspaceLayout.entries) assertEquals(WorkspaceLayout.CLASSIC, resolveLayout(layout.id))
        assertEquals(WorkspaceLayout.CLASSIC, resolveLayout("future"))
    }

    @Test fun absentOrUnknownLayoutPreservesOriginalWorkspace() {
        assertEquals(WorkspaceLayout.CLASSIC, WorkspaceLayout.fromId(null))
        assertEquals(WorkspaceLayout.CLASSIC, WorkspaceLayout.fromId("future"))
        assertSame(day, WorkspaceLayout.CLASSIC.palette(false))
        assertSame(night, WorkspaceLayout.CLASSIC.palette(true))
        assertSame(lightGlass, WorkspaceLayout.CLASSIC.surfaces(false, day))
        assertSame(darkGlass, WorkspaceLayout.CLASSIC.surfaces(true, night))
    }

    @Test fun stableIdsRoundTripWithoutDependingOnPickerOrder() {
        val layouts = WorkspaceLayout.entries
        assertEquals(setOf("atlas", "roadbook", "summit", "expedition", "relay", "classic"), layouts.map { it.id }.toSet())
        for (layout in layouts) assertSame(layout, WorkspaceLayout.fromId(layout.id))
    }

    @Test fun themePairsCoverAllFiveLayoutsInBothDisplayModes() {
        fun check(label: String, fg: Color, bg: Color) {
            val f = fg.luminance() + .05f
            val b = bg.luminance() + .05f
            val contrast = maxOf(f, b) / minOf(f, b)
            assertTrue("$label, text $fg on $bg has contrast $contrast", contrast >= 4.5f)
        }
        for (layout in WorkspaceLayout.entries - WorkspaceLayout.CLASSIC) for (dark in listOf(false, true)) {
            val c = layout.palette(dark)
            assertEquals(dark, c.isDark)
            for (fg in listOf(c.ink, c.muted, c.green, c.orange)) {
                for (bg in listOf(c.paper, c.panel, c.pale)) check(layout.id, fg, bg)
            }
            check(layout.id, c.onAccent, c.green)
        }
    }

    @Test fun stationDistancesUseVerifiedSecondPassAndSkipHiddenBends() {
        val a = Place(120.1, 30.0)
        val b = Place(120.2, 30.0)
        val c = Place(120.2, 30.1)
        val t = Track(listOf(a, b, c, b, a), verifiedBreaks = listOf(3))
        val plan = Plan(listOf(Pin(a), Pin(c, shape = true), Pin(b), Pin(a)))
        assertEquals(listOf(0.0, t.along[3], t.meters), itineraryDistances(t, plan))
    }

    @Test fun stationDistanceFallsBackToPathProjectionOnlyForMatchingTracks() {
        val a = Place(121.0, 31.0)
        val b = Place(121.0, 31.1)
        val c = Place(121.1, 31.1)
        val t = Track(listOf(a, b, c))
        assertEquals(listOf(0.0, t.along[1], t.meters), itineraryDistances(t, Plan(listOf(Pin(a), Pin(b), Pin(c)))))
        assertNull(itineraryDistances(t, Plan(listOf(Pin(a), Pin(a), Pin(c)))))
        assertNull(itineraryDistances(t, Plan(listOf(Pin(a), Pin(Place(121.05, 31.05)), Pin(c)))))
        assertNull(itineraryDistances(t, Plan(listOf(Pin(c), Pin(a)))))
    }

    @Test fun stationUnitsAndNameFallback() {
        assertEquals("0 m", stopDistanceText(0.0))
        assertEquals("128 m", stopDistanceText(128.2))
        assertEquals("2.5 km", stopDistanceText(2475.0))
        val pin = Pin(Place(120.0, 30.0))
        assertEquals("途经点 2", stationName(pin, 2, 5, emptyMap()))
        assertEquals("车站", stationName(pin.copy(label = "车站"), 1, 5, emptyMap()))
    }

    @Test fun stationsFitByWholeSlotsInBothDirectionsWithoutClippingTheFifthStop() {
        for (width in listOf(292f, 324f, 384f, 420f)) assertEquals(5, stationSlots(5, width, 1f))
        for (width in listOf(240f, 292f, 384f, 512f)) for (scale in listOf(1f, 1.3f, 2f)) {
            val slots = stationSlots(20, width, scale)
            assertTrue(slots >= 1 && 58 * scale * slots + 48 <= width)
        }
    }

    @Test fun scaleBarMatchesTheMeasuredGroundSpanAcrossScreenDensities() {
        // A 96 dp screen sample spanning 37 km should render a 20 km bar on every device.
        for (dpi in listOf(1f, 2.625f, 3.5f)) {
            val mpp = 37000.0 / (96 * dpi)
            val spec = MapViewport.computeScaleBar(30.0, 8.0, dpi, mpp)
            assertEquals("20 km", spec.label)
            assertEquals(spec.meters, mpp * dpi * spec.widthDp, .01)
        }
        val zoomed = MapViewport.computeScaleBar(70.0, 19.0, 2.5f, .017)
        assertEquals(2.0, zoomed.meters, 1e-5)
        assertEquals(2.0, zoomed.widthDp * 2.5 * .017, .001)
    }

    @Test fun completionRequiresVerificationForEachSeparateResource() {
        assertEquals("99%", offlinePartStatus(OfflinePart(count = 100, expected = 100), true))
        assertEquals("45%", offlinePartStatus(OfflinePart(bytes = 450L, total = 1000L), false))
        assertEquals("已就绪", offlinePartStatus(OfflinePart(complete = true), false))
        assertEquals("准备中", offlinePartStatus(OfflinePart(), true))
        assertEquals("未就绪", offlinePartStatus(OfflinePart(), false))
        assertEquals("7 项", offlinePartStatus(OfflinePart(count = 7), false))
        assertEquals("等 Wi-Fi", OfflineStateKind.NEEDS_WIFI.actionLabel())
        assertEquals("下一批", OfflineStateKind.NEXT_BATCH.actionLabel())
        assertEquals("已暂停", OfflineStateKind.PAUSED.actionLabel())
        assertEquals(OfflineStateKind.entries.size, OfflineStateKind.entries.map { it.actionLabel() }.distinct().size)
    }
}
