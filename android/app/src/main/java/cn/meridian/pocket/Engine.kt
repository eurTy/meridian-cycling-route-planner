package cn.meridian.pocket

import btools.router.WayTags
import btools.router.endpointTags
import btools.router.OsmNodeNamed
import btools.router.ProfileCache
import btools.router.RoutingContext
import btools.router.RoutingEngine
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

internal class LocalRouteUnavailable(message: String = "未找到连通道路，请将准星移近可骑道路") : IllegalStateException(message)

class Engine(private val root: File, private val event: (String) -> Unit = {}) {
    private companion object {
        init { ProfileCache.setSize(3) }
    }

    private val executor = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
    private val generationId = AtomicLong()
    private var scheduled: ScheduledFuture<*>? = null
    private val active = mutableSetOf<RoutingEngine>()

    @Synchronized fun cancel() {
        generationId.incrementAndGet()
        scheduled?.cancel(false)
        scheduled = null
        active.forEach { it.terminate() }
        active.clear()
    }
    @Synchronized fun close() { cancel(); executor.shutdown() }
    fun valid(id: Long) = id == generationId.get()
    fun guard(id: Long) { if (!valid(id)) throw CancellationException() }
    @Synchronized fun <T> submit(delay: Long = 0, job: (Long) -> T, done: (Long, Result<T>) -> Unit) {
        cancel()
        val id = generationId.get()
        scheduled = executor.schedule({
            if (valid(id)) {
                val result = try { Result.success(job(id)) } catch (e: Exception) { Result.failure<T>(e) }
                if (valid(id)) done(id, result)
            }
        }, delay, TimeUnit.MILLISECONDS)
    }

    fun route(id: Long, mode: Strategy, via: Place? = null, points: List<Place> = Demo.points(via)): Track {
        val best = solve(id,mode,via,points)
        if (mode != Strategy.CLIMB) return best
        return climbChoice(solve(id,Strategy.SHORT,via,points),best)
    }

    fun solve(id: Long, mode: Strategy, via: Place?, points: List<Place>, nogos: List<AvoidPoint> = emptyList()): Track {
        guard(id)
        val start = System.nanoTime()
        val rc = RoutingContext()
        rc.memoryclass = 64
        rc.localFunction = File(root,"profiles2/cycling-${mode.script}.brf").absolutePath
        rc.keyValues = HashMap<String,String>().apply { mode.param?.let { put("roadplan_strategy",it) } }
        if (nogos.isNotEmpty()) {
            val list = ArrayList<OsmNodeNamed>(nogos.size)
            nogos.forEach { n ->
                val r = n.radiusM.coerceIn(20.0, 50000.0).roundToInt()
                val node = OsmNodeNamed().apply {
                    ilon = ((n.point.lon + 180.0) * 1e6).roundToInt()
                    ilat = ((n.point.lat + 90.0) * 1e6).roundToInt()
                    radius = r.toDouble()
                    nogoWeight = Double.NaN
                    isNogo = true
                    name = "nogo$r"
                }
                list.add(node)
            }
            RoutingContext.prepareNogoPoints(list)
            rc.nogopoints = list
        }
        val stops = points.mapIndexed { i, p ->
            OsmNodeNamed().apply {
                ilon = ((p.lon + 180)*1e6).roundToInt()
                ilat = ((p.lat + 90)*1e6).roundToInt()
                name = when(i) { 0 -> "from"; points.lastIndex -> "to"; else -> "via$i" }
            }
        }
        var built: Long? = null
        var solved: Long? = null
        var count = 0
        var result = "init_error"
        try {
            val engine = RoutingEngine(null, null, File(root,"segments4"),stops,rc)
            engine.quite = true
            // The bundled profiles charge at least one cost unit per road metre.
            // For long main-road candidates use ordinary A* plus detailed retracking.
            // Distance and climb depend on the second pass to settle equal-cost ties.
            if (mode == Strategy.MAIN && points.zipWithNext { a, b -> a.distance(b) }.sum() > 20_000) {
                rc.pass1coefficient = 1.0
                rc.pass2coefficient = -1.0
            }
            built = System.nanoTime()
            if (!synchronized(this) { valid(id) && active.add(engine) }) {
                // Cancellation during construction skips doRun, which normally releases the profile.
                ProfileCache.releaseProfile(rc)
                throw CancellationException()
            }
            result = "unavailable"
            try {
                engine.doRun(30000)
            } finally {
                solved = System.nanoTime()
                synchronized(this) { active.remove(engine) }
            }
            guard(id)
            val raw = engine.foundTrack
            count = raw?.nodes?.size ?: 0
            val error = engine.errorMessage
            if (error != null || raw == null || count < 2) {
                if (error?.contains("timeout", ignoreCase = true) == true) result = "timeout"
                if (error?.contains("memory", ignoreCase = true) == true) result = "memory"
                throw when (result) {
                    "timeout" -> LocalRouteUnavailable("本地规划超时，请重试或在长段中增加途经点")
                    "memory" -> LocalRouteUnavailable("本机内存不足，请将长段分开规划")
                    else -> LocalRouteUnavailable()
                }
            }
            result = "rejected"
            val nodes = raw.nodes.map { n ->
                Place((n.getILon()-180000000)/1e6,(n.getILat()-90000000)/1e6,
                    n.getSElev().takeUnless { it==Short.MIN_VALUE }?.div(4.0))
            }
            if (via != null && nodes.none { it.distance(via) < 180 }) {
                throw IllegalArgumentException("目标偏离可骑道路，请稍作移动")
            }
            guard(id)
            val signals = mutableSetOf<Int>()
            val tags = List(nodes.lastIndex) { edge ->
                val end = raw.nodes[edge + 1]
                if (hasTrafficSignal(end.endpointTags())) signals.add(edge)
                WayTags.at(end).orEmpty()
            }
            val line = roadTrack(nodes,tags,Provider.LOCAL,via,signals)
            guard(id)
            result = "ok"
            return line
        } finally {
            val end = System.nanoTime()
            val ctorEnd = built ?: end
            val runEnd = solved ?: ctorEnd
            if (!valid(id)) result = "cancelled"
            event("localSolve id=$id mode=${mode.name} ctorMs=${(ctorEnd - start) / 1_000_000} " +
                "doRunMs=${(runEnd - ctorEnd) / 1_000_000} postMs=${(end - runEnd) / 1_000_000} " +
                "nodes=$count result=$result")
        }
    }
}
