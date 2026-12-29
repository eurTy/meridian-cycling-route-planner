package cn.meridian.pocket

import org.junit.Assert.*
import org.junit.Test

class RouteLibraryWriterTest {
    private val start=Place(115.860,28.650)
    private val stop=Place(115.865,28.653)
    private val finish=Place(115.870,28.655)
    private val cue=CuePoint("stop",CueKind.WATER,"补水",stop)
    private val plan=Plan(listOf(Pin(start),Pin(finish)),cues=listOf(cue))

    private fun roundTrip(board:Board)=Portable.read(Portable.write(board).inputStream())
    private fun imported():Board {
        val selected=Track(listOf(start,stop,finish))
        val backup=Choice(plan,Track(listOf(start,stop.copy(lat=28.654),finish)))
        val amap=Choice(plan,Track(listOf(start,stop.copy(lat=28.652),finish),source=Provider.AMAP))
        return roundTrip(Board(plan,selected,backup,amap))
    }

    @Test fun removingLastCueSurvivesPendingRevisionAndSubsequentExport() {
        val old=imported()
        val meta=requireNotNull(old.plan.portable)
        val prior=requireNotNull(roundTrip(old).plan.portable)
        assertEquals(1,prior.cues.size)
        val regions=mapOf(start.pair() to "南昌")
        val changed=old.copy(plan=old.plan.copy(cues=emptyList(),portable=meta.copy(cues=emptyList(),regions=regions)))
        val current=changed.atLibraryRevision(prior)
        val reopened=roundTrip(current)
        val next=requireNotNull(reopened.plan.portable)
        assertTrue(reopened.plan.cues.isEmpty())
        assertTrue(next.cues.isEmpty())
        assertEquals(regions,next.regions)
        assertEquals(prior.manifestHash,next.parentManifestSha256)
        assertEquals(prior.revision+1,next.revision)
    }

    @Test fun forkedImportAndConflictKeepSeparateIdOnEveryChoice() {
        val board=imported()
        val original=requireNotNull(board.plan.portable)
        for(prefix in listOf("import_","conflict_")) {
            val key=prefix+original.manifestHash
            val assigned=assignLibraryIdentity(board,key)
            for(choice in listOf(assigned,assigned.choose(requireNotNull(assigned.other)),assigned.choose(requireNotNull(assigned.amap)))) {
                val saved=requireNotNull(roundTrip(choice).plan.portable)
                assertEquals(key,saved.documentId)
                assertEquals(original.manifestHash,saved.parentManifestSha256)
                assertEquals(original.revision+1,saved.revision)
            }
            assertEquals(original,board.plan.portable)
            assertTrue(assigned.isolated)
        }
    }

    @Test fun legacyLongConflictIdsGetStableDistinctPortableAliases() {
        val board=imported()
        val oldKey="a".repeat(96)+"_remote_r2"
        val assigned=assignLibraryIdentity(board,oldKey)
        val key=requireNotNull(roundTrip(assigned).plan.portable).documentId
        assertTrue(key.matches(Regex("[A-Za-z0-9_-]{1,96}")))
        assertEquals(key,assignLibraryIdentity(board,oldKey).plan.portable?.documentId)
        assertNotEquals(key,assignLibraryIdentity(board,oldKey+"1").plan.portable?.documentId)
        assertNotEquals(key,board.plan.portable?.documentId)
    }

    @Test fun revisionPropagationKeepsReadOnlyProtectionAndAltParent() {
        val board=imported()
        val prior=requireNotNull(roundTrip(board).plan.portable)
        val locked=board.copy(plan=board.plan.copy(portable=prior.copy(readOnly="仅查看")))
        assertThrows(IllegalArgumentException::class.java) { Portable.write(locked.atLibraryRevision(prior)) }
        val refreshed=board.atLibraryRevision(prior)
        val restored=DraftCodec.decode(DraftCodec.encode(refreshed))
        val selected=restored.choose(requireNotNull(restored.other))
        assertEquals(prior.manifestHash,roundTrip(selected).plan.portable?.parentManifestSha256)
    }
}
