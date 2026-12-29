package cn.meridian.pocket

import java.io.IOException
import java.util.concurrent.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking

internal val noRoutePrefix: (Plan, Track) -> Unit = { _, _ -> }

/** Only attached, verified roads may reach the display or a strategy shortcut. */
internal class RouteAssembler(
    private val initial: Plan,
    private val live: () -> Boolean,
    private val hasLocal: (List<Place>) -> Boolean,
    private val installed: () -> Map<String, Long>,
    private val onLeg: (Int, Int) -> Unit,
    private val onPrefix: (Plan, Track) -> Unit,
    private val repairRanked: Boolean,
    private val budgets: List<LegRequests>,
    private val solveLeg: (Plan, LegRequests) -> ResultLine
) {
    private val visible = initial.pins.indices.filterNot { initial.pins[it].shape }
    private val count = visible.lastIndex
    private val raw = mutableListOf<ResultLine>()
    private val attached = mutableListOf<ResultLine>()
    private val pins = mutableListOf<Pin>()
    private val modes = mutableListOf<Strategy>()

    private fun guard() { if (!live()) throw CancellationException() }

    private fun segment(i: Int) = Plan(
        initial.pins.subList(visible[i], visible[i + 1] + 1).toList(),
        initial.title, initial.modeOf(i), avoid = initial.avoid
    )

    private fun missingRoute(error: MissingSegmentException): Nothing {
        val ready = installed()
        val needed = error.requiredTiles.toMutableSet()
        for (i in 0 until count) {
            guard()
            if (i in initial.directLegs) continue
            val points = segment(i).points
            if (!hasLocal(points)) requiredTiles(points).filterNotTo(needed, ready::containsKey)
        }
        throw MissingSegmentException(needed.toList())
    }

    private fun solve(i: Int, plan: Plan): ResultLine {
        guard()
        if (i in initial.directLegs) {
            val manual = directTrack(plan.points)
            return ResultLine(Choice(plan, manual), ranked = Strategy.entries.associateWith { manual })
        }
        return try {
            solveLeg(plan, budgets[i])
        } catch (e: MissingSegmentException) {
            missingRoute(e)
        }
    }

    private fun anchored(i: Int, previous: Place, mode: Strategy): ResultLine {
        guard()
        val plan = segment(i)
        val stop = plan.pins.first()
        require(previous.distance(stop.point) <= 180.0) { "相邻轨迹存在断点，请移动途经点" }
        val retry = solve(i, plan.copy(mode = mode, pins = listOf(stop.copy(point = previous)) + plan.pins.drop(1)))
        guard()
        fun restore(c: Choice) = c.copy(plan = c.plan.copy(pins = listOf(stop) + c.plan.pins.drop(1)))
        return retry.copy(primary = restore(retry.primary), alternate = retry.alternate?.let(::restore))
    }

    private fun plan(): Plan {
        val uniform = modes.distinct().size == 1
        return initial.copy(
            pins = pins.toList(), mode = if (uniform) modes.first() else initial.mode,
            legModes = if (uniform) null else modes.toList(),
            directLegs = initial.directLegs.filterTo(mutableSetOf()) { it < modes.size },
            cues = if (modes.size == count) initial.cues else emptyList()
        )
    }

    private fun stitch(parts: List<Track>): Track {
        val source = when {
            parts.any { it.source == Provider.AMAP } -> Provider.AMAP
            parts.any { it.source == Provider.ONLINE } -> Provider.ONLINE
            else -> Provider.LOCAL
        }
        return joinTracks(parts, source)
    }

    private fun primary(plan: Plan): Track {
        guard()
        val track = stitch(attached.map { it.primary.line })
        require(track.verifiedStopIndices(plan) != null) { "路线未依次接上途经点，请调整路点" }
        guard()
        return track
    }

    private fun attach(i: Int, result: ResultLine) {
        guard()
        val previous = attached.lastOrNull()?.primary?.line?.nodes?.last()
        val chosen = if (previous == null || i in initial.directLegs ||
            previous.distance(result.primary.line.nodes.first()) <= 2.0) result
        else anchored(i, previous, initial.modeOf(i))
        raw.add(result)
        attached.add(chosen)
        modes.add(initial.modeOf(i))
        pins.addAll(chosen.primary.plan.pins.drop(if (i == 0) 0 else 1))
        if (i + 1 < count && onPrefix !== noRoutePrefix) {
            val prefix = plan()
            onPrefix(prefix, primary(prefix))
            guard()
        }
    }

    // Alternate modes have their own snapped endpoints. Never reuse a repair tied
    // to the primary winner, and never spend a network request on a shortcut.
    private fun ranked(mode: Strategy, final: Plan): Track? {
        val parts = ArrayList<Track>(count)
        for (i in raw.indices) {
            guard()
            val previous = parts.lastOrNull()?.nodes?.last()
            val candidate = raw[i].ranked[mode] ?: return null
            val source = if (previous != null && previous.distance(candidate.nodes.first()) > 2.0) {
                if (!repairRanked || i in initial.directLegs) return null
                anchored(i, previous, mode)
            } else raw[i]
            if (source.primary.plan.pins != attached[i].primary.plan.pins) return null
            parts += source.ranked[mode] ?: return null
        }
        return stitch(parts).takeIf { it.verifiedStopIndices(final) != null }
    }

    private fun optional(block: () -> Track?): Track? = try {
        block()
    } catch (e: Exception) {
        if (e !is IllegalArgumentException && e !is LocalRouteUnavailable && e !is ForbiddenRoad &&
            e !is IOException) throw e
        null
    }

    fun assemble(preferLocal: Boolean, lookAhead: Boolean): ResultLine {
        guard()
        require(count > 0 && visible.first() == 0 && visible.last() == initial.pins.lastIndex) {
            "路线需要明确的起点和终点"
        }
        if (!initial.isMixedStrategy && initial.directLegs.isEmpty()) {
            if (count == 1) return solveLeg(initial, budgets[0])
            val points = initial.points
            val straight = points.zipWithNext { a, b -> a.distance(b) }.sum()
            if (preferLocal && straight <= 20_000.0 && hasLocal(points)) {
                try {
                    return solveLeg(initial, budgets[0])
                } catch (_: LegTooLong) {
                    guard()
                }
            }
        }

        if (!lookAhead || count == 1) {
            for (i in 0 until count) {
                guard()
                onLeg(i + 1, count)
                attach(i, solve(i, segment(i)))
            }
        } else runBlocking {
            // Observe failures in leg order, so an unavailable next leg cannot hide a good prefix.
            fun start(i: Int) = async(Dispatchers.IO) {
                try { Result.success(solve(i, segment(i))) } catch (e: Exception) { Result.failure(e) }
            }
            var pending = start(0)
            for (i in 0 until count) {
                guard()
                onLeg(i + 1, count)
                val next = if (i + 1 < count) start(i + 1) else null
                attach(i, pending.await().getOrThrow())
                if (next != null) pending = next
            }
        }
        val final = plan()
        val best = primary(final)
        val other = if (attached.none { it.alternate != null }) null else optional {
            stitch(attached.map { (it.alternate ?: it.primary).line })
                .takeIf { it.nodes != best.nodes && it.verifiedStopIndices(final) != null }
        }
        val winners = buildMap {
            for (mode in Strategy.entries) {
                guard()
                if (!final.isMixedStrategy && final.mode == mode) {
                    if (repairRanked) put(mode, best)
                    continue
                }
                optional { ranked(mode, final) }?.let { put(mode, it) }
            }
        }
        guard()
        val pending = attached.any { it.needsCompletion }
        val fallback = attached.firstOrNull { it.fallback.isNotEmpty() }?.fallback.orEmpty()
        return ResultLine(Choice(final, best), other?.let { Choice(final, it) }, fallback, winners, pending)
    }
}
