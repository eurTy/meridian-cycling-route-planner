package cn.meridian.pocket

import java.io.InputStream
import java.util.Locale

data class PortableMeta(
    val documentId:String,
    val revision:Int,
    val manifestHash:String,
    val parentManifestSha256:String?,
    val readOnly:String?,
    val merged:List<Place>,
    val regions:Map<String,String>,
    val cues:List<PortableCue>,
    val createdBy:String?=null
)
data class PortableCue(val id:String,val kind:String,val text:String,val point:Place,val slot:Int)

object Portable {
    fun read(input:InputStream):Board=try{
        PortableReader(PortableArchive.open(input)).restore()
    }catch(e:Exception){
        val reason=e.message?.takeIf { e is IllegalArgumentException && it.length<=60 && it.any{ch->ch.code in 0x4e00..0x9fff} }
        throw IllegalArgumentException(reason?:"路线损坏或格式不兼容，已保留当前规划")
    }

    fun bounds(board:Board):String {
        val points=sequenceOf(board.plan.points,board.route?.nodes,board.other?.line?.nodes,board.amap?.line?.nodes,
            board.other?.plan?.points, board.amap?.plan?.points).filterNotNull().flatMap {it.asSequence()}
        var west=180.0;var east=-180.0;var south=90.0;var north=-90.0
        for(p in points){
            west=minOf(west,p.lon);east=maxOf(east,p.lon)
            south=minOf(south,p.lat);north=maxOf(north,p.lat)
        }
        if(west>east)return "尚无路线"
        return String.format(Locale.US,"经度 %.4f 至 %.4f，纬度 %.4f 至 %.4f",west,east,south,north)
    }

    fun write(board:Board):ByteArray {
        val route=requireNotNull(board.route){"请等待路线计算完成"}
        val meta=board.plan.portable
        require(meta?.readOnly==null){"当前路线仅支持查看"}
        val variants=listOfNotNull(Choice(board.plan,route),board.other,board.amap).map { Split(it) }
        val waypoints=variants.first().stops
        require(variants.all{v->v.stops.map{it.point}==waypoints.map{it.point}}){"备选线与当前途经点不一致"}
        val entries=linkedMapOf<String,ByteArray>()
        val cues=mutableListOf<Map<String,Any>>()
        val ids=waypoints.indices.map {"w$it"}
        val legs=(0 until waypoints.lastIndex).map { i->
            val tracks=variants.mapIndexed { slot,v->
                val id="t${i}_$slot"
                entries["tracks/$id.json"]=PortableArchive.bytes(v.track(i,id))
                id
            }
            val selected=variants.first()
            mapOf("id" to "l$i","from" to ids[i],"to" to ids[i+1],"mode" to mode(selected.legMode(i)),
                "via" to selected.via(i),"selected" to tracks.first(),"alternatives" to tracks.drop(1),
                "mergedBreaks" to selected.mergedCuts(i))
        }
        val effectiveCues: List<PortableCue> = if (board.plan.cues.isNotEmpty()) {
            board.plan.cues.map { PortableCue(it.id, it.kind.wireId, it.text, it.point, it.slot) }
        } else {
            meta?.cues.orEmpty()
        }
        for(c in effectiveCues){
            val (slot,idx)=variants.mapIndexed { slot,v->
                val nodes=v.line.nodes
                val idx=nodes.indices.minBy{nodes[it].distance(c.point)}
                Triple(slot,idx,nodes[idx].distance(c.point))
            }.minWith(compareBy<Triple<Int,Int,Double>>{it.third>180}.thenBy{it.first!=c.slot}.thenBy{it.third}).also{
                require(it.third<=180){"修改后无法重新定位路点提示，请保留原路线"}
            }
            val cuts=variants[slot].cuts
            val leg=(0 until cuts.lastIndex).first{idx<=cuts[it+1]}
            cues.add(mapOf("id" to c.id,"kind" to c.kind,"text" to c.text,"track" to "t${leg}_$slot","index" to idx-cuts[leg]))
        }
        val avoidList = board.plan.avoid.map { a ->
            mapOf("id" to a.id, "ll" to a.point.ll(), "radiusM" to a.radiusM)
        }
        val routeJson=mapOf("name" to board.plan.title,"waypoints" to waypoints.mapIndexed {i,p->
            mapOf("id" to ids[i],"ll" to p.point.ll(),"label" to p.label,
                "region" to meta?.regions?.get(p.point.pair()).orEmpty())
        },"legs" to legs,"avoid" to avoidList,"cues" to cues)
        entries["route.json"]=PortableArchive.bytes(routeJson)
        return PortableArchive.pack(meta,entries)
    }

    internal fun mode(s:Strategy)=when(s){
        Strategy.MAIN->"cycle-main"
        Strategy.CLIMB->"cycle-low-climb"
        Strategy.SHORT->"cycle-shortest"
    }
    private fun Place.ll()=listOf(lon,lat)
    private fun source(s:Provider)=when(s){
        Provider.LOCAL->"local-brouter"
        Provider.ONLINE->"online-brouter"
        Provider.AMAP->"amap"
    }
    private class Split(choice:Choice) {
        val plan=choice.plan
        val line=choice.line
        private val pins=plan.pins
        private val merged=plan.portable?.merged.orEmpty().toSet()
        private val places=pins.indices.filter{!pins[it].shape && (it==0 || it==pins.lastIndex || pins[it].point !in merged)}
        val stops=places.map{pins[it]}
        private val visibleIndices=pins.indices.filterNot { pins[it].shape }
        fun legMode(i:Int)=plan.modeOf(visibleIndices.binarySearch(places[i]))
        private val projected=line.pinHits(plan)
        private val snap=projected.mapIndexed { i,h->
            val idx=when(i){
                0->0
                pins.lastIndex->line.nodes.lastIndex
                else->if(h.fraction>.5)h.end else h.end-1
            }
            require(h.error<=180 && (pins[i].shape || line.nodes[idx].distance(pins[i].point)<=180)){"路点偏离轨迹，请重新算路"}
            idx
        }
        val cuts=places.map {snap[it]}
        init {
            require(places.size>=2 && places.first()==0 && places.last()==pins.lastIndex && pins.size<=4096)
            val breaks=pins.indices.filter{!pins[it].shape}.map{snap[it]}
            require(breaks.zipWithNext().all{(a,b)->a<b && line.along[b]-line.along[a] in 1.0..MAX_LEG_METERS}){
                "途经点顺序异常或分段超过 250 km"
            }
        }
        private fun inner(i:Int)=places[i]+1 until places[i+1]
        fun via(i:Int)=inner(i).map {j->
            mapOf("id" to "p$j","role" to if(pins[j].shape)"bend" else "merged-stop","ll" to pins[j].point.ll())
        }
        fun mergedCuts(i:Int)=inner(i).filter{!pins[it].shape}.map{snap[it]-cuts[i]}
        fun track(i:Int,id:String):Map<String,Any> {
            val start=cuts[i]
            val end=cuts[i+1]
            val provider=line.legSources?.getOrNull(visibleIndices.binarySearch(places[i])) ?: line.source
            val structures=arrayOfNulls<String>(end-start)
            for(span in line.spans){
                val lo=maxOf(span.start,start)
                val hi=minOf(span.end,end)
                for(j in lo until hi)structures[j-start]=span.kind
            }
            val parts=mutableListOf<Map<String,Any>>()
            var pos=start
            while(pos<end){
                val unknown=pos+1 in line.unknownEdges
                val kind=structures[pos-start]
                var next=pos+1
                while(next<end && (next+1 in line.unknownEdges)==unknown && structures[next-start]==kind)next++
                val origin=if(kind=="ferry" || kind=="direct")kind else source(provider)
                val legMode=legMode(i)
                val part=mutableMapOf<String,Any>("first" to pos-start,"last" to next-start,"source" to origin,
                    "profile" to if(provider==Provider.AMAP)"amap-bike" else "cycling-"+legMode.script,"gradeUnknown" to unknown)
                if(kind!=null)part["structure"]=kind
                parts.add(part)
                pos=next
            }
            val original=line.originals?.firstOrNull { it.start==start && it.end==end }
            val risks=original?.risks ?: line.risks.filter { it.startIdx<end && it.endIdx>start }
            val positions=original?.nodes ?: line.nodes.subList(start,end+1)
            return mapOf("id" to id,"positions" to positions.map { listOf(it.lon,it.lat,it.height) },
                "parts" to (original?.parts?.map { p -> buildMap<String,Any> {
                    put("first",p.first);put("last",p.last);put("source",p.source)
                    p.profile?.let { put("profile",it) };p.structure?.let { put("structure",it) }
                    p.gradeUnknown?.let { put("gradeUnknown",it) }
                } } ?: parts),"audit" to (original?.audit ?: "partial"),
                "risks" to risks.map { risk -> buildMap<String,Any> {
                    put("kind",risk.kind); put("label",risk.label); put("distanceM",risk.distanceM)
                    if(risk.access=="prohibited" || risk.access=="unverified")put("access",risk.access)
                } },"mode" to mode(legMode(i)),
                "via" to via(i),"mergedBreaks" to mergedCuts(i))
        }
    }
}
