package cn.meridian.pocket

import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.math.max

internal fun chooseAlignedStrategy(mode: Strategy, metrics: List<Metric>): Int {
    require(metrics.isNotEmpty())
    val order = metrics.indices.filter { metrics[it].distanceM > 0 && metrics[it].distanceM <= 250000 }
        .sortedBy { metrics[it].distanceM }
    require(order.isNotEmpty()) { "单段路线超过 250 km" }
    val baseline = order.first()
    val base = metrics[baseline]
    if (mode == Strategy.SHORT) return baseline
    if (mode == Strategy.MAIN) {
        return order[chooseStrategy(mode, base, order.drop(1).map { metrics[it] })]
    }
    val limit = base.distanceM + minOf(base.distanceM * .08,
        8000 + max(0.0, base.distanceM - 100000) * .04, 250000 - base.distanceM)
    val eligible = order.filter { metrics[it].distanceM <= limit + 1e-6 }
    val measured = eligible.filter { metrics[it].ascentM != null && metrics[it].elevationSource == base.elevationSource }
    if (base.elevationSource == null || measured.size < 2) return baseline
    return measured.minBy { metrics[it].ascentM!! }
}

private class Observations(val track: Track) {
    private val gaps by lazy(LazyThreadSafetyMode.NONE) {
        (1..track.nodes.lastIndex).filter { i ->
            i in track.unknownEdges || track.nodes[i - 1].height == null || track.nodes[i].height == null
        }
    }
    private fun sameStop(a: Place, b: Place) =
        a == b || a.height != null && a.height == b.height && a.distance(b) <= 2.0

    private fun shared(other: Observations): Boolean {
        if (gaps.size != other.gaps.size) return false
        return gaps.indices.all { k ->
            val i = gaps[k]
            val j = other.gaps[k]
            track.nodes[i - 1] == other.track.nodes[j - 1] && track.nodes[i] == other.track.nodes[j] &&
                (i in track.unknownEdges) == (j in other.track.unknownEdges)
        }
    }

    private data class Gap(val samples: List<Place>, val flags: List<Boolean>)
    private val missingM by lazy(LazyThreadSafetyMode.NONE) {
        gaps.sumOf { track.along[it] - track.along[it - 1] }
    }
    private val sections by lazy(LazyThreadSafetyMode.NONE) {
        buildList<Pair<Gap, Double>> {
            var index = 0
            while (index < gaps.size) {
                val from = gaps[index] - 1
                var end = gaps[index++]
                while (index < gaps.size && gaps[index] == end + 1 && track.nodes[end].height == null)
                    end = gaps[index++]
                val length = track.along[end] - track.along[from]
                val first = track.nodes[from].height
                val last = track.nodes[end].height
                val rise = if (first != null && last != null) last - first else 0.0
                val key = Gap(track.nodes.subList(from, end + 1), (from+1..end).map { it in track.unknownEdges })
                add(key to max(length * .35, rise))
            }
        }
    }
    private fun allowance(other: Observations): Double {
        if (sections.isEmpty()) return 0.0
        val offsets = other.sections.indices.groupBy { other.sections[it].first }
            .mapValues { ArrayDeque(it.value) }
        var last = -1
        var sum = 0.0
        for ((key, margin) in sections) {
            val list = offsets[key]
            while (!list.isNullOrEmpty() && list.first() <= last) list.removeFirst()
            if (!list.isNullOrEmpty()) last = list.removeFirst() else sum += margin
        }
        return sum
    }

    fun comparable(other: Observations): Boolean {
        val b = other.track
        if (!track.hasElevation || !b.hasElevation || track.source != b.source) return false
        if (!track.partialElevation && !b.partialElevation) return true
        if (track.spans.any { it.kind in forbidden } || b.spans.any { it.kind in forbidden } ||
            !sameStop(track.nodes.first(), b.nodes.first()) || !sameStop(track.nodes.last(), b.nodes.last())) return false
        if (shared(other)) return true
        if (missingM > track.meters * .05 || other.missingM > b.meters * .05) return false
        val saving = track.knownRiseM - b.knownRiseM
        return abs(saving) > (if (saving > 0) other.allowance(this) else allowance(other))
    }

    companion object {
        private val forbidden = setOf("direct", "ferry")
    }
}

internal class MeasuredRoutes(candidates: List<Track>) {
    // An unconfirmed ferry is useful only when every available corridor needs one.
    val lines = candidates.filterNot { it.roads.unknownBoarding }.ifEmpty { candidates }
    private val metrics: List<Metric>
    init {
        val observed = lines.map(::Observations)
        val shortest = observed.minBy { it.track.meters }
        val anchor = if (shortest.track.hasElevation) shortest
            else observed.firstOrNull { it.track.hasElevation && !it.track.partialElevation } ?: shortest
        metrics = observed.map { sample ->
            val t = sample.track
            t.metric().copy(ascentM = t.knownRiseM.takeIf { sample === anchor && t.hasElevation || anchor.comparable(sample) })
        }
    }
    fun select(mode: Strategy): Track = lines[chooseAlignedStrategy(mode, metrics)]
}

internal class LocalCandidateCache(concurrent: Boolean = false) {
    private val workers = if (concurrent) Dispatchers.Default.limitedParallelism(2) else null
    private val order = listOf(Strategy.SHORT, Strategy.MAIN, Strategy.CLIMB)
    private data class Key(val points: List<Place>, val nogos: List<Pair<Place,Double>>, val restricted: Boolean)
    private val entries = LinkedHashMap<Key, Map<Strategy, Track>>(8, .75f, true)
    private val running = mutableMapOf<Pair<Key, Strategy>, FutureTask<Track>>()
    private var maps: Map<String,Long>? = null
    private var gate: Policy? = null
    @Volatile private var generation = 0L
    private var nodes = 0

    class Session(val live: () -> Boolean) {
        fun check() { if (!live()) throw CancellationException() }
    }

    data class Batch(val pool: MeasuredRoutes, val needsCompletion: Boolean, val complete: Boolean)

    @Synchronized fun clear() {
        generation++
        entries.clear()
        running.clear()
        maps = null
        gate = null
        nodes = 0
    }

    // Use one snapshot for all legs and any endpoint repairs. A replaced tile invalidates
    // the session even when the replacement has exactly the same number of bytes.
    fun begin(installed: () -> Map<String,Long>, policy: () -> Policy, live: () -> Boolean): Session {
        val revision = installed()
        val privacy = policy().let { it.copy(zones = it.zones?.toList()) }
        val ticket = synchronized(this) {
            if (revision !== maps || gate != privacy) {
                clear()
                maps = revision
                gate = privacy
            }
            generation
        }
        return Session { live() && ticket == generation && revision === installed() && privacy == policy() }
    }

    private fun remove(key: Key) {
        nodes -= entries.remove(key)?.values?.sumOf { it.nodes.size } ?: 0
    }

    private fun save(key: Key, mode: Strategy, value: Track) {
        if (value.source != Provider.LOCAL || value.nodes.size > 60_000) return
        val set = entries[key].orEmpty() + (mode to value)
        val cost = set.values.sumOf { it.nodes.size }
        if (cost > 60_000) return
        remove(key)
        while (entries.isNotEmpty() && (entries.size >= 24 || nodes + cost > 60_000)) {
            remove(entries.keys.first())
        }
        entries[key] = set
        nodes += cost
    }

    private fun candidate(session: Session, key: Key, mode: Strategy, solve: () -> Track): Track {
        val request = key to mode
        while (true) {
            val task = FutureTask {
                session.check()
                val line = solve()
                synchronized(this) {
                    session.check()
                    save(key, mode, line)
                }
                line
            }
            val flight = synchronized(this) {
                session.check()
                entries[key]?.get(mode)?.let { return it }
                running.getOrPut(request) { task }
            }
            try {
                if (flight === task) flight.run()
                while (true) {
                    session.check()
                    try {
                        return flight.get(100, TimeUnit.MILLISECONDS)
                    } catch (_: TimeoutException) {
                        // Remain cancellable while a different request is solving the same leg.
                    }
                }
            } catch (e: ExecutionException) {
                val cause = e.cause ?: e
                if (flight === task || cause !is CancellationException) throw cause
                synchronized(this) { running.remove(request, flight) }
            } finally {
                if (flight === task) synchronized(this) { running.remove(request, flight) }
            }
        }
    }

    fun routes(session: Session, points: List<Place>, nogos: List<AvoidPoint>, restricted: Boolean,
               requested: Strategy?, solve: LocalSolveWithNogos): Batch {
        val key = Key(points.toList(), nogos.map { it.point to it.radiusM }, restricted)
        val known = synchronized(this) { session.check(); entries[key].orEmpty() }
        val valid = known.toMutableMap()
        val rejected = mutableMapOf<Strategy, Exception>()

        fun fetch(mode: Strategy): Pair<Track?, Exception?> {
            return try {
                candidate(session, key, mode) { solve(mode, points, nogos) } to null
            } catch (e: Exception) {
                if (e !is ForbiddenRoad && e !is LegTooLong && e !is LocalRouteUnavailable) throw e
                null to e
            }
        }
        fun collect(modes: List<Strategy>) {
            if (modes.isEmpty()) return
            val results = if (workers == null) modes.map(::fetch) else runBlocking {
                modes.map { async(workers) { fetch(it) } }.awaitAll()
            }
            session.check()
            results.forEachIndexed { i, (track, error) ->
                if (track != null) valid[modes[i]] = track
                if (error != null) rejected[modes[i]] = error
            }
        }

        if (requested != null && requested !in valid) collect(listOf(requested))
        // An unavailable or unconfirmed first choice needs a legal alternative now.
        val defer = requested != null && valid[requested]?.roads?.unknownBoarding == false && valid.size < order.size
        if (!defer) collect(order.filter { it !in valid && it !in rejected })
        session.check()
        if (rejected.isNotEmpty()) {
            // A partial failure must never leave a "complete" or permanently negative entry.
            synchronized(this) { session.check(); remove(key) }
            val baseline = rejected[Strategy.SHORT]
            if (requested == null && baseline != null && baseline !is ForbiddenRoad) throw baseline
            if (valid.isEmpty()) throw rejected.values.firstOrNull { it is ForbiddenRoad }
                ?: baseline ?: rejected.values.first()
        }
        val lines = ArrayList<Track>(3)
        for (line in order.mapNotNull(valid::get)) {
            if (lines.none { it.nodes == line.nodes && it.unknownEdges == line.unknownEdges && it.roads == line.roads })
                lines += line
        }
        return Batch(MeasuredRoutes(lines), defer, valid.size == order.size)
    }
}
