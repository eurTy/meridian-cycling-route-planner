package cn.meridian.pocket

import btools.router.WayTags
import btools.router.OsmNodeNamed
import btools.router.RoutingContext
import btools.router.RoutingEngine
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

class Engine(private val root: File) {
    private val executor = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
    private val generationId = AtomicLong()
    private var scheduled: ScheduledFuture<*>? = null
    private var active: RoutingEngine? = null

    @Synchronized fun cancel() {
        generationId.incrementAndGet()
        scheduled?.cancel(false)
        scheduled = null
        active?.terminate()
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
        val engine = RoutingEngine(null, null, File(root,"segments4"),stops,rc)
        engine.quite = true
        synchronized(this) { guard(id); active = engine }
        try {
            engine.doRun(30000)
            guard(id)
            val raw = engine.foundTrack
            if (engine.errorMessage != null || raw == null || raw.nodes.size < 2) {
                throw IllegalStateException("未找到连通道路，请将准星移近可骑道路")
            }
            val nodes = raw.nodes.map { n ->
                Place((n.getILon()-180000000)/1e6,(n.getILat()-90000000)/1e6,
                    n.getSElev().takeUnless { it==Short.MIN_VALUE }?.div(4.0))
            }
            if (via != null && nodes.none { it.distance(via) < 180 }) {
                throw IllegalArgumentException("目标偏离可骑道路，请稍作移动")
            }
            guard(id)
            return roadTrack(nodes,raw.nodes.drop(1).map { WayTags.at(it).orEmpty() },Provider.LOCAL,via)
        } finally {
            synchronized(this) { active = null }
        }
    }
}
