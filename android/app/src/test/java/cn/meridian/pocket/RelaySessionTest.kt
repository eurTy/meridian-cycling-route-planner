package cn.meridian.pocket

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RelaySessionTest {
    @get:Rule val folder=TemporaryFolder()

    @Test fun splitAtChosenStopAndDecodeBothFiles() {
        val original=interopFixture("continuous-water-desktop.meridian").inputStream().use(Portable::read)
        val parts=original.relayParts(original.splitStops()!!,setOf(1))
        assertEquals(2,parts.size)
        assertEquals(3,original.plan.visible.size)
        assertTrue(parts.all { it.plan.portable==null })
        val session=RelaySession(parts)
        val decoded=parts.mapIndexed { i,b ->
            val file=folder.newFile(session.fileName(i,"fit"))
            file.writeBytes(RouteFiles.fit(b.route!!,unix=1800000000,title=session.courseName(i),
                points=b.plan.visible,cuePoints=b.plan.cues,serial=session.serialBase+i))
            readCourse(file.readBytes())
        }
        assertEquals(2,decoded.map { it.serial }.distinct().size)
        assertEquals(2,decoded.map { it.title }.distinct().size)
        assertTrue(decoded.first().title.startsWith("01/02"))
        for(course in decoded){
            assertEquals(0.0,course.recordsM.first(),0.001)
            assertEquals(1000.0,course.recordsM.last(),0.02)
            assertEquals(1000.0,course.lapsM.single(),0.02)
        }
        assertEquals(500.0,decoded.first().cues.single { "Water" in it.name }.distanceM,0.01)
        assertFalse(decoded.last().cues.any { "Water" in it.name })
        val launch=session.launched(ExportRequest("fit",targetPackage="com.wahoofitness.boltcompanion"))
        assertTrue(launch.awaitingReturn)
        val returned=launch.returned()
        assertEquals(1,returned.next)
        assertEquals("发送下一段 (2/2)", returned.actionLabel(1))
        assertEquals("重新发送 (1/2)", returned.actionLabel(0))
        assertEquals("重新发送 (2/2)", returned.launched(returned.last!!.copy(part=1)).returned().actionLabel(1))
        assertFalse(returned.awaitingReturn)
        assertSame(returned,returned.returned())
        assertEquals(1,returned.launched(returned.last!!).next)
    }

    @Test fun wholeGroupStoredOnceAndMissingOrReorderedBooksCannotPass() {
        val bytes=listOf("continuous-water","river-mixed").map { interopFixture("$it-desktop.meridian").readBytes() }
        val refs=bytes.map { PortableArchive.open(it.inputStream()).run { RelayReference(documentId,revision,hash) } }
        val hash=relayHash(refs.map { it.manifestSha256 })
        val packed=packRelay(refs){bytes[refs.indexOf(it)]}
        val path=persistBookFile(folder.root,packed,true)
        assertTrue(path.endsWith(".relay"))
        assertEquals(1,folder.root.listFiles()!!.size)
        val stored=readRelay(File(path).readBytes(),hash)
        assertEquals(refs.map { it.documentId },stored.map { it.plan.portable!!.documentId })
        assertThrows(IllegalArgumentException::class.java){readRelay(packed.copyOf(packed.size-5),hash)}
        assertThrows(IllegalArgumentException::class.java){readRelay(packed,relayHash(refs.reversed().map {it.manifestSha256}))}
        assertThrows(IllegalArgumentException::class.java){packRelay(refs){bytes.first()}}
    }
}
