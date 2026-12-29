package cn.meridian.pocket

internal class HandoffInbox {
    private val seen=linkedSetOf<String>()
    fun begin(event:SyncHandoffEvent, deviceId:String):Boolean {
        if(event.targetDeviceId.isNotEmpty() && event.targetDeviceId!=deviceId)return false
        val key=event.transferId.ifEmpty { event.manifestSha256 }
        if(!seen.add(key))return false
        if(seen.size>64)seen.remove(seen.first())
        return true
    }
}

/** Read back the library file and validate the exact revision, also when ordinary sync won the race. */
internal fun Repository.receiveHandoff(ev:SyncHandoffEvent, transport:LanDirectTransport,
                                      active:()->Boolean):MeridianDb.BookRow {
    fun verify(row:MeridianDb.BookRow):MeridianDb.BookRow {
        val current=requireNotNull(findBook(row.documentId))
        require(current.deleted==0 && current.manifestSha256==ev.manifestSha256)
        val board=Portable.read(requireNotNull(readBookBytes(current.filePath)).inputStream())
        requireMatchingBook(board,ev.documentId,ev.revision,ev.manifestSha256)
        return current
    }
    val local=findBook(ev.documentId)
    if(local?.deleted==0 && local.manifestSha256==ev.manifestSha256)return verify(local)
    val raw=transport.downloadBook(ev.documentId,ev.manifestSha256)
    val board=Portable.read(raw.inputStream())
    val meta=requireMatchingBook(board,ev.documentId,ev.revision,ev.manifestSha256)
    val fork=local!=null && (!local.canSync() || local.deleted==1 ||
        meta.parentManifestSha256!=local.manifestSha256 || ev.revision<=local.revision)
    val id=if(fork)"conflict_"+meta.manifestHash else meta.documentId
    if(fork)findBook(id)?.let { return verify(it) }
    check(active())
    val row=try {
        upsertBook(id,board.plan.title,meta.revision,meta.manifestHash,meta.parentManifestSha256,
            requireNotNull(board.route).meters,board.plan.visible.size,raw,if(fork)"conflict" else "synced",
            ev.updatedAtMs,conflictOf=if(fork)ev.documentId else null,board=board,
            expected=bookSnapshot(if(fork)null else local))
    } catch (e:BookChanged) { findBook(id) ?: throw e }
    return verify(row)
}
