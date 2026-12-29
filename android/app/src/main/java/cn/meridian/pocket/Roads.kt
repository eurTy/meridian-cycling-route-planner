package cn.meridian.pocket

import kotlin.math.max

data class Roads(val main:Double=0.0,val secondary:Double=0.0,val known:Double=0.0,
                 val continuity:Double=0.0,val adjustment:Double=0.0,val unknownBoarding:Boolean=false)

internal class ForbiddenRoad : IllegalStateException("路段明确禁骑，请另选道路")

private val tagEntry = Regex("""(?:^|\s)([\w:]+)=(.*?)(?=\s+[\w:]+=|$)""")
private val nationalNumber = Regex("""\bG[0-9]{3}\b""")
private val deniedAccess = setOf("no", "private", "permit", "customers", "delivery", "use_sidepath",
    "use_cycleway", "dismount", "agricultural", "forestry", "military", "psv", "hov", "emergency")
private val bikePermission = setOf("yes", "designated", "permissive", "official")
private val facilities = listOf("cycleway", "cycleway:both", "cycleway:left", "cycleway:right")

private data class RoadInfo(
    val highway: String,
    val ferry: Boolean,
    val unknownBoarding: Boolean = false,
    val contraflow: Boolean = false,
    val unverified: Boolean = false,
    val refs: Set<String> = emptySet(),
    val adjustment: Double = 0.0
)

private fun roadInfo(text: String): RoadInfo {
    val t = tagEntry.findAll(text).associate { it.groupValues[1] to it.groupValues[2].trim() }
    val h = t["highway"].orEmpty()
    val ferry = t["route"] == "ferry"
    val reverse = t["reversedirection"] == "yes"
    val direction = if (reverse) "backward" else "forward"
    if (h == "motorway" || h == "motorway_link" || h == "steps" || t["foot"] == "only" ||
        t["motorroad"] in setOf("yes","true","1") || ferry && t["bicycle"] == "no") throw ForbiddenRoad()

    // Direction overrides the general tag within each class. Explicit cycling
    // permission takes precedence over general vehicle and property restrictions.
    val keys = listOf("bicycle:$direction", "bicycle", "vehicle:$direction", "vehicle", "access:$direction", "access")
    val key = keys.firstOrNull { !t[it].isNullOrBlank() }
    val value = key?.let { t[it] }
    val forBikes = key?.startsWith("bicycle") == true
    val bikeAllowed = forBikes && value in bikePermission
    val dismount = ferry && forBikes && value == "dismount"
    if (value in deniedAccess && !dismount) throw ForbiddenRoad()
    if (dismount && (t["access:$direction"] ?: t["access"]) in deniedAccess) throw ForbiddenRoad()
    val conditional = keys.takeWhile { it != key }.any { t.containsKey("$it:conditional") } ||
        key != null && t.containsKey("$key:conditional")
    if (ferry) return RoadInfo(h, true, unknownBoarding = conditional || !(bikeAllowed || dismount))

    val cycleOneWay = t["oneway:bicycle"]
    val opposite = facilities.any { t[it] in setOf("opposite", "opposite_lane", "opposite_track") }
    val contraflow = when {
        cycleOneWay == null && opposite -> false
        else -> when (cycleOneWay ?: t["oneway"]) {
            "-1", "reverse" -> !reverse
            "yes", "true", "1" -> reverse
            null -> reverse && t["junction"] in setOf("roundabout", "circular")
            else -> false
        }
    }
    if (contraflow || conditional) return RoadInfo(h, false, contraflow = contraflow, unverified = true)

    val refs = nationalNumber.findAll(t["ref"].orEmpty().uppercase()).map { it.value }.toSet()
    val separated = h == "cycleway" || t["bicycle_road"] == "yes"
    val facility = facilities.mapNotNull { t[it] }
    val track = facility.any { it == "track" || it == "opposite_track" }
    val lane = facility.any { it in setOf("lane","opposite_lane","share_busway","shared_lane") }
    val one = t["oneway"] in setOf("yes","true","1","-1")
    val speed = t["maxspeed"]?.toDoubleOrNull() ?: 0.0
    val lanes = t["lanes"]?.toDoubleOrNull() ?: 0.0
    val roadClass = h.removeSuffix("_link")
    val trunk = roadClass == "trunk" && !(separated || track || lane || bikeAllowed)
    val tunnel = t["tunnel"] == "yes"
    val structure = tunnel || t["bridge"] in setOf("yes", "movable")
    val exposed = trunk && (lanes >= 3 || speed >= 80 || structure && (one || speed >= 60) || tunnel && lanes == 2.0)
    val network = trunk && (one || lanes == 2.0) && listOf("lcn","rcn","ncn").any { t["route_bicycle_$it"] == "yes" }
    val discount = when {
        separated -> .22
        roadClass !in setOf("trunk","primary","secondary","tertiary") -> 0.0
        track -> .10
        lane -> .05
        else -> 0.0
    }
    val surface = t["surface"].orEmpty()
    val penalty = when (surface) {
        "unpaved","gravel","ground","dirt","grass","cobblestone","sand","pebblestone","earth","sett","mud","clay","rock","stone" -> 1.0
        "compacted","fine_gravel" -> .30
        else -> 0.0
    }
    val roughTrack = h == "track" && surface !in setOf("asphalt","paved","concrete","concrete:plates","concrete:lanes","paving_stones")
    // Fallback for external route responses without explicit cycle access.
    val unsignedWalkway = (h == "footway" || h == "pedestrian") && !bikeAllowed
    val adjustment = (if (exposed) .45 else if (network) -.02 else 0.0) +
        (if (roughTrack || unsignedWalkway) .45 else 0.0) + penalty - discount
    return RoadInfo(roadClass, false, refs = refs, adjustment = adjustment)
}

private val trafficSignal = Regex("""(?:^|\s)highway=traffic_signals(?:\s|$)""")
internal fun hasTrafficSignal(tags:String?) = !tags.isNullOrEmpty() && trafficSignal.containsMatchIn(tags)

fun roadTrack(nodes:List<Place>,raw:List<String>,source:Provider,via:Place?=null,
              signalEdges:Set<Int> = emptySet()):Track {
    require(raw.size==nodes.size-1)
    val edges=raw.map(StructureProfile::edge)
    val unknown=edges.mapIndexedNotNull { i,edge->if(edge?.unknown==true)i+1 else null }.toSet()
    val spans=mutableListOf<Span>()
    val contraflow=mutableSetOf<Int>()
    var main=0.0;var secondary=0.0;var known=0.0;var adjust=0.0
    var longest = 0.0
    var runs = emptyMap<String, Double>()
    var unknownBoarding = false
    val tags = HashMap<String, RoadInfo>()
    raw.forEachIndexed { i,text->
        val info = tags.getOrPut(text) { roadInfo(text) }
        val length=nodes[i].distance(nodes[i+1])
        val kind=if(info.ferry)"ferry" else edges[i]?.kind
        if(kind!=null) {
            val old=spans.lastOrNull()
            if(old?.end==i && old.kind==kind) spans[spans.lastIndex]=old.copy(end=i+1)
            else spans.add(Span(i,i+1,kind))
        }
        if (info.contraflow) contraflow.add(i + 1)
        if (info.unknownBoarding) unknownBoarding = true
        if (info.unverified || info.ferry || info.highway.isEmpty()) {
            if (info.ferry) known += length
            runs = emptyMap()
            return@forEachIndexed
        }
        known += length
        when (info.highway) {
            "trunk", "primary" -> main += length
            "secondary" -> secondary += length
        }
        runs = if (info.refs.isEmpty()) emptyMap() else info.refs.associateWith { ref ->
            val metres = (runs[ref] ?: 0.0) + length
            longest = max(longest, metres)
            metres
        }
        adjust += length * info.adjustment
        // Desktop main-road scoring only. Never add waiting distance to the actual geometry.
        if (!info.contraflow && i in signalEdges) adjust += 55.0
    }
    val corrected=StructureProfile.correct(nodes,edges)
    return Track(corrected,via,unknown,source,spans,Roads(main,secondary,known,longest,adjust,unknownBoarding),
        contraflowEdges = contraflow)
}
