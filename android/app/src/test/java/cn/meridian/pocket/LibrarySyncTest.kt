package cn.meridian.pocket

import org.junit.Assert.*
import org.junit.Test

class LibrarySyncTest {
    private fun row()=MeridianDb.BookRow().apply {
        documentId="river"
        manifestSha256="a".repeat(64)
        revision=1
        syncState="synced"
        updatedAtMs=11
    }
    @Test fun latePullCannotClobberLocalEditOrTombstone() {
        val local=row()
        val whenRequested=bookSnapshot(local)
        local.updatedAtMs++
        whenRequested.checkCurrent(local)
        local.manifestSha256="b".repeat(64)
        assertThrows(BookChanged::class.java){ whenRequested.checkCurrent(local) }
        assertThrows(BookChanged::class.java){ whenRequested.checkCurrent(row().apply{deleted=1}) }
        assertThrows(BookChanged::class.java){ whenRequested.checkCurrent(null) }
        assertThrows(BookChanged::class.java){ bookSnapshot(null).checkCurrent(local) }
    }
    @Test fun branchesStayOffSyncIndexUntilExplicitlyEdited() {
        assertFalse(row().apply{syncState="isolated"}.canSync())
        assertFalse(row().apply{syncState="conflict"}.canSync())
        assertTrue(row().apply{syncState="pending"}.canSync())
    }
    @Test fun desktopIndexAndActualArchiveMustMatch() {
        val pts=listOf(Place(115.85,28.67),Place(115.86,28.68))
        val bytes=Portable.write(Board(Plan(pts.map{Pin(it)}),Track(pts)))
        val route=Portable.read(bytes.inputStream())
        val meta=requireNotNull(route.plan.portable)
        assertEquals(meta,requireMatchingBook(route,meta.documentId,meta.revision,meta.manifestHash))
        assertThrows(IllegalArgumentException::class.java){requireMatchingBook(route,"another",meta.revision,meta.manifestHash)}
        assertThrows(IllegalArgumentException::class.java){requireMatchingBook(route,meta.documentId,meta.revision+1,meta.manifestHash)}
        assertThrows(IllegalArgumentException::class.java){requireMatchingBook(route,meta.documentId,meta.revision,"old")}
    }
}
