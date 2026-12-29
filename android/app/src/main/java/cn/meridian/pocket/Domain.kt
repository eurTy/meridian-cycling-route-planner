package cn.meridian.pocket

import java.util.Locale
import kotlin.math.*

data class Pin(val point:Place, val shape:Boolean=false, val label:String="")
data class Plan(val pins:List<Pin>, val title:String="我的骑行路线", val mode:Strategy=Strategy.MAIN,
                val portable:PortableMeta?=null, val legModes:List<Strategy>?=null,
                val avoid:List<AvoidPoint> = emptyList(),
                val cues:List<CuePoint> = emptyList(),
                val directLegs:Set<Int> = emptySet(),
                val dismissedRisks:Set<String> = emptySet()) {
    val points get()=pins.map { it.point }
    val visible get()=pins.filterNot { it.shape }
    val legCount get()=(visible.size-1).coerceAtLeast(0)
    fun modeOf(leg:Int):Strategy = legModes?.takeIf { it.size==legCount }?.getOrNull(leg) ?: mode
    val isMixedStrategy get()=legModes!=null && legModes.size==legCount && legModes.distinct().size>1
    fun strategyLabel():String = if(isMixedStrategy) "混合策略" else mode.title
    fun effectiveLegModes():List<Strategy> = (0 until legCount).map(::modeOf)
    fun withLegMode(leg:Int, strategy:Strategy):Plan {
        if(leg !in 0 until legCount) return this
        val next=effectiveLegModes().toMutableList()
        next[leg]=strategy
        return if(next.distinct().size==1) copy(mode=strategy, legModes=null)
        else copy(legModes=next)
    }
    fun reversed():Plan {
        if(pins.size<2) return this
        val revPins=pins.reversed()
        val revModes=if(isMixedStrategy) effectiveLegModes().reversed() else null
        val n=legCount
        val revDirect=directLegs.filter { it in 0 until n }.map { n - 1 - it }.toSet()
        return copy(pins=revPins, legModes=revModes, directLegs=revDirect)
    }
    private fun legAt(track:Track, target:Place):Int {
        val stops=visible.map { it.point }
        val distances=track.verifiedStopIndices(this)?.map { track.along[it] }
            ?: match(track.nodes, stops, track.along).map { it.along }
        val at=match(track.nodes, listOf(target), track.along).first().along
        return (0 until stops.lastIndex).firstOrNull { at <= distances[it+1] } ?: (stops.lastIndex-1)
    }
    fun clearLegBendsAt(track:Track, target:Place):Plan {
        if(visible.size<2) return this
        val leg=legAt(track,target)
        val visIndices=pins.indices.filterNot { pins[it].shape }
        val lo=visIndices[leg]
        val hi=visIndices[leg+1]
        val filtered=pins.filterIndexed { i, p -> i !in (lo+1 until hi) || !p.shape }
        return if(filtered.size==pins.size) this else copy(pins=filtered)
    }
    fun modeAt(track:Track, target:Place):Strategy {
        if(!isMixedStrategy || visible.size<2) return mode
        return modeOf(legAt(track,target))
    }
    fun insertBend(track:Track, target:Place):Plan {
        val hits=track.pinHits(this)
        val at=match(track.nodes,listOf(target),track.along).first().along
        val close=pins.indices.firstOrNull { pins[it].point.distance(target)<10 }
        if(close!=null) return this
        val i=hits.indexOfFirst{it.along>at}.let { if(it<0) pins.lastIndex else it.coerceIn(1,pins.lastIndex) }
        return copy(pins=pins.toMutableList().apply{add(i,Pin(target,true))})
    }
    fun withoutRetraces(track:Track):Plan {
        val indices=pins.indices.filter { pins[it].shape }
        if(indices.isEmpty())return this
        val removed=retracedBends(track.nodes,indices.map { pins[it].point },track.spans).map{indices[it]}.toSet()
        return if(removed.isEmpty()) this else copy(pins=pins.filterIndexed {i,_-> i !in removed })
    }
    fun isBuiltInDemo():Boolean = title.startsWith(demo.title) && (points==demo.points || points==alternate.points || visible.map { it.point }==Demo.points())
    companion object {
        val demo=Plan(Demo.points().map { Pin(it) },"赣江两岸")
        val alternate=demo.copy(pins=demo.pins.toMutableList().apply { add(1,Pin(Demo.detour,true)) })
    }
}
enum class Provider { LOCAL, ONLINE, AMAP }
data class Span(val start:Int,val end:Int,val kind:String)
data class Choice(val plan:Plan,val line:Track)
data class Board(val plan:Plan,val route:Track?=null,val other:Choice?=null,val amap:Choice?=null,
                 val isolated:Boolean=false, val dirty:Boolean=false, val recording:Boolean=false) {
    fun choose(c:Choice):Board {
        val old=route?.let{ Choice(plan,it) }
        return Board(c.plan,c.line,old,if(c.line.source==Provider.AMAP) null else amap,isolated)
    }
}
fun delta(a:Track,b:Track):String {
    val d=String.format(Locale.US,"%+.2f km",(b.meters-a.meters)/1000)
    return if(!a.complete || !b.complete) d else d+String.format(Locale.US," · %+d m",b.ascent-a.ascent)
}
data class Metric(val distanceM:Double,val ascentM:Double?,val mainRoadM:Double=0.0,
    val secondaryRoadM:Double=0.0,val classifiedM:Double=0.0,val continuityM:Double=0.0,
    val roadAdjustmentM:Double=0.0,val elevationSource:String?=null) {
    val weighted get()=distanceM-.10*mainRoadM-.04*secondaryRoadM+roadAdjustmentM
}
fun chooseStrategy(mode:Strategy,base:Metric,candidates:List<Metric>):Int {
    val pool=listOf(base)+candidates
    val eps=1e-6
    val main=mode==Strategy.MAIN
    val distance=base.distanceM
    val limit=minOf(distance*(if(main) .08 else .05),
        (if(main) 8000 else 5000)+max(0.0,distance-100000)*(if(main) .04 else .03),250000-distance)
    val valid=candidates.indices.map{it+1}.filter { pool[it].distanceM>0 && pool[it].distanceM<=250000 }
    if(mode==Strategy.SHORT || distance>250000) return (listOf(0)+valid).minBy {pool[it].distanceM}
    val eligible=valid.filter {
        val r=pool[it]
        r.distanceM-distance<=limit+eps && (!main || r.classifiedM+2>=r.distanceM)
    }
    fun saving(r:Metric):Double? {
        if(base.elevationSource==null || r.elevationSource!=base.elevationSource)return null
        return (base.ascentM ?: return null)-(r.ascentM ?: return null)
    }
    if(main) {
        val known=eligible.filter { saving(pool[it])!=null }
        val ranked=known.ifEmpty { eligible }
        val weight=if(known.isNotEmpty()) 8 else 0
        fun score(r:Metric)=r.weighted-weight*(saving(r) ?: 0.0)
        var best=if(base.classifiedM+2>=distance) 0 else ranked.firstOrNull() ?: 0
        for(i in ranked) {
            val r=pool[i]; val current=pool[best]
            val d=score(r)-score(current)
            val gap=r.distanceM-current.distanceM
            if(d < -eps || abs(d)<=eps && (gap < -eps || abs(gap)<=eps && r.continuityM>current.continuityM)) best=i
        }
        return best
    }
    var best=0
    var benefit=0.0
    for(i in eligible) {
        val r=pool[i]; val current=pool[best]
        val v=20*max((saving(r) ?: continue)-20,0.0)-(r.distanceM-distance)
        if(v>eps && (v>benefit+eps || abs(v-benefit)<=eps && r.distanceM<current.distanceM)){
            best=i; benefit=v
        }
    }
    return best
}

data class Hit(val end:Int,val at:Place,val along:Double,val error:Double,val fraction:Double)
private fun blend(a:Place,b:Place,t:Double)=Place(a.lon+(b.lon-a.lon)*t,a.lat+(b.lat-a.lat)*t,
    if(a.height==null || b.height==null)null else a.height+(b.height-a.height)*t)
fun match(line:List<Place>,pins:List<Place>,knownAlong:DoubleArray?=null):List<Hit>{
    if(line.size<2 || pins.isEmpty())return emptyList()
    val along = knownAlong ?: DoubleArray(line.size).also { d ->
        for(i in 1..line.lastIndex)d[i]=d[i-1]+line[i-1].distance(line[i])
    }
    var segment=1
    var fraction=0.0
    return pins.map { p->
        val scale=cos(Math.toRadians(p.lat))
        var best:Hit?=null
        for(i in segment..line.lastIndex){
            val a=line[i-1];val b=line[i]
            val x=(b.lon-a.lon)*scale;val y=b.lat-a.lat
            val f=(((p.lon-a.lon)*scale*x+(p.lat-a.lat)*y)/max(1e-20,x*x+y*y)).coerceIn(if(i==segment)fraction else 0.0,1.0)
            val pos=blend(a,b,f)
            val error=p.distance(pos)
            if(best==null || error<best.error) best=Hit(i,pos,along[i-1]+(along[i]-along[i-1])*f,error,f)
            if(error<=.1) break
        }
        requireNotNull(best).also {segment=it.end; fraction=it.fraction}
    }
}
fun retracedBends(line:List<Place>,via:List<Place>,spans:List<Span> = emptyList()):List<Int> {
    if(line.size<3||via.isEmpty())return emptyList()
    val hits=match(line,via)
    fun sample(index:Int,dir:Int,distance:Int):Place? {
        var at=index;var remain=distance.toDouble()
        while(at+dir in line.indices) {
            val a=line[at];val b=line[at+dir];val len=a.distance(b)
            if(len>0 && remain<=len)return blend(a,b,remain/len)
            remain-=len;at+=dir
        }
        return null
    }
    fun overlap(tip:Int):Int {
        if(tip<=0 || tip>=line.lastIndex || spans.any{it.kind in setOf("ferry","direct")&&tip in it.start..it.end})return 0
        var shared=0
        for(at in intArrayOf(3,7,12,18,25,36,52,75,105)){
            val a=sample(tip,-1,at)?:break;val b=sample(tip,1,at)?:break
            if(a.distance(b)>min(1.5,at*.16))break
            val z=line[tip].height
            if(a.height!=null&&b.height!=null&&(abs(a.height-b.height)>1.5 ||
                    z!=null && (a.height-z)*(z-b.height)>.25))return 0
            shared=at
        }
        return shared
    }
    val removed=sortedSetOf<Int>()
    hits.forEachIndexed { i,h->
        for(tip in h.end-1..h.end){
            val dist=line[tip].distance(h.at)
            if(dist>5)continue
            val cut=overlap(tip)
            if(cut<18)continue
            val apex=h.along+(if(tip==h.end)dist else -dist)
            removed.add(i)
            hits.forEachIndexed { j,p->if(abs(p.along-apex)<cut-2)removed.add(j) }
            break
        }
    }
    return removed.toList()
}

fun tileName(p:Place):String {
    return requiredTiles(listOf(p)).single()
}

class LocalWindow(val original:Track,val left:Int,val right:Int,val points:List<Place>){
    fun splice(middle:Track,target:Place):Track {
        if(left==0 && right==original.nodes.lastIndex)return Track(middle.nodes,target,middle.unknownEdges,middle.source,middle.spans,middle.roads,middle.verifiedBreaks)
        require(middle.nodes.first().distance(original.nodes[left])<2.0 && middle.nodes.last().distance(original.nodes[right])<2.0) {
            "预览接道偏移，请移动准星"
        }
        val offset=left+middle.nodes.lastIndex-right
        val unknown=original.unknownEdges.filter{it<=left}.toSet()+middle.unknownEdges.map{left+it}+
            original.unknownEdges.filter{it>right}.map{it+offset}
        val cuts = buildList {
            addAll(original.verifiedBreaks.orEmpty().filter { it <= left })
            middle.verifiedBreaks.orEmpty().mapTo(this) { it + left }
            original.verifiedBreaks.orEmpty().filter { it >= right }.mapTo(this) { it + offset }
        }
        val spans = buildList {
            addAll(original.spans.filter { it.end <= left })
            middle.spans.mapTo(this) { it.copy(start = it.start + left, end = it.end + left) }
            original.spans.filter { it.start >= right }.mapTo(this) { it.copy(start = it.start + offset, end = it.end + offset) }
        }
        return Track(original.nodes.take(left)+middle.nodes+original.nodes.drop(right+1),target,unknown,
            source = middle.source, spans = spans, verifiedBreaks = cuts.ifEmpty { null })
    }
    companion object {
        fun forTarget(track:Track,plan:Plan,target:Place):LocalWindow{
            val pos=match(track.nodes,listOf(target),track.along).first().along
            fun exposed(i:Int)=track.spans.any { i in it.start-1..it.end+1 } || track.nodes[i].height==null
            var lo=track.along.indexOfLast{it<=pos-6000}.coerceAtLeast(0)
            var hi=track.along.indexOfFirst{it>=pos+6000}.let{if(it<0)track.nodes.lastIndex else it}
            while(lo>0 && exposed(lo))lo--
            while(hi<track.nodes.lastIndex && exposed(hi))hi++
            // Keep the edited window inside one solved leg, even if missing elevation expands it.
            val cuts = track.verifiedBreaks.orEmpty()
            lo = maxOf(lo, cuts.lastOrNull { track.along[it] < pos } ?: 0)
            hi = minOf(hi, cuts.firstOrNull { track.along[it] >= pos } ?: track.nodes.lastIndex)
            val points = plan.points
            val hits=track.pinHits(plan)
            val inner=points.filterIndexed{i,_ -> i!=0 && i!=plan.pins.lastIndex && (points[i]==target && plan.pins[i].shape ||
                hits[i].along>track.along[lo]+1 && hits[i].along<track.along[hi]-1)}
            return LocalWindow(track,lo,hi,listOf(track.nodes[lo])+inner+track.nodes[hi])
        }
    }
}
