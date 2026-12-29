package cn.meridian.pocket

private val portableId=Regex("[A-Za-z0-9_-]{1,96}")

internal fun assignLibraryIdentity(board:Board,rowId:String):Board {
    val original=board.plan.portable ?: return board
    val id=if(portableId.matches(rowId))rowId else "conflict_"+PortableArchive.sha256(rowId.toByteArray())
    return board.atLibraryRevision(original.copy(documentId=id))
}

internal fun Board.atLibraryRevision(revision:PortableMeta):Board {
    fun attach(plan:Plan):Plan {
        val current=plan.portable ?: revision.copy(cues=emptyList())
        val meta=current.copy(
            documentId=revision.documentId, revision=revision.revision, manifestHash=revision.manifestHash,
            parentManifestSha256=revision.parentManifestSha256, createdBy=revision.createdBy,
            readOnly=current.readOnly ?: revision.readOnly
        )
        return plan.copy(portable=meta)
    }
    return copy(
        plan=attach(plan),
        other=other?.let { it.copy(plan=attach(it.plan)) },
        amap=amap?.let { it.copy(plan=attach(it.plan)) }
    )
}

/** Runs only on the serial storage executor. An edit keeps the document identity of its open session. */
internal class RouteLibraryWriter(private val persist:(Board,ByteArray,Boolean)->Unit) {
    constructor(store:Repository):this({ updated,bytes,isolated ->
        val meta=requireNotNull(updated.plan.portable)
        val row=store.findBook(meta.documentId)
        require(row==null || row.deleted==0 && row.manifestSha256==meta.parentManifestSha256) { "该路线有更新，请先打开最新版本" }
        store.upsertBook(meta.documentId,updated.plan.title,meta.revision,meta.manifestHash,meta.parentManifestSha256,
            requireNotNull(updated.route).meters, updated.plan.visible.size,bytes,if(isolated)"isolated" else "pending",board=updated,
            expected=bookSnapshot(row))
    })

    private var activeSession = -1L
    private var written:PortableMeta?=null

    fun commit(session:Long, draft:Board, isolated:Boolean):Board {
        require(!draft.recording) { "原始轨迹不支持覆盖保存" }
        val original=draft.plan.portable
        val prior=written?.takeIf { activeSession==session && (original==null || it.documentId==original.documentId) }
        val base=if(prior!=null)draft.atLibraryRevision(prior) else draft
        val bytes=Portable.write(base)
        val loaded=PortableArchive.open(bytes.inputStream())
        val meta=PortableMeta(loaded.documentId,loaded.revision,loaded.hash,loaded.parent,null,
            base.plan.portable?.merged.orEmpty(),base.plan.portable?.regions.orEmpty(),
            base.plan.portable?.cues.orEmpty(),loaded.createdBy)
        val updated=base.atLibraryRevision(meta).copy(dirty=false)
        persist(updated,bytes,isolated)
        written=meta
        activeSession=session
        return updated
    }
}

private val internalFile = Regex("""(?i)\.meridian|\.rd5|(?<![a-z])rd5(?![a-z])""")
private val technicalError = Regex("""(?i)WGS-84|GCJ-02|证书|指纹|(?<![a-z])(SHA|IP)(?![a-z])|端口|token|mDNS|HTTP|Exception|failed""")

internal fun publicNotice(text:String):String {
    if (technicalError.containsMatchIn(text)) return "暂时无法完成，请检查连接后重试"
    return internalFile.replace(text, "文件")
        .replace("路书","路线").replace("重算","重新规划").replace("走廊","路段").replace("瓦片","离线数据")
        .replace("MiB","MB",ignoreCase=true).replace("BRouter","路线服务",ignoreCase=true).replace("引擎","服务")
}
