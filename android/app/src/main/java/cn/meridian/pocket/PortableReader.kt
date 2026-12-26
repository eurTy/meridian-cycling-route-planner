package cn.meridian.pocket

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject

internal class PortableReader(private val file:PortableArchive.Loaded) {
    private var reason:String?=null
    private fun protect(issue:String) {if(reason==null)reason=issue}
    private val tracks=linkedMapOf<String,Pair<Track,Int>>()
    private var totalPoints=0

    private fun point(json:JsonElement,three:Boolean=false):Place {
        val a=json.asJsonArray
        require(a.size()==if(three)3 else 2)
        val lon=a[0].number()
        val lat=a[1].number()
        require(lon in -180.0..180.0 && lat in -90.0..90.0)
        val height=if(three && !a[2].isJsonNull)a[2].number().also { require(it in -1000.0..12000.0) } else null
        return Place(lon,lat,height)
    }
    private fun id(obj:JsonObject,ids:MutableSet<String>)=obj["id"].identifier().also{require(ids.add(it)){"路书 ID 重复"}}
    private fun strategy(name:String)=Strategy.entries.find { Portable.mode(it)==name }
        ?:Strategy.MAIN.also{protect("路书使用了未知骑行策略")}
    private fun safety(obj:JsonObject){
        if(obj.keySet().any{it.contains(Regex("^(access|audit.+|blocked.*|banned.*|restrictions?|safety.*|forbidden.*)$",RegexOption.IGNORE_CASE))})
            protect("路书包含当前版本无法核验的通行条件")
    }

    fun restore():Board {
        val r=PortableArchive.json(file.entries.getValue("route.json"))
        val title=r.str("name")
        safety(r)
        val regions=mutableMapOf<String,String>()
        val keys=linkedSetOf<String>()
        val wp=r.list("waypoints").map { item->
            val w=item.asJsonObject
            id(w,keys)
            val p=point(w["ll"])
            val region=w.opt("region")
            if(region.isNotEmpty())regions[p.pair()]=region
            Pin(p,label=w.opt("label"))
        }
        val ids=keys.toList()
        require(wp.size in 2..4096)
        val avoidIds=mutableSetOf<String>()
        val avoidPoints=mutableListOf<AvoidPoint>()
        for(item in r.list("avoid")){
            val a=item.asJsonObject
            val aid=id(a,avoidIds)
            val pt=point(a["ll"])
            val rad=a["radiusM"].number()
            require(rad>0)
            avoidPoints.add(AvoidPoint(id=aid, point=pt, radiusM=rad))
        }
        val legs=r.list("legs")
        require(legs.size()==wp.lastIndex)
        val legIds=mutableSetOf<String>()
        val viaIds=mutableSetOf<String>()
        val merged=linkedSetOf<Place>()
        val parsed=legs.mapIndexed {i,item->
            val leg=item.asJsonObject
            safety(leg)
            id(leg,legIds)
            require(leg.str("from")==ids[i] && leg.str("to")==ids[i+1]){"分段起终点不连续"}
            val refs=listOf(leg["selected"].identifier())+leg.list("alternatives").map{it.identifier()}
            if(refs.size>3)protect("备选数量超过手机端编辑上限")
            val via=leg.list("via")
            via.forEach {id(it.asJsonObject,viaIds)}
            refs.mapIndexed { slot,key->
                require(key !in tracks){"轨迹 ID 引用重复"}
                val bytes=file.entries["tracks/$key.json"]?:throw IllegalArgumentException("未找到分段轨迹")
                val t=PortableArchive.json(bytes)
                require(t.str("id")==key)
                val bends=if(slot>0 && t.has("via"))t.list("via") else via
                val mode=if(slot>0 && t.has("mode"))t.str("mode") else leg.str("mode")
                val cuts=when{
                    slot==0->leg.list("mergedBreaks")
                    t.has("mergedBreaks")->t.list("mergedBreaks")
                    else->null
                }
                val segment=segment(t,wp[i],wp[i+1],bends,cuts,strategy(mode))
                val stops=segment.plan.visible.drop(1).dropLast(1)
                if(slot==0) merged.addAll(stops.map{it.point})
                else if(stops.any{it.point !in merged}) protect("备选合并点需要重新拆分")
                tracks[key]=segment.line to slot
                segment
            }
        }
        require(file.entries.keys.count { it.startsWith("tracks/") }==tracks.size){"路书含未引用的轨迹"}
        val cueIds=mutableSetOf<String>()
        val cues=r.list("cues").map{item->
            val c=item.asJsonObject
            val (line,slot)=tracks.getValue(c.str("track"))
            val index=c["index"].integer()
            require(index in line.nodes.indices)
            PortableCue(id(c,cueIds),c.str("kind"),c.str("text"),line.nodes[index],slot)
        }
        val groups=(0 until minOf(3,parsed.maxOf{it.size})).map {slot->
            combine(parsed.map {choices->choices.getOrElse(slot){choices.first()}},title)
        }
        val cuePoints=cues.map { CuePoint(id=it.id, kind=CueKind.fromWireId(it.kind), text=it.text, point=it.point, slot=it.slot) }
        val meta=PortableMeta(file.documentId,file.revision,file.hash,file.parent,reason,merged.toList(),regions,cues,file.createdBy.ifBlank { null })
        val ready=groups.map {
            val directLegs=it.line.spans.filter { sp->sp.kind=="direct" }.mapNotNull { sp->
                val stops=it.plan.visible.map { pin->pin.point }
                if(stops.size<2) null else {
                    val hits=match(it.line.nodes, stops)
                    val cuts=hits.mapIndexed { idx, h ->
                        when(idx){
                            0 -> 0
                            hits.lastIndex -> it.line.nodes.lastIndex
                            else -> if(h.fraction > 0.5) h.end else h.end - 1
                        }
                    }
                    (0 until stops.lastIndex).firstOrNull { leg->
                        sp.start <= cuts[leg] && sp.end >= cuts[leg+1]
                    }
                }
            }.toSet()
            it.copy(plan=it.plan.copy(portable=meta, avoid=avoidPoints, cues=cuePoints, directLegs=directLegs))
        }
        val main=ready.first()
        val other=ready.drop(1)
        val amap=other.lastOrNull{it.line.source==Provider.AMAP}
        return Board(main.plan,main.line,other.firstOrNull{it!==amap},amap?:other.getOrNull(1),isolated=true)
    }

    private fun segment(t:JsonObject,a:Pin,b:Pin,via:JsonArray,breaks:JsonArray?,mode:Strategy):Choice {
        safety(t)
        val viaIds=mutableSetOf<String>()
        val inner=via.map { item->
            val v=item.asJsonObject
            id(v,viaIds)
            val role=v.str("role")
            if(role!="merged-stop" && role!="bend")protect("包含未知途经点类型")
            Pin(point(v["ll"]),shape=role=="bend")
        }
        val pins=listOf(a)+inner+b
        val positions=t.list("positions")
        totalPoints+=positions.size()
        require(positions.size()>=2 && totalPoints<=150000 && pins.size<=4096 &&
            pins.size.toLong()*positions.size()<=50000000L){"路书路点或轨迹数量超限"}
        val nodes=positions.map {point(it,true)}
        require(nodes.first().distance(a.point)<=180 && nodes.last().distance(b.point)<=180){"轨迹端点与路点不匹配"}
        val hits=match(nodes,pins.map {it.point})
        require(hits.all {it.error<=180} && hits.zipWithNext().all{(x,y)->y.along>=x.along}){"路点偏离轨迹或顺序异常"}
        val stopIndices=inner.indices.filterNot{inner[it].shape}
        val cuts=breaks?.map {it.integer()}?:stopIndices.map {j->
            val h=hits[j+1]
            if(h.fraction>.5) h.end else h.end-1
        }
        require(cuts.size==stopIndices.size && cuts.all {it in 1 until nodes.lastIndex} && cuts.zipWithNext().all{(x,y)->x<y}){"合并分段的切点异常"}
        cuts.forEachIndexed { idx,at->
            val index=stopIndices[idx]
            val h=hits[index+1]
            require(at in h.end-1..h.end && nodes[at].distance(inner[index].point)<=180){"合并切点与原途经点不符"}
        }
        val unknown=mutableSetOf<Int>()
        val spans=mutableListOf<Span>()
        val providers=linkedSetOf<Provider>()
        var cursor=0
        for(item in t.list("parts")){
            val part=item.asJsonObject
            safety(part)
            val start=part["first"].integer()
            val end=part["last"].integer()
            require(start==cursor && end>start && end<nodes.size){"轨迹来源范围不连续"}
            val badGrade=part["gradeUnknown"]
            if(badGrade!=null){
                require(badGrade.isJsonPrimitive && badGrade.asJsonPrimitive.isBoolean)
                if(badGrade.asBoolean)unknown.addAll(start+1..end)
            }
            val origin=part.str("source")
            val kind=when(origin){
                "ferry","direct"->origin
                else->part.opt("structure")
            }
            when(origin){
                "local-brouter"->providers.add(Provider.LOCAL)
                "online-brouter"->providers.add(Provider.ONLINE)
                "amap","amap-bike"->providers.add(Provider.AMAP)
                "ferry","direct"->Unit
                else->protect("路书含未知路网来源")
            }
            if(kind.isNotEmpty()){
                if(kind !in listOf("bridge","tunnel","ferry","direct"))protect("路书包含未知道路结构")
                val old=spans.lastOrNull()
                if(old!=null && old.kind==kind && old.end==start)spans[spans.lastIndex]=old.copy(end=end)
                else spans.add(Span(start,end,kind))
            }
            cursor=end
        }
        require(cursor==nodes.lastIndex){"轨迹来源未覆盖所有道路"}
        if(t.str("audit") !in listOf("unknown","partial","complete"))
            protect("路书包含未知审核信息，请在原端核实")
        val parsedRisks=mutableListOf<RouteRisk>()
        for(riskItem in t.list("risks")){
            val risk=riskItem.asJsonObject
            val access=risk.opt("access")
            val kind=risk.opt("kind")
            if(access=="prohibited" || access=="unverified" || kind !in setOf("contraflow","tunnel","bridge","steep","road-access","direct"))
                protect("路书包含禁行或待核实通行风险，请在原端核实")
            val distM=runCatching { risk["distanceM"].number() }.getOrDefault(0.0)
            val label=risk.opt("label").ifBlank { kind }
            parsedRisks.add(
                RouteRisk(
                    id="imp_${parsedRisks.size}",
                    kind=kind.ifBlank { "road-access" },
                    label=label,
                    startIdx=0,
                    endIdx=nodes.lastIndex,
                    startDistM=0.0,
                    endDistM=distM,
                    midPoint=nodes[nodes.size/2],
                    distanceM=distM,
                    access=access
                )
            )
        }
        if(providers.contains(Provider.AMAP) && (Provider.LOCAL in providers || Provider.ONLINE in providers))
            protect("路书混合了高德与 BRouter 引擎")
        val tmpTrack=Track(nodes,unknownEdges=unknown,source=providers.firstOrNull()?:Provider.LOCAL,
            spans=spans,verifiedBreaks=cuts)
        val analyzed=RiskAudit.analyze(tmpTrack.nodes,tmpTrack.along,tmpTrack.spans,tmpTrack.unknownEdges,extra=parsedRisks.filter { r->
            r.kind=="contraflow" || r.kind=="road-access" || r.access=="prohibited" || r.access=="unverified"
        })
        return Choice(Plan(pins,mode=mode),Track(nodes,unknownEdges=unknown,source=tmpTrack.source,
            spans=spans,verifiedBreaks=cuts,risks=analyzed))
    }

    private fun combine(legs:List<Choice>,title:String):Choice {
        val legModes=legs.map { it.plan.mode }
        val mode=legModes.first()
        val mixedModes=legModes.distinct().size>1
        val providers=legs.map { it.line.source }.distinct()
        if(Provider.AMAP in providers && (Provider.LOCAL in providers || Provider.ONLINE in providers))
            protect("路书混合了高德与 BRouter 引擎")
        val provider=if(Provider.AMAP in providers) Provider.AMAP else providers.first()
        val pins=mutableListOf<Pin>()
        val nodes=mutableListOf<Place>()
        val unknown=mutableSetOf<Int>()
        val spans=mutableListOf<Span>()
        val cuts=mutableListOf<Int>()
        val risks=mutableListOf<RouteRisk>()
        for(leg in legs){
            val t=leg.line
            val shift=nodes.lastIndex.coerceAtLeast(0)
            val distOffset=if(nodes.isEmpty()) 0.0 else nodes.zipWithNext().sumOf { (a,b) -> a.distance(b) }
            if(nodes.isNotEmpty()){
                val prev=nodes.last()
                val start=t.nodes.first()
                require(prev.distance(start)<=2.0){"相邻轨迹存在断点"}
                if(start.height!=prev.height)nodes[shift]=prev.copy(height=null)
                cuts.add(shift)
            }
            val skip=if(nodes.isEmpty())0 else 1
            pins.addAll(leg.plan.pins.drop(skip))
            nodes.addAll(t.nodes.drop(skip))
            t.verifiedBreaks.orEmpty().mapTo(cuts){it+shift}
            t.unknownEdges.mapTo(unknown){it+shift}
            t.spans.mapTo(spans){it.copy(start=it.start+shift,end=it.end+shift)}
            t.risks.mapTo(risks){r->
                r.copy(
                    id="${r.kind}_${risks.size}",
                    startIdx=r.startIdx+shift,
                    endIdx=r.endIdx+shift,
                    startDistM=r.startDistM+distOffset,
                    endDistM=r.endDistM+distOffset
                )
            }
        }
        require(pins.size<=4096)
        return Choice(Plan(pins,title,mode,legModes=if(mixedModes) legModes else null),
            Track(nodes,unknownEdges=unknown,source=provider,spans=spans,verifiedBreaks=cuts,risks=risks))
    }
}
