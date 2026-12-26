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

class Track(val nodes: List<Place>, val via: Place? = null, val unknownEdges: Set<Int> = emptySet(),
            val source:Provider=Provider.LOCAL, val spans:List<Span> = emptyList(), val roads:Roads=Roads(),
            val verifiedBreaks:List<Int>?=null, val risks:List<RouteRisk> = emptyList()) {
    fun metric()=Metric(meters, if(complete && unknownEdges.isEmpty())ascent.toDouble() else null,
        roads.main,roads.secondary,roads.known,roads.continuity,roads.adjustment,source.name)
    val along = DoubleArray(nodes.size)
    val ascent: Int
    val descent: Int
    val meters get() = along.last()
    val km get() = String.format(Locale.US,"%.2f",meters / 1000)
    val complete get() = nodes.all { it.height != null }
    init {
        require(nodes.size >= 2) { "没有连通的路段" }
        require(nodes.all{it.lon in -180.0..180.0 && it.lat in -90.0..90.0 && it.height?.isFinite()!=false}) { "坐标异常" }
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
            val delta = nodes[peak].height!! - nodes[anchor].height!!
            if (delta > 0) up += delta else down -= delta
            anchor = peak
        }
        for (i in 1 until nodes.size) {
            along[i] = along[i - 1] + nodes[i - 1].distance(nodes[i])
        }
        for (i in 0 until nodes.size) {
            val z = nodes[i].height
            if (i == 0 || i in unknownEdges || z == null || nodes[i - 1].height == null) {
                commitPeak()
                direction = 0
                anchor = i; peak = i; low = i; high = i
            } else if (direction == 0) {
                if (z < nodes[low].height!!) low = i
                if (z > nodes[high].height!!) high = i
                if (nodes[high].height!! - nodes[low].height!! > band) {
                    direction = if (i == high) 1 else -1
                    anchor = if (direction == 1) low else high
                    peak = i
                }
            } else {
                val step = direction * (z - nodes[peak].height!!)
                if (step > 0) peak = i
                else if (step < -band) {
                    commitPeak()
                    peak = i
                    direction = -direction
                }
            }
        }
        commitPeak()
        ascent = up.roundToInt()
        descent = down.roundToInt()
        val boundaries = listOf(0)+verifiedBreaks.orEmpty()+nodes.lastIndex
        require(boundaries.zipWithNext().all { (a,b) ->
            b in nodes.indices && b>a && along[b]-along[a] in 1.0..250000.0
        }) { "单次算路需在 1 m 到 250 km 之间" }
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

/** Builds a direct (freehand) track preserving missing elevation strictly as `null`. */
fun directTrack(points: List<Place>): Track {
    require(points.size >= 2) { "手动连线至少需要 2 个点" }
    val clean = points.map { Place(it.lon, it.lat, null) }
    val unknown = (1..clean.lastIndex).toSet()
    val spans = listOf(Span(0, clean.lastIndex, "direct"))
    val tmp = Track(clean, unknownEdges = unknown, source = Provider.LOCAL, spans = spans)
    val risks = RiskAudit.analyze(tmp.nodes, tmp.along, tmp.spans, tmp.unknownEdges)
    return Track(tmp.nodes, unknownEdges = unknown, source = Provider.LOCAL, spans = spans, risks = risks)
}

fun climbChoice(base: Track, candidate: Track): Track {
    val extra = candidate.meters - base.meters
    val budget = minOf(base.meters * .05,5000.0 + max(0.0,base.meters - 100000) * .03,250000 - base.meters)
    return if (base.complete && candidate.complete && base.unknownEdges.isEmpty() && candidate.unknownEdges.isEmpty() && extra <= budget &&
        20 * max(base.ascent - candidate.ascent - 20,0) > extra) candidate else base
}

data class Selection(val route: Track, val other: Track, val mode: Strategy) {
    fun swap() = copy(route=other,other=route)
    fun delta(): String {
        val km = String.format(Locale.US,"%+.2f km",(other.meters-route.meters)/1000)
        return if (!other.complete || !route.complete) km
        else km + "  " + String.format(Locale.US,"%+d m",other.ascent - route.ascent)
    }
}
