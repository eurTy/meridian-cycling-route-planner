package cn.meridian.pocket

data class BookSnapshot(val hash:String?, val revision:Int, val deleted:Boolean, val updatedAt:Long)
internal fun bookSnapshot(row:MeridianDb.BookRow?) = BookSnapshot(row?.manifestSha256,row?.revision ?: 0,
    row?.deleted == 1,row?.updatedAtMs ?: 0L)
internal class BookChanged : IllegalStateException("路线已更新")
internal fun BookSnapshot.checkCurrent(row:MeridianDb.BookRow?) {
    val current = bookSnapshot(row)
    if (hash != current.hash || revision != current.revision || deleted != current.deleted ||
        (deleted && updatedAt != current.updatedAt)) throw BookChanged()
}
internal fun MeridianDb.BookRow.canSync() = syncState != "isolated" && syncState != "conflict"
internal fun requireMatchingBook(board:Board,id:String,revision:Int,hash:String):PortableMeta {
    val meta = requireNotNull(board.plan.portable)
    require(meta.documentId == id && meta.revision == revision && meta.manifestHash == hash)
    return meta
}

internal class LibrarySync(private val store:Repository) : LocalSyncStore {
    private var snapshot = emptyMap<String,BookSnapshot>()
    override fun listLocalSummaries() = store.listSyncSummaries().also { rows ->
        snapshot = rows.associate { it.documentId to BookSnapshot(it.manifestSha256,it.revision,it.deleted,it.updatedAtMs) }
    }
    private fun expected(id:String) = snapshot[id] ?: bookSnapshot(null)
    override fun readLocalBookBytes(documentId:String):ByteArray? {
        val row = store.findBook(documentId)
        expected(documentId).checkCurrent(row)
        return row?.takeIf { it.canSync() && it.deleted==0 }?.let { store.readBookBytes(it.filePath) }
    }
    override fun applyPulledBook(summary:SyncBookSummary,bytes:ByteArray) {
        if(store.findBook(summary.documentId)?.canSync()==false)return
        val board = Portable.read(bytes.inputStream())
        val meta = requireMatchingBook(board,summary.documentId,summary.revision,summary.manifestSha256)
        store.upsertBook(meta.documentId,board.plan.title,meta.revision,meta.manifestHash,meta.parentManifestSha256,
            board.route?.meters ?: summary.distanceM,board.plan.visible.size,bytes,"synced",summary.updatedAtMs,
            board=board,expected=expected(meta.documentId))
    }
    override fun markLocalSynced(documentId:String,remoteSummary:SyncBookSummary) =
        store.markBookSynced(documentId,remoteSummary)
    override fun confirmExisting(remoteSummary:SyncBookSummary) {
        val id=remoteSummary.documentId
        if (store.findBook(id)?.syncState=="pending") store.markBookSynced(id,remoteSummary)
    }
    override fun applyRemoteDelete(documentId:String) {
        store.softDeleteBook(documentId,expected=expected(documentId))
    }
    override fun preserveConflictBranch(local:SyncBookSummary,remote:SyncBookSummary,remoteBytes:ByteArray) {
        val board = Portable.read(remoteBytes.inputStream())
        val meta = requireMatchingBook(board,remote.documentId,remote.revision,remote.manifestSha256)
        val id = "conflict_"+meta.manifestHash
        if(store.findBook(id)!=null)return
        store.upsertBook(id,board.plan.title+"（电脑版 r"+remote.revision+"）",meta.revision,meta.manifestHash,
            meta.parentManifestSha256,board.route?.meters ?: remote.distanceM,board.plan.visible.size,
            remoteBytes,"conflict",remote.updatedAtMs,local.documentId,board,expected=bookSnapshot(null))
    }
}
