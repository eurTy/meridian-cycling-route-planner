package cn.meridian.pocket

import java.util.Locale
import kotlin.math.*

data class Place(val lon: Double, val lat: Double, val height: Double? = null) {
    fun distance(b: Place): Double {
        val h = sin(Math.toRadians(b.lat - lat) / 2).pow(2) +
            cos(Math.toRadians(lat)) * cos(Math.toRadians(b.lat)) * sin(Math.toRadians(b.lon - lon) / 2).pow(2)
        return 12742017.6 * asin(sqrt(h.coerceIn(0.0,1.0)))
    }
}

enum class Strategy(val title: String, val script: String, val param: String?) {
    MAIN("大路优先", "main-road", null), CLIMB("最小爬坡", "distance", "2"), SHORT("最近距离", "distance", "0")
}

object Demo {
    val start = Place(115.8400,28.6540)
    val stop = Place(115.8983,28.6850)
    val finish = Place(115.9240,28.7040)
    val detour = Place(115.8647,28.6960)
    val longRide = listOf(Place(115.9946,29.7110), Place(115.8401,28.6805))
    fun points(target: Place? = null): List<Place> {
        if (target == null) return listOf(start,stop,finish)
        val before = start.distance(target) + target.distance(stop) - start.distance(stop)
        val after = stop.distance(target) + target.distance(finish) - stop.distance(finish)
        return if (before <= after) listOf(start,target,stop,finish) else listOf(start,stop,target,finish)
    }
}

internal const val MAX_LEG_METERS = 250_000.0
internal class LegTooLong : IllegalArgumentException("相邻途经点之间的路线需在 1 m 到 250 km 之间")

class Track(nodes: List<Place>, val via: Place? = null, val unknownEdges: Set<Int> = emptySet(),
            val source:Provider=Provider.LOCAL, val spans:List<Span> = emptyList(), val roads:Roads=Roads(),
            val verifiedBreaks:List<Int>?=null, risks:List<RouteRisk>? = null,
            contraflowEdges:Set<Int> = emptySet(), extraRisks: List<RouteRisk> = emptyList(),
            val originals: List<OriginalLeg>? = null, val legSources:List<Provider>? = null,
            val gapEdges: Set<Int> = emptySet()) {
    val nodes: List<Place>
    @Transient val gradeGaps: Set<Int>
    val risks: List<RouteRisk>
    @Transient val steepCount: Int
    @Transient val profile: ElevationProfile
    @Transient private val climb = DoubleArray(nodes.size)
    @Transient private val observed = DoubleArray(nodes.size)
    val hasElevation get() = observed.last() > 0.0
    val partialElevation get() = hasElevation && (!complete || unknownEdges.isNotEmpty())
    fun riseText(withSign: Boolean = false) = meterLabel(ascent, withSign, "+")
    fun fallText(withSign: Boolean = false) = meterLabel(descent, withSign, "−")
    private fun meterLabel(value: Int, withSign: Boolean, sign: String): String =
        if (!hasElevation) "—" else (if (withSign && value > 0) sign else "") + value + " m"

    fun metric()=Metric(meters, if(complete && unknownEdges.isEmpty())ascent.toDouble() else null,
        roads.main,roads.secondary,roads.known,roads.continuity,roads.adjustment,source.name)
    val along = DoubleArray(nodes.size)
    val ascent: Int
    val descent: Int
    val meters get() = along.last()
    val km get() = String.format(Locale.US,"%.2f",meters / 1000)
    @Transient val knownRiseM: Double
    @Transient val complete: Boolean
    init {
        require(nodes.size >= 2) { "没有连通的路段" }
        require(nodes.all{it.lon in -180.0..180.0 && it.lat in -90.0..90.0}) { "坐标异常" }
        for (i in 1 until nodes.size) {
            along[i] = along[i - 1] + if (i in gapEdges) 0.0 else nodes[i - 1].distance(nodes[i])
        }
        val analysis = ElevationAnalysis(nodes, along, unknownEdges + gapEdges, spans)
        this.nodes = analysis.points
        val points = this.nodes
        complete = points.all { it.height != null }
        gradeGaps = analysis.gradeGaps
        val band = 1.5
        var up = 0.0
        var down = 0.0
        var anchor = 0
        var peak = 0
        var direction = 0
        var low = 0
        var high = 0
        fun commitPeak() {
            if (direction == 0 || peak <= anchor) return
            val delta = points[peak].height!! - points[anchor].height!!
            if (delta > 0) {
                var extreme = points[anchor].height!!
                for (j in anchor + 1..peak) {
                    val z = points[j].height!!
                    if (z > extreme) {
                        climb[j] = z - extreme
                        extreme = z
                    }
                }
                up += delta
            } else down -= delta
            anchor = peak
        }
        for (i in 0 until points.size) {
            val z = points[i].height
            if (i == 0 || i in unknownEdges || z == null || points[i - 1].height == null) {
                commitPeak()
                direction = 0
                anchor = i; peak = i; low = i; high = i
            } else if (direction == 0) {
                if (z < points[low].height!!) low = i
                if (z > points[high].height!!) high = i
                if (points[high].height!! - points[low].height!! > band) {
                    direction = if (i == high) 1 else -1
                    anchor = if (direction == 1) low else high
                    peak = i
                }
            } else {
                val step = direction * (z - points[peak].height!!)
                if (step > 0) peak = i
                else if (step < -band) {
                    commitPeak()
                    peak = i
                    direction = -direction
                }
            }
        }
        commitPeak()
        for (i in 1 until points.size) {
            climb[i] += climb[i - 1]
            val measured = i !in unknownEdges && points[i].height != null && points[i-1].height != null
            observed[i] = observed[i-1] + if (measured) along[i] - along[i-1] else 0.0
        }
        knownRiseM = up
        ascent = up.roundToInt()
        descent = down.roundToInt()
        val boundaries = listOf(0)+verifiedBreaks.orEmpty()+points.lastIndex
        if (!boundaries.zipWithNext().all { (a,b) ->
            b in points.indices && b>a && along[b]-along[a] in 1.0..MAX_LEG_METERS
        }) throw LegTooLong()
        this.risks = risks ?: RiskAudit.analyze(points, along, spans, gradeGaps, contraflowEdges, extraRisks)
        steepCount = this.risks.count { it.kind == "steep" }
        profile = ElevationProfile(points, along, gradeGaps, hasElevation)
    }

    fun ascentBetween(from: Double, to: Double): Int? {
        fun sample(data: DoubleArray, d: Double): Double {
            val s = d.coerceIn(0.0, meters)
            val idx = along.binarySearch(s)
            if (idx >= 0) return data[idx]
            val i = -idx - 1
            val t = (s - along[i-1]) / (along[i] - along[i-1])
            return data[i-1] + (data[i] - data[i-1]) * t
        }
        if (!hasElevation) return null
        if (from >= to) return 0
        if (sample(observed, to) <= sample(observed, from)) return null
        return (sample(climb, to) - sample(climb, from)).roundToInt()
    }

    fun at(f: Double): Place {
        val s = f.coerceIn(0.0,1.0) * meters
        val idx = along.binarySearch(s)
        if (idx >= 0) return nodes[idx]
        val i = (-idx - 1).coerceIn(1, nodes.lastIndex)
        val t = (s - along[i-1]) / (along[i] - along[i-1]).coerceAtLeast(0.001)
        val a = nodes[i-1]; val b = nodes[i]
        return Place(a.lon+(b.lon-a.lon)*t, a.lat+(b.lat-a.lat)*t,
            if(i !in unknownEdges && a.height != null && b.height != null) a.height+(b.height-a.height)*t else null)
    }
}

/** Imported recording splits are not necessarily waypoints the rider can edit. */
internal fun Track.verifiedStopIndices(plan: Plan): List<Int>? {
    val stops = plan.visible
    val cuts = verifiedBreaks.orEmpty()
    if (stops.size != cuts.size + 2 || plan.pins.first().shape || plan.pins.last().shape) return null
    val boundaries = listOf(0) + cuts + nodes.lastIndex
    return boundaries.takeIf { indices ->
        indices.indices.all { i -> nodes[indices[i]].distance(stops[i].point) <= 180.0 }
    }
}

internal fun Track.hasVerifiedLegs(plan: Plan) = meters <= MAX_LEG_METERS || verifiedStopIndices(plan) != null

/** Project bends within their actual leg. A loop can visit the same road or stop several times. */
internal fun Track.pinHits(plan: Plan): List<Hit> {
    val boundaries = verifiedStopIndices(plan) ?: return match(nodes, plan.points, along)
    val pins = plan.pins
    val hits = ArrayList<Hit>(pins.size)
    var stop = 0
    var previousPin = 0
    for (i in pins.indices) {
        if (pins[i].shape) continue
        val at = boundaries[stop]
        if (i > previousPin + 1) {
            val from = boundaries[stop - 1]
            val bends = pins.subList(previousPin + 1, i).map { it.point }
            val onLeg = match(nodes.subList(from, at + 1), bends, along.copyOfRange(from, at + 1))
            onLeg.mapTo(hits) { it.copy(end = it.end + from) }
        }
        hits += Hit(maxOf(at, 1), nodes[at], along[at], nodes[at].distance(pins[i].point), if (at == 0) 0.0 else 1.0)
        previousPin = i
        stop++
    }
    return hits
}

/** Builds a direct (freehand) track preserving missing elevation strictly as `null`. */
fun directTrack(points: List<Place>): Track {
    require(points.size >= 2) { "手动连线至少需要 2 个点" }
    val clean = points.map { Place(it.lon, it.lat, null) }
    val unknown = (1..clean.lastIndex).toSet()
    val spans = listOf(Span(0, clean.lastIndex, "direct"))
    return Track(clean, unknownEdges = unknown, source = Provider.LOCAL, spans = spans)
}

fun climbChoice(base: Track, candidate: Track): Track =
    MeasuredRoutes(listOf(base, candidate)).select(Strategy.CLIMB)

data class Selection(val route: Track, val other: Track, val mode: Strategy) {
    fun swap() = copy(route=other,other=route)
    fun delta(): String {
        val km = String.format(Locale.US,"%+.2f km",(other.meters-route.meters)/1000)
        return if (!other.complete || !route.complete) km
        else km + "  " + String.format(Locale.US,"%+d m",other.ascent - route.ascent)
    }
}

internal fun joinTracks(parts: List<Track>, source: Provider): Track {
    require(parts.isNotEmpty())
    if (parts.size == 1 && parts[0].source == source) return parts[0]
    val nodes = ArrayList<Place>(parts.sumOf { it.nodes.size })
    val gaps = mutableSetOf<Int>()
    val gapEdges = mutableSetOf<Int>()
    val spans = mutableListOf<Span>()
    val cuts = mutableListOf<Int>()
    val extras = mutableListOf<RouteRisk>()
    val originals = mutableListOf<OriginalLeg>()
    val sources = mutableListOf<Provider>()
    var offset = 0.0
    for (part in parts) {
        val gapped = if (nodes.isEmpty()) false else {
            val prev = nodes.last()
            val start = part.nodes.first()
            require(prev.distance(start) <= 2.0) { "相邻轨迹存在断点" }
            prev.lon != start.lon || prev.lat != start.lat
        }
        val shift: Int
        if (nodes.isEmpty()) {
            shift = 0
            nodes.add(part.nodes.first())
        } else if (gapped) {
            val start = part.nodes.first()
            nodes.add(start)
            shift = nodes.lastIndex
            gapEdges.add(shift)
            gaps.add(shift)
            cuts.add(shift)
        } else {
            shift = nodes.lastIndex
            val prev = nodes.last()
            val start = part.nodes.first()
            if (start.height != prev.height) {
                when {
                    prev.height == null -> {
                        nodes[shift] = prev.copy(height = start.height)
                        gaps.add(shift)
                    }
                    start.height == null -> gaps.add(shift + 1)
                    else -> nodes[shift] = prev.copy(height = null)
                }
            }
            cuts.add(shift)
        }
        nodes.addAll(part.nodes.subList(1, part.nodes.size))
        part.verifiedBreaks.orEmpty().mapTo(cuts) { it + shift }
        part.unknownEdges.mapTo(gaps) { it + shift }
        (part.gapEdges as Set<Int>?).orEmpty().mapTo(gapEdges) { it + shift }
        for (span in part.spans) {
            val prev = spans.lastOrNull()
            if (prev != null && prev.kind == span.kind && prev.end == span.start + shift)
                spans[spans.lastIndex] = prev.copy(end = span.end + shift)
            else spans.add(span.copy(start = span.start + shift, end = span.end + shift))
        }
        sources += part.legSources ?: List(part.verifiedBreaks.orEmpty().size+1){part.source}
        part.originals?.mapTo(originals) { it.copy(start = it.start + shift) }
        for (risk in part.risks) {
            if (!risk.imported && risk.kind != "contraflow" && risk.kind != "road-access" &&
                risk.access != "prohibited" && risk.access != "unverified") continue
            extras += risk.copy(id = risk.kind + "_" + extras.size,
                startIdx = risk.startIdx + shift, endIdx = risk.endIdx + shift,
                startDistM = risk.startDistM + offset, endDistM = risk.endDistM + offset)
        }
        offset += if (gapped) part.meters else part.meters + nodes[shift].distance(part.nodes[1]) - part.along[1]
    }
    val roads = Roads(main = parts.sumOf { it.roads.main }, secondary = parts.sumOf { it.roads.secondary },
        known = parts.sumOf { it.roads.known }, continuity = parts.maxOf { it.roads.continuity },
        adjustment = parts.sumOf { it.roads.adjustment }, unknownBoarding = parts.any { it.roads.unknownBoarding })
    return Track(nodes, unknownEdges = gaps, source = source, spans = spans, roads = roads,
        verifiedBreaks = cuts.ifEmpty { null }, extraRisks = extras, originals = originals.ifEmpty { null },
        legSources = sources.takeIf { it.any { provider -> provider!=source } }, gapEdges = gapEdges)
}
