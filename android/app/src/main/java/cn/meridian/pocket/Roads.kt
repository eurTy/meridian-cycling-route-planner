package cn.meridian.pocket

import kotlin.math.max

data class Roads(val main:Double=0.0,val secondary:Double=0.0,val known:Double=0.0,
                 val continuity:Double=0.0,val adjustment:Double=0.0)

fun roadTrack(nodes:List<Place>,raw:List<String>,source:Provider,via:Place?=null):Track {
    require(raw.size==nodes.size-1)
    val edges=raw.map(StructureProfile::edge)
    val unknown=edges.mapIndexedNotNull { i,edge->if(edge?.unknown==true)i+1 else null }.toSet()
    val spans=mutableListOf<Span>()
    val contraflow=mutableSetOf<Int>()
    var main=0.0;var secondary=0.0;var known=0.0;var adjust=0.0
    var run=0.0;var longest=0.0;var prev=""
    val tags=HashMap<String,Map<String,String>>()
    raw.forEachIndexed { i,text->
        val t=tags.getOrPut(text) { text.split(' ').filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') } }
        val h=t["highway"].orEmpty()
        val length=nodes[i].distance(nodes[i+1])
        val ferry=t["route"]=="ferry"
        val kind=if(ferry)"ferry" else edges[i]?.kind
        if(kind!=null) {
            val old=spans.lastOrNull()
            if(old?.end==i && old.kind==kind) spans[spans.lastIndex]=old.copy(end=i+1)
            else spans.add(Span(i,i+1,kind))
        }
        if(t["bicycle"]=="no" || t["motorroad"]=="yes" || h=="motorway" || h=="motorway_link" ||
            t["access"]=="no" && t["bicycle"] !in listOf("yes","designated","permissive"))
            throw IllegalStateException("路段明确禁骑，请另选道路")
        if(ferry || h.isNotEmpty())known+=length
        if(ferry){run=0.0;return@forEachIndexed}
        if(h=="trunk" || h=="primary")main+=length else if(h=="secondary")secondary+=length
        val ref=t["ref"].orEmpty()
        run=if(ref.matches(Regex("G[0-9]{3}"))) length+(if(ref==prev)run else 0.0) else 0.0
        prev=ref;longest=max(longest,run)
        val separated=h=="cycleway" || t["bicycle_road"]=="yes"
        val facility=listOf("cycleway","cycleway:both","cycleway:left","cycleway:right").mapNotNull{t[it]}
        val track=facility.any{it=="track"||it=="opposite_track"}
        val lane=facility.any{it in listOf("lane","opposite_lane","share_busway","shared_lane")}
        val allowed=t[if(t["reversedirection"]=="yes")"bicycle:backward" else "bicycle:forward"]
        val evidence=separated || track || lane || allowed in setOf("yes","designated") ||
                allowed !in setOf("no","use_sidepath") && t["bicycle"] in setOf("yes","designated","permissive")
        val one=t["oneway"] in setOf("yes","true","1","-1")
        if(one && t["reversedirection"]=="yes" && !track && !lane && t["oneway:bicycle"]!="no" && t["bicycle:backward"] !in setOf("yes","designated","permissive")) {
            contraflow.add(i+1)
        }
        val speed=t["maxspeed"]?.toIntOrNull() ?: 0
        val lanes=t["lanes"]?.toIntOrNull() ?: 0
        val trunk=!evidence && h.substringBefore("_link")=="trunk"
        val exposed=trunk && (lanes>=3 || speed>=80 || kind!=null && (one||speed>=60) || kind=="tunnel" && lanes==2)
        val discount=when{
            separated->.22
            h.substringBefore("_link") !in listOf("trunk","primary","secondary","tertiary")->0.0
            track->.10
            lane->.05
            else->0.0
        }
        val surface=t["surface"].orEmpty()
        val penalty=when(surface){
            "unpaved","gravel","ground","dirt","grass","cobblestone","sand","pebblestone","earth","sett","mud","clay","rock","stone" -> 1.0
            "compacted","fine_gravel" -> .30
            else -> 0.0
        }
        val network=trunk && (one||lanes==2) && listOf("lcn","rcn","ncn").any{t["route_bicycle_$it"]=="yes"}
        val roughTrack=h=="track" && surface !in listOf("asphalt","paved","concrete","concrete:plates","concrete:lanes","paving_stones")
        adjust+=length*((if(exposed).45 else if(network)-.02 else 0.0)+(if(roughTrack).45 else 0.0)+penalty-discount)
    }
    val corrected=StructureProfile.correct(nodes,edges)
    val base=Track(corrected,via,unknown,source,spans,Roads(main,secondary,known,longest,adjust))
    val risks=RiskAudit.analyze(base.nodes,base.along,base.spans,base.unknownEdges,contraflow)
    return Track(corrected,via,unknown,source,spans,base.roads,null,risks)
}
