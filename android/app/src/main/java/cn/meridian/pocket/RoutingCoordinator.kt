package cn.meridian.pocket

import java.io.IOException
import java.util.concurrent.CancellationException

typealias LocalSolve = (Strategy, List<Place>) -> Track
typealias LocalSolveWithNogos = (Strategy, List<Place>, List<AvoidPoint>) -> Track

data class ResultLine(
    val primary: Choice,
    val alternate: Choice? = null,
    val fallback: String = "",
    val ranked: Map<Strategy, Track> = emptyMap(),
    val needsCompletion: Boolean = false
) {
    // One session only. Never persisted in a route, draft or strategy cache.
    internal var finishOnline: ((() -> Boolean) -> ResultLine?)? = null
}

class RoutingCoordinator(
    web: Sender, script: (Strategy) -> String,
    private val hasLocal: (List<Place>) -> Boolean, private val policy: () -> Policy,
    connected: () -> Boolean, now: () -> Long = System::currentTimeMillis,
    private val installed: () -> Map<String, Long> = { emptyMap() },
    private val preferLocal: Boolean = true,
    private val concurrentRoutes: Boolean = false,
    private val overlapOnline: Boolean = false,
    profileIds: ProfileIds? = null
) {
    private val localCandidates = LocalCandidateCache(concurrentRoutes)
    private val client = OnlineRoutingClient(web, script, hasLocal, policy, connected, now, preferLocal, profileIds)

    fun clearLocalCache() {
        localCandidates.clear()
        client.clear()
    }

    fun online(points: List<Place>) = client.online(points)
    fun prewarm(points: List<Place>, live: () -> Boolean) = client.prewarm(points, live)

    private fun missing(points:List<Place>):Nothing {
        val required=requiredTiles(points)
        val ready=installed()
        throw MissingSegmentException(required.filterNot(ready::containsKey).ifEmpty { required })
    }

    fun route(initial: Plan, local: LocalSolve, live: () -> Boolean): ResultLine =
        routeWithNogos(initial, { mode, points, _ -> local(mode, points) }, live = live)

    fun routeWithNogos(
        initial: Plan, local: LocalSolveWithNogos, onLeg: (Int, Int) -> Unit = { _, _ -> },
        onlyRequested: Boolean = false, onPrefix: (Plan, Track) -> Unit = noRoutePrefix,
        live: () -> Boolean
    ): ResultLine = assemble(initial, local, onLeg, onlyRequested, onPrefix, live, completion = false)

    /** Fill missing local profiles without touching the online routing or preview pipelines. */
    fun completeLocally(initial: Plan, local: LocalSolveWithNogos, live: () -> Boolean): ResultLine? {
        return try {
            val full = assemble(initial, local, { _, _ -> }, false, noRoutePrefix, live, completion = true)
            full.takeIf { it.primary.line.source == Provider.LOCAL && it.primary.plan.pins == initial.pins }
        } catch (e: Exception) {
            if (e !is IOException && e !is IllegalArgumentException && e !is LocalRouteUnavailable &&
                e !is ForbiddenRoad) throw e
            null
        }
    }

    private fun assemble(
        initial: Plan, local: LocalSolveWithNogos, onLeg: (Int, Int) -> Unit, onlyRequested: Boolean,
        onPrefix: (Plan, Track) -> Unit, live: () -> Boolean, completion: Boolean
    ): ResultLine {
        require(initial.pins.size >= 2)
        if (!live()) throw CancellationException()
        val session = localCandidates.begin(installed, policy, live)
        val points = initial.points
        val active = if (completion) session.live else live
        val budgets = List(initial.legCount) { LegRequests() }
        val assembler = RouteAssembler(initial, active, hasLocal, installed, onLeg, onPrefix, completion, budgets) { plan, budget ->
            routeLeg(plan, local, active, session, budget, points, onlyRequested, completion)
        }
        // Background completion never competes with the next leg for a solver.
        val lookAhead = !completion && (concurrentRoutes || overlapOnline && !hasLocal(points) && online(points))
        val result = assembler.assemble(preferLocal || completion, lookAhead)
        if (completion || result.primary.line.source == Provider.LOCAL) session.check()
        if (result.needsCompletion && result.primary.line.source == Provider.ONLINE) {
            // Mixed local/remote or repaired legs must not disclose any previously local point.
            if (budgets.any { it.approved == null } || initial.pins != result.primary.plan.pins)
                return result.copy(needsCompletion = false)
            result.finishOnline = { valid -> completeOnline(initial, budgets, valid) }
        }
        return result
    }

    private fun completeOnline(initial: Plan, budgets: List<LegRequests>, live: () -> Boolean): ResultLine? {
        val gate = { live() && online(initial.points) && policy() == budgets.first().approved?.policy }
        if (!gate()) return null
        val assembler = RouteAssembler(initial, gate, hasLocal, installed, { _, _ -> }, noRoutePrefix, true, budgets) { leg, budget ->
            val permit = { gate() && online(leg.points) }
            val full = client.route(leg, false, budget, permit, compare = true) {}
                ?: throw LocalRouteUnavailable()
            if (!permit() || !online(full.primary.line.nodes) || leg.withoutRetraces(full.primary.line) != leg)
                throw LocalRouteUnavailable()
            full.copy(ranked = full.ranked.filterValues { online(it.nodes) && leg.withoutRetraces(it) == leg })
        }
        return try {
            assembler.assemble(preferLocal = false, lookAhead = false).takeIf { gate() }
        } catch (e: Exception) {
            if (e !is IOException && e !is IllegalArgumentException && e !is LocalRouteUnavailable && e !is ForbiddenRoad) throw e
            null
        }
    }

    private fun solveLocal(
        plan: Plan, local: LocalSolveWithNogos, session: LocalCandidateCache.Session,
        restricted: Boolean, onlyRequested: Boolean, completion: Boolean
    ): ResultLine {
        session.check()
        val points = plan.points
        val nogos = plan.avoid
        if (!preferLocal && !completion) {
            val first = local(Strategy.SHORT, points, nogos)
            session.check()
            val next = if (plan.mode != Strategy.SHORT) local(plan.mode, points, nogos) else null
            val best = if (next == null) first else MeasuredRoutes(listOf(first, next)).select(plan.mode)
            val other = if (best === first) next else first
            return ResultLine(Choice(plan, best), other?.takeIf { it.nodes != best.nodes }?.let { Choice(plan, it) })
        }
        val batch = localCandidates.routes(session, points, nogos, restricted,
            plan.mode.takeIf { onlyRequested }, local)
        val pool = batch.pool
        val best = pool.select(plan.mode)
        val alt = pool.lines.firstOrNull { it.nodes != best.nodes }
        val ranked = if (batch.complete) Strategy.entries.associateWith(pool::select) else emptyMap()
        return ResultLine(Choice(plan, best), alt?.let { Choice(plan, it) }, ranked = ranked,
            needsCompletion = batch.needsCompletion)
    }

    private fun routeLeg(
        initial: Plan, local: LocalSolveWithNogos, live: () -> Boolean, session: LocalCandidateCache.Session,
        budget: LegRequests, requestPoints: List<Place>, onlyRequested: Boolean, completion: Boolean
    ): ResultLine {
        var plan = initial
        var fallback = ""
        var restricted = !online(requestPoints)
        while (true) {
            if (!live()) throw CancellationException()
            val fixed = plan
            val pts = fixed.points
            val permit = { live() && online(requestPoints) && online(pts) }
            val covered = hasLocal(pts)
            if (completion && !covered) missing(pts)
            fun localResult() = solveLocal(fixed, local, session, restricted, onlyRequested, completion)
                .copy(fallback = fallback)
            var localFailure: Exception? = null
            val localLine = if (covered && (preferLocal || restricted || completion)) {
                try {
                    localResult()
                } catch (e: Exception) {
                    if (completion || restricted || (e !is LocalRouteUnavailable && e !is IOException) || !permit()) throw e
                    localFailure = e
                    null
                }
            } else null
            val onlineLine = if (completion || restricted || localLine != null) null else try {
                fun fetch(single: Boolean) = client.route(fixed, covered, budget, permit, single) { fallback = it }
                if (!onlyRequested) fetch(false) else {
                    val first = try { fetch(true) } catch (e: Exception) {
                        if (fixed.mode == Strategy.SHORT || (e !is LegTooLong && e !is ForbiddenRoad)) throw e
                        fetch(false)
                    }
                    if (first?.primary?.line?.roads?.unknownBoarding == true && fixed.mode != Strategy.SHORT)
                        fetch(false) ?: first else first
                }
            } catch (e: Exception) {
                if (e !is LegTooLong && e !is ForbiddenRoad) throw e
                if (!covered || (localFailure != null && e is ForbiddenRoad)) throw e
                null
            }
            if (!live()) throw CancellationException()
            val result = localLine ?: onlineLine ?: run {
                localFailure?.let { throw it }
                restricted = true
                if (!hasLocal(pts)) missing(pts)
                localResult()
            }
            if (!live()) throw CancellationException()
            val line = result.primary.line
            if (onlineLine != null && (!permit() || !online(line.nodes))) {
                restricted = true
                continue
            }
            val clean = fixed.withoutRetraces(line)
            if (clean == fixed) {
                val alt = result.alternate?.takeIf {
                    (onlineLine == null || online(it.line.nodes)) && it.plan.withoutRetraces(it.line) == it.plan
                }
                val ranked = result.ranked.filterValues { candidate ->
                    candidate === line || (onlineLine == null || online(candidate.nodes)) &&
                        fixed.withoutRetraces(candidate) == fixed
                }
                return result.copy(alternate = alt, ranked = ranked)
            }
            check(clean.pins.size < fixed.pins.size) { "改道未能收敛" }
            plan = clean
        }
    }

    fun preview(track:Track,plan:Plan,target:Place,local:LocalSolve,live:()->Boolean):Track =
        previewWithNogos(track,plan,target,{s,p,_->local(s,p)},live)

    fun previewWithNogos(track:Track,plan:Plan,target:Place,local:LocalSolveWithNogos,live:()->Boolean):Track {
        val legMode=plan.modeAt(track,target)
        val edited=plan.insertBend(track,target)
        val window=LocalWindow.forTarget(track,edited,target)
        val pts=window.points
        val nogos=plan.avoid
        if(!live())throw CancellationException()
        if(hasLocal(pts)){
            val mid=local(legMode,pts,nogos)
            if(!live())throw CancellationException()
            return window.splice(mid,target)
        }
        val inputs=edited.points+pts+target+track.nodes
        val gate={live() && online(inputs)}
        val result = client.preview(plan, legMode, window, target, gate)
        if(!live())throw CancellationException()
        if(result==null || !gate() || !online(result.nodes))missing(pts)
        return result
    }
}
