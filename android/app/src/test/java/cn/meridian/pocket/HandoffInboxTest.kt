package cn.meridian.pocket

import org.junit.Assert.*
import org.junit.Test

class HandoffInboxTest {
    @Test fun preservationNoticeRequiresUnsavedChangesOnTheActiveCanvas() {
        val edited = Board(Plan.demo, dirty = true)
        assertTrue(edited.hasUnsavedPlanning(mapEditing = true, routeSaved = false))
        assertFalse(edited.hasUnsavedPlanning(mapEditing = false, routeSaved = false))
        assertFalse(edited.hasUnsavedPlanning(mapEditing = true, routeSaved = true))
        assertFalse(edited.copy(dirty = false).hasUnsavedPlanning(true, false))
        assertFalse(edited.copy(recording = true).hasUnsavedPlanning(true, false))
        assertFalse(edited.copy(plan = edited.plan.copy(pins = emptyList())).hasUnsavedPlanning(true, false))
    }

    @Test fun summaryUsesOnlyPersistedMeasurementsAndNoTransferGaps() {
        val row = MeridianDb.BookRow()
        assertEquals("已保存至路线库", row.incomingSummary(0))
        row.distanceM = 16820.0
        assertEquals("16.82 km · 已保存至路线库", row.incomingSummary(0))
        row.ascentM = 118.0
        assertEquals("16.82 km · 爬升 118 m · 已保存至路线库", row.incomingSummary(0))
        row.partialElevation = true
        assertTrue(row.incomingSummary(0).contains("已知爬升 118 m"))
        row.ascentM = Double.NaN
        assertFalse(row.incomingSummary(0).contains("爬升"))
        val boards = listOf("continuous-water", "river-mixed").map {
            interopFixture("$it-desktop.meridian").inputStream().use(Portable::read)
        }
        relaySummary(boards).writeTo(row)
        val distance = boards.sumOf { it.route!!.meters }
        assertEquals(distance, row.distanceM, 0.001)
        assertTrue(row.incomingSummary(2).startsWith("2 段骑行 · " + String.format(java.util.Locale.US, "%.2f km", distance / 1000)))
        if (boards.all { it.route!!.hasElevation }) {
            assertEquals(boards.sumOf { it.route!!.ascent }.toDouble(), row.ascentM!!, 0.001)
        } else assertFalse(row.incomingSummary(2).contains("爬升"))
    }

    @Test fun exactDeviceAndTransferOnly() {
        val inbox=HandoffInbox()
        val ev=SyncHandoffEvent("one","Route",1,"a".repeat(64),1,transferId="attempt",targetDeviceId="phone")
        assertFalse(inbox.begin(ev,"other"))
        assertTrue(inbox.begin(ev,"phone"))
        assertFalse(inbox.begin(ev.copy(updatedAtMs=2),"phone"))
        assertTrue(inbox.begin(ev.copy(transferId="resend"),"phone"))
    }
}
