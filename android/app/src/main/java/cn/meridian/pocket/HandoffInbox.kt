package cn.meridian.pocket

import java.util.Locale
import kotlin.math.roundToInt

internal fun Board.hasUnsavedPlanning(mapEditing: Boolean, routeSaved: Boolean): Boolean =
    mapEditing && dirty && !routeSaved && !recording && plan.pins.isNotEmpty()

// The persisted summary adds only the riding sections, excluding transfer gaps.
internal fun MeridianDb.BookRow.incomingSummary(sections: Int): String = buildList {
    if (sections > 1) add("${sections} 段骑行")
    if (distanceM.isFinite() && distanceM > 0.0) add(String.format(Locale.US, "%.2f km", distanceM / 1000))
    ascentM?.takeIf { it.isFinite() && it >= 0.0 }?.let {
        val label = if (partialElevation) "已知爬升" else "爬升"
        add("$label ${it.roundToInt()} m")
    }
    add("已保存至路线库")
}.joinToString(" · ")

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
    if(ev.sections.isNotEmpty()){
        val hash=relayHash(ev.sections.map { it.manifestSha256 })
        require(hash==ev.manifestSha256 && ev.documentId=="relay_"+hash)
        val existing=findBook(ev.documentId)
        if(existing!=null){
            require(existing.deleted==0 && existing.manifestSha256==hash)
            existing.readRelay()
            return existing
        }
        val bytes=packRelay(ev.sections){ ref ->
            check(active())
            transport.downloadBook(ref.documentId,ref.manifestSha256)
        }
        val group=readRelay(bytes,hash)
        check(active())
        val row=upsertBook(ev.documentId,ev.title+" · ${group.size} 段",1,hash,null,
            group.sumOf { it.route!!.meters },group.sumOf { it.plan.visible.size },bytes,"isolated",ev.updatedAtMs,
            expected=bookSnapshot(null),relay=group)
        requireNotNull(findBook(row.documentId)).readRelay()
        return row
    }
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
