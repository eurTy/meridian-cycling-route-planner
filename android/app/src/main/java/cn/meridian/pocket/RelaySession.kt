package cn.meridian.pocket

import java.util.Locale

internal fun Board.splitStops():List<Int>? {
    val line=route ?: return null
    if(recording || plan.legCount<2)return null
    line.verifiedStopIndices(plan)?.let { return it }
    val hits=line.pinHits(plan)
    val indices=plan.pins.indices.filterNot { plan.pins[it].shape }.map {
        val hit=hits[it]
        when(it){
            0 -> 0
            plan.pins.lastIndex -> line.nodes.lastIndex
            else -> if(hit.fraction>.5)hit.end else hit.end-1
        }
    }
    return indices.takeIf { cuts -> cuts.zipWithNext().all { (lo,hi) ->
        hi>lo && line.along[hi]-line.along[lo]>=1.0
    } && cuts.indices.all { line.nodes[cuts[it]].distance(plan.visible[it].point)<=180 } }
}

/** Temporary navigation copies never acquire a portable identity or enter the library. */
internal fun Board.relayParts(stops:List<Int>, selected:Set<Int>):List<Board> {
    val line=requireNotNull(route)
    val boundaries=listOf(0)+selected.sorted()+stops.lastIndex
    val visible=plan.visible
    val cues=plan.cues.groupBy { cue ->
        val at=line.nodes.indices.minBy { line.nodes[it].distance(cue.point) }
        boundaries.drop(1).indexOfFirst { at<=stops[it] }
    }
    return boundaries.zipWithNext().mapIndexed { i,(from,to) ->
        val pins=visible.subList(from,to+1)
        Board(Plan(pins,plan.title,cues=cues[i].orEmpty()),line.section(stops[from],stops[to]),isolated=true)
    }
}

data class RelaySession(
    val parts:List<Board>,
    val serialBase:Long=(System.currentTimeMillis() % 4_000_000_000L)+1,
    val attempted:Set<Int> = emptySet(),
    val last:ExportRequest?=null,
    val awaitingReturn:Boolean=false
) {
    val next get()=parts.indices.firstOrNull { it !in attempted } ?: parts.size
    fun actionLabel(index: Int): String {
        val action = when {
            index in attempted -> "重新发送"
            index == next -> "发送下一段"
            else -> "发送所选段"
        }
        return "$action (${index + 1}/${parts.size})"
    }
    private fun number(index:Int)=String.format(Locale.US,"%02d",index+1)
    fun fileName(index:Int,ext:String)="${number(index)}_${number(parts.lastIndex)}_Meridian_${serialBase}.$ext"
    fun courseName(index:Int)="${number(index)}/${number(parts.lastIndex)} "+parts[index].plan.title
    fun launched(request:ExportRequest)=copy(attempted=attempted+request.part,last=request,awaitingReturn=true)
    fun returned()=if(awaitingReturn)copy(awaitingReturn=false) else this
}
