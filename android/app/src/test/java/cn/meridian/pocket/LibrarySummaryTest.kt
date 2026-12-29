package cn.meridian.pocket

import org.junit.Assert.*
import org.junit.Test

class LibrarySummaryTest {
    private val start = Place(115.01, 28.01, 0.0)
    private val end = Place(115.08, 28.02, 36.0)
    private val plan = Plan(listOf(Pin(start, label = "南门"), Pin(end, label = "北门")))
    private fun book(id: String, state: String = "local") = MeridianDb.BookRow().apply {
        documentId = id
        title = id
        manifestSha256 = "a".repeat(64)
        syncState = state
        filePath = "intentionally-absent"
    }

    @Test fun routeSummaryIsComputedFromRouteOnceAndProjectedWithoutReadingFiles() {
        val track = Track(listOf(start, end))
        val addresses = mutableListOf<Place>()
        val summary = describeLibraryRoute(Board(plan, track)) {
            addresses += it
            if (it == start) Address("起点", "江西 · 南昌 红谷滩区") else Address("终点", "江西 · 南昌 东湖区")
        }!!
        val row = book("环湖骑行")
        summary.writeTo(row)
        assertEquals(listOf(start, end), addresses)
        assertEquals(track.meters, row.distanceM, 0.0)
        assertEquals(36.0, row.ascentM!!, 0.0)
        assertFalse(row.partialElevation)
        assertEquals(track.steepCount, row.steepCount)
        assertEquals("红谷滩区", row.startLabel)
        assertEquals("东湖区", row.endLabel)
        assertEquals(4, LibraryPreview.project(row.previewPolyline).size)
        for (q in listOf("南昌", "环湖", "东湖区", "南门")) {
            val list = libraryIndex(listOf(row), emptyList(), LibraryFilter.ALL, q, emptySet(), OfflineRouteState(), null)
            assertEquals(listOf(row), list.routes)
        }
        assertEquals(2, addresses.size)
    }

    @Test fun uncertainElevationDoesNotTurnIntoZeroGain() {
        assertNull(describeLibraryRoute(Board(plan)))
        val missing = Track(listOf(start.copy(height = null), end.copy(height = null)))
        assertNull(describeLibraryRoute(Board(plan, missing))!!.ascent)
        val partial = Track(listOf(start, Place(115.04, 28.01, 12.0), end.copy(height = null)))
        val summary = describeLibraryRoute(Board(plan, partial))!!
        assertTrue(summary.partial)
        assertEquals(partial.ascent.toDouble(), summary.ascent!!, 0.0)
        assertEquals("南门", summary.start)
        assertEquals("北门", summary.finish)
    }

    @Test fun tinyThumbnailsRetainEndpointsAndHighCurvatureTurns() {
        val nodes = List(10_001) { Place(115.0 + it / 100_000.0, if (it == 5276) 28.01 else 28.0) }
        val encoded = LibraryPreview.encode(nodes)
        val compact = TrackParser.decodePolyline6(encoded)
        assertEquals(150, compact.size)
        assertEquals(nodes.first(), compact.first())
        assertEquals(nodes.last(), compact.last())
        assertTrue(compact.any { it.lat == 28.01 })
        assertTrue(compact.zipWithNext().all { (a,b) -> b.lon > a.lon })
        assertEquals(300, LibraryPreview.project(encoded).size)
        assertEquals(encoded, LibraryPreview.compact(encoded))
    }

    @Test fun projectionTreatsDateLineAsLocalAndEmptyAsUnavailable() {
        val nodes = listOf(Place(179.99, .0), Place(-180.0, .01), Place(-179.99, .0))
        val xy = LibraryPreview.project(LibraryPreview.encode(nodes))
        assertEquals(.5f, xy[2], .0001f)
        assertTrue(xy[3] < xy[1])
        assertTrue(LibraryPreview.project("").isEmpty())
        assertTrue(LibraryPreview.project(LibraryPreview.encode(listOf(start))).isEmpty())
    }

    @Test fun migrationAddsOnlyMetadataAndKeepsDetailedRidePolylineForMap() {
        val steps = MeridianMigrations.ADD_SUMMARY_COLUMNS
        assertTrue(steps.all { it.startsWith("ALTER TABLE ") && it.contains(" ADD COLUMN ") })
        for (field in listOf("ascentM", "partialElevation", "steepCount", "previewPolyline", "offlineReady", "newFromDesktop")) {
            assertTrue(steps.any { it.startsWith("ALTER TABLE books ADD COLUMN $field ") })
        }
        assertTrue(steps.any { it.startsWith("ALTER TABLE rides ADD COLUMN mapPolyline ") })
        val legacy = TrackParser.encodePolyline6(List(2000) { ParsedTrackPoint(28.0, 115.0 + it * 1e-5, null, null) })
        val thumbnail = LibraryPreview.compact(legacy)
        assertEquals(150, TrackParser.decodePolyline6(thumbnail).size)
        assertEquals(2000, TrackParser.decodePolyline6(legacy).size)
    }

    @Test fun focusCardOnlyOccupiesOneSlotAndViewedBooksCollapse() {
        val visible = book("电脑来稿", "synced").apply { newFromDesktop = true }
        val updated = book("改过路线", "pending")
        val deleted = book("隐藏", "pending").apply { deleted = 1 }
        val local = book("本机")
        fun home() = libraryIndex(listOf(deleted, visible, updated, local), emptyList(), LibraryFilter.ALL,
            "", emptySet(), OfflineRouteState(), null)
        assertSame(visible, home().focus)
        assertEquals(listOf(updated, local), home().routes)
        visible.newFromDesktop = false
        assertSame(updated, home().focus)
        updated.syncState = "synced"
        assertNull(home().focus)
        assertEquals(listOf(visible, updated, local), home().routes)
    }

    @Test fun onlyExactSavedRevisionCanStandInForALibraryRow() {
        val saved = book("江滨").apply { manifestSha256 = "abc"; documentId = "route-42" }
        assertTrue(saved.isOpenRevision("route-42", "abc"))
        assertFalse(saved.isOpenRevision("route-43", "abc"))
        assertFalse(saved.isOpenRevision("route-42", "xyz"))
        assertFalse(saved.isOpenRevision(null, null))
        saved.manifestSha256 = ""
        assertFalse(saved.isOpenRevision("route-42", ""))
    }

    @Test fun taskViewsKeepPendingBooksInSortOrderWithoutHidingNewTransfers() {
        val pending = book("待传", "pending").apply { distanceM = 12_000.0 }
        val other = book("本地").apply { distanceM = 18_000.0 }
        val received = book("新路线", "synced").apply { newFromDesktop = true }
        fun home() = libraryIndex(listOf(pending, other, received), emptyList(), LibraryFilter.ALL, "",
            emptySet(), OfflineRouteState(), null, LibraryOrder.LONGEST, pinPending = false)
        assertSame(received, home().focus)
        assertEquals(listOf(other, pending), home().routes)
        assertEquals(3, home().counts.getValue(LibraryFilter.ALL))
        received.newFromDesktop = false
        assertNull(home().focus)
        assertEquals(listOf(other, pending, received), home().routes)
    }

    @Test fun handoffDoesNotDisplayPriorVersionAsReceived() {
        val one = book("跨江", "synced")
        val event = SyncHandoffEvent(one.documentId, one.title, 2, "b".repeat(64), 2000)
        fun home() = libraryIndex(listOf(one), emptyList(), LibraryFilter.ALL, "", emptySet(), OfflineRouteState(), event)
        assertNull(home().focus)
        assertSame(event, home().handoff)
        one.manifestSha256 = event.manifestSha256
        assertSame(one, home().focus)
        assertTrue(home().routes.isEmpty())
    }

    @Test fun readyFilterRequiresLocalDataAndMatchingRoute() {
        val row = book("跨江").apply { tileNames = "A,B"; offlineKey = "id"; offlineReady = true }
        val tiles = setOf("A", "B")
        val state = OfflineRouteState(OfflineStateKind.PREPARING, 42, "id")
        assertFalse(row.offlineAvailable(setOf("A"), OfflineRouteState()))
        assertFalse(row.offlineAvailable(tiles, state))
        assertTrue(row.offlineAvailable(tiles, state.copy(routeKey = "other")))
        row.offlineReady = false
        assertTrue(row.offlineAvailable(tiles, OfflineRouteState(OfflineStateKind.READY, 100, "id")))
        assertFalse(row.offlineAvailable(tiles, OfflineRouteState(OfflineStateKind.READY, 100, "other")))
    }

    @Test fun filtersSeparateLocalComputerAndRideMetadata() {
        val desktop = book("江边", "synced")
        val local = book("环湖", "isolated")
        val ride = MeridianDb.RideRow().apply { title = "晨骑"; sourceApp = "Garmin"; sourceFormat = "fit" }
        fun search(filter: LibraryFilter, q: String) = libraryIndex(listOf(desktop, local),
            listOf(ride), filter, q, emptySet(), OfflineRouteState(), null)
        assertEquals(listOf(desktop), search(LibraryFilter.COMPUTER, "").routes)
        assertTrue(search(LibraryFilter.COMPUTER, "").rides.isEmpty())
        assertEquals(listOf(local), search(LibraryFilter.ALL, "环湖").routes)
        assertEquals(listOf(ride), search(LibraryFilter.RIDES, "晨").rides)
        assertEquals(listOf(ride), search(LibraryFilter.ALL, "FIT").rides)
        assertTrue(search(LibraryFilter.RIDES, "").routes.isEmpty())
        assertEquals("佳明", rideSource(ride))
    }
}
