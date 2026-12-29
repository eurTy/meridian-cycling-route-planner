package cn.meridian.pocket

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

/** One local library row contains an ordered bundle of intact v1 books. No synthetic connecting edge. */
internal fun relayHash(hashes:List<String>) = PortableArchive.sha256(hashes.joinToString("\n").toByteArray())

internal fun packRelay(refs:List<RelayReference>,download:(RelayReference)->ByteArray):ByteArray {
    require(refs.size in 1..4096 && refs.distinctBy { it.documentId }.size==refs.size)
    val out=ByteArrayOutputStream()
    DataOutputStream(out).use { data ->
        data.writeInt(refs.size)
        for(ref in refs){
            val bytes=download(ref)
            require(bytes.size<=64*1024*1024-out.size()) { "分段路线体积过大" }
            val file=PortableArchive.open(bytes.inputStream())
            require(file.documentId==ref.documentId && file.revision==ref.revision && file.hash==ref.manifestSha256)
            data.writeInt(bytes.size)
            data.write(bytes)
        }
    }
    return out.toByteArray()
}

internal fun readRelay(bytes:ByteArray,hash:String):List<Board> {
    val data=DataInputStream(bytes.inputStream())
    val count=data.readInt()
    require(count in 1..4096)
    val boards=List(count){
        val size=data.readInt()
        require(size in 1..minOf(data.available(),16*1024*1024))
        Portable.read(ByteArray(size).also(data::readFully).inputStream())
    }
    require(data.available()==0 && relayHash(boards.map { it.plan.portable!!.manifestHash })==hash)
    return boards
}

internal fun MeridianDb.BookRow.readRelay()=readRelay(File(filePath).readBytes(),manifestSha256)

internal fun relaySummary(boards:List<Board>):RouteSummary {
    val all=boards.map { requireNotNull(describeLibraryRoute(it)) }
    return all.first().copy(distance=all.sumOf { it.distance },finish=all.last().finish,
        ascent=if(all.all { it.ascent!=null })all.sumOf { it.ascent!! } else null,
        partial=all.any { it.partial },steep=all.sumOf { it.steep },
        regions=all.joinToString(" ") { it.regions }.take(1024),key="",tiles="")
}
