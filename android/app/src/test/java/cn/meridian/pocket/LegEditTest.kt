package cn.meridian.pocket

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LegEditTest {
    @get:Rule val folder=TemporaryFolder()

    @Test fun desktopEditOnlyRoutesChangedLegsAndReopensFromLibraryFiles() {
        val file=interopFixture("continuous-water-desktop.meridian")
        val original=file.inputStream().use(Portable::read)
        assertTrue(original.isolated)
        assertNull(original.editBlock)
        val meta=original.plan.portable!!
        val saved=folder.newFolder("synced-books")
        lateinit var path:String
        val writer=RouteLibraryWriter { updated,bytes,isolated ->
            assertTrue(isolated)
            assertFalse(updated.dirty)
            path=persistBookFile(saved,bytes)
        }
        val calls=mutableListOf<List<Place>>()
        fun update(board:Board,pins:List<Pin>,expected:Int):Board {
            calls.clear()
            val result=board.editLegs(board.plan.copy(pins=pins)) {
                calls+=it.points
                Track(it.points.map { pt -> pt.copy(height=35.0) },source=Provider.ONLINE)
            }.primary
            assertEquals(expected,calls.size)
            assertTrue(calls.none { it.contains(original.plan.points.first()) })
            val draft=DraftCodec.decode(DraftCodec.encode(board.copy(plan=result.plan,route=result.line,dirty=true)))
            assertTrue(draft.dirty)
            writer.commit(1L,draft,true)
            val reopened=File(path).inputStream().use(Portable::read)
            assertEquals(Provider.ONLINE,reopened.route!!.section(
                reopened.route!!.verifiedBreaks!!.last(),reopened.route!!.nodes.lastIndex).source)
            assertEquals(meta.documentId,reopened.plan.portable!!.documentId)
            assertEquals(board.plan.portable!!.manifestHash,reopened.plan.portable!!.parentManifestSha256)
            assertEquals(board.plan.portable!!.revision+1,reopened.plan.portable!!.revision)
            assertEquals(original.route!!.originals!!.first(),reopened.route!!.originals!!.first())
            assertEquals(original.plan.cues,reopened.plan.cues)
            return reopened
        }
        val pins=original.plan.pins.toMutableList()
        pins.add(2,Pin(Place(0.013,0.001)))
        val inserted=update(original,pins,2)
        pins[2]=Pin(Place(0.013,0.002))
        val moved=update(inserted,pins,2)
        pins.removeAt(2)
        val removed=update(moved,pins,1)
        assertEquals(3,saved.listFiles()!!.size)
        assertThrows(IllegalStateException::class.java) {
            removed.editLegs(removed.plan.copy(pins=removed.plan.pins+Pin(Place(0.02,0.01)))) { error("no route") }
        }
        assertEquals(original.plan.points,removed.plan.points)
        assertNull(removed.editBlock)
        assertNotNull(removed.copy(recording=true).editBlock)
        assertThrows(IllegalArgumentException::class.java) { writer.commit(1L,removed.copy(recording=true),true) }
    }

    @Test fun mixedDesktopAndAccessStayIntactAcrossEdit() {
        val opened=PortableArchive.open(interopFixture("river-mixed-desktop.meridian").inputStream())
        val entries=opened.entries.toMutableMap()
        val key=entries.keys.first { it.startsWith("tracks/") }
        val first=PortableArchive.json(entries.getValue(key))
        first.list("parts")[0].asJsonObject.addProperty("source","amap")
        first.list("risks").add(com.google.gson.JsonObject().apply {
            addProperty("kind","road-access");addProperty("access","prohibited")
            addProperty("label","禁止骑行");addProperty("distanceM",50)
        })
        entries[key]=PortableArchive.bytes(first)
        val board=Portable.read(PortableArchive.pack(null,entries).inputStream())
        assertNull(board.editBlock)
        val next=board.editLegs(board.plan.copy(pins=board.plan.pins+Pin(Place(115.95,28.72)))){Track(it.points)}.primary
        val book=Portable.read(Portable.write(Board(next.plan,next.line)).inputStream())
        assertNotNull(book.navigationBlock)
        assertEquals(board.route!!.originals!!.first(),book.route!!.originals!!.first())
    }
}
