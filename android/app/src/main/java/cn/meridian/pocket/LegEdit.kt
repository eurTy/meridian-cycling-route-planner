package cn.meridian.pocket

// Preserve v1 values before elevation analysis, including the independent heights at a joint.
data class OriginalPart(val first:Int, val last:Int, val source:String, val profile:String?,
                        val structure:String?, val gradeUnknown:Boolean?)
data class OriginalLeg(val start:Int, val nodes:List<Place>, val parts:List<OriginalPart>,
                       val audit:String, val risks:List<RouteRisk>) {
    val end get() = start + nodes.lastIndex
    fun slice(lo:Int, hi:Int):OriginalLeg {
        val offset=lo-start
        return copy(start=0, nodes=nodes.subList(offset,hi-start+1), parts=parts.mapNotNull {
            val first=maxOf(0,it.first-offset)
            val last=minOf(hi-lo,it.last-offset)
            if(first<last)it.copy(first=first,last=last) else null
        })
    }
}

internal val Board.editBlock:String? get() = when {
    recording -> "这是原始轨迹，仅支持查看和导出"
    plan.portable?.readOnly!=null -> plan.portable.readOnly
    route?.hasVerifiedLegs(plan)==false -> "无法核对途经点与轨迹的顺序"
    else -> null
}

internal val Board.navigationBlock:String? get() = when {
    route?.risks?.any { it.access=="prohibited" }==true -> "路线含禁行路段，请改道后再发送至码表"
    route?.risks?.any { it.access=="unverified" }==true -> "请在电脑端核实通行条件后再发送至码表"
    plan.portable?.readOnly?.contains("通行")==true -> plan.portable.readOnly
    else -> null
}

internal fun Track.section(lo:Int, hi:Int):Track {
    val originals=originals.orEmpty().filter { it.start<hi && it.end>lo }.map {
        val from=maxOf(it.start,lo)
        it.slice(from,minOf(it.end,hi)).copy(start=from-lo)
    }
    val startLeg=verifiedBreaks.orEmpty().count { it<=lo }
    val sources=legSources?.subList(startLeg,verifiedBreaks.orEmpty().count { it<hi }+1)
    val src=when(originals.firstOrNull()?.parts?.firstOrNull()?.source){
        "amap","amap-bike" -> Provider.AMAP
        "online-brouter" -> Provider.ONLINE
        "local-brouter" -> Provider.LOCAL
        else -> sources?.firstOrNull() ?: source
    }
    val clips=spans.filter { it.start<hi && it.end>lo }.map {
        it.copy(start=maxOf(it.start,lo)-lo,end=minOf(it.end,hi)-lo)
    }
    val extra=risks.filter { it.startIdx<hi && it.endIdx>lo }.map {
        val start=maxOf(it.startIdx,lo)
        val end=minOf(it.endIdx,hi)
        it.copy(startIdx=start-lo,endIdx=end-lo,startDistM=along[start]-along[lo],
            endDistM=along[end]-along[lo],midPoint=nodes[(start+end)/2])
    }
    return Track(nodes.subList(lo,hi+1), source=src, spans=clips,
        verifiedBreaks=verifiedBreaks?.filter { it>lo && it<hi }?.map { it-lo },
        unknownEdges=unknownEdges.filter { it>lo && it<=hi }.mapTo(mutableSetOf()) { it-lo },
        risks=extra, originals=originals.ifEmpty { null },legSources=sources)
}

private fun Plan.legs():List<List<Pin>> = pins.indices.filterNot { pins[it].shape }
    .zipWithNext { i,j -> pins.subList(i,j+1) }

/** Match both ends in order so repeated visits to the same point never exchange road geometry. */
internal fun Board.editLegs(target:Plan, solve:(Plan)->Track):ResultLine {
    val line=requireNotNull(route)
    val cuts=requireNotNull(line.verifiedStopIndices(plan) ?: splitStops()) { "无法核对分段，已保留原路线" }
    val old=plan.legs()
    val next=target.legs()
    val reuse=mutableMapOf<Int,Int>()
    var left=0
    while(left<minOf(old.size,next.size) && old[left]==next[left]){
        reuse[left]=left
        left++
    }
    var right=old.lastIndex
    var j=next.lastIndex
    while(right>=left && j>=left && old[right]==next[j]){
        reuse[j--]=right--
    }
    val retained=reuse.values.toSet()
    val direct=mutableSetOf<Int>()
    for(i in old.indices){
        if(i in retained)continue
        require(line.spans.none { it.start<cuts[i+1] && it.end>cuts[i] && it.kind in setOf("direct","ferry") }) {
            "请保留手动连线和渡轮的边界，在相邻骑行段修改"
        }
    }
    val modes=next.indices.map { i ->
        val original=reuse[i]
        if(original!=null && original in plan.directLegs)direct.add(i)
        if(i>=old.size && i in target.directLegs && left==old.size)direct.add(i)
        if(original!=null)plan.modeOf(original) else target.modeOf(i)
    }
    val edited=target.copy(mode=modes.first(),legModes=modes.takeIf { it.distinct().size>1 },directLegs=direct,
        portable=target.portable?.let { meta ->
            // Unmerge only stops adjacent to a replaced leg, so each new audit has its own scope.
            meta.copy(merged=next.indices.filter { it>0 && it in reuse && it-1 in reuse &&
                reuse.getValue(it)==reuse.getValue(it-1)+1 }.map { next[it].first().point }.filter { it in meta.merged })
        })
    val segments=ArrayList<Track>()
    val warnings=line.risks.filter { risk ->
        (risk.access=="unverified" || risk.access=="prohibited" || risk.kind=="road-access" || risk.kind=="contraflow") &&
            (left..right).any { risk.startIdx<cuts[it+1] && risk.endIdx>cuts[it] }
    }
    for(i in next.indices){
        val original=reuse[i]
        if(original!=null){
            if(i>0 && next[i].first().point in edited.portable?.merged.orEmpty())continue
            var last=i
            while(last<next.lastIndex && next[last].last().point in edited.portable?.merged.orEmpty())last++
            segments+=line.section(cuts[original],cuts[original+1+last-i])
            continue
        }
        val pins=next[i].toMutableList()
        val start=segments.lastOrNull()?.nodes?.last()
        val end=reuse[i+1]?.let { line.nodes[cuts[it]] }
        if(start!=null)pins[0]=pins.first().copy(point=start)
        if(end!=null)pins[pins.lastIndex]=pins.last().copy(point=end)
        val leg=Plan(pins,target.title,modes[i],avoid=target.avoid)
        val result=if(i in direct)directTrack(leg.points) else solve(leg)
        val nodes=result.nodes.toMutableList()
        fun anchor(index:Int, point:Place?) {
            if(point==null)return
            require(nodes[index].distance(point)<=2.0) { "改道未接上原路线，请移动路点" }
            nodes[index]=point
        }
        anchor(0,start)
        anchor(nodes.lastIndex,end)
        val extra=warnings.map { it.copy(startIdx=0,endIdx=nodes.lastIndex,startDistM=0.0,
            endDistM=result.meters,midPoint=nodes[nodes.size/2],imported=true) }
        segments+=Track(nodes,unknownEdges=result.unknownEdges,spans=result.spans,source=result.source,
            roads=result.roads,risks=result.risks+extra)
    }
    val combined=joinTracks(segments,segments.first().source)
    require(combined.verifiedStopIndices(edited)!=null && combined.pinHits(edited).all { it.error<=180 }) {
        "改道未依次经过路点"
    }
    return ResultLine(Choice(edited,combined))
}
