package cn.meridian.pocket

import kotlin.math.*

/** Riding progress states driven by GPS fixes or manual anchor selection. */
enum class RideStatus { IDLE, ON_ROUTE, OFF_ROUTE, ARRIVED }

/** Right-side single-hand locate button follow cycle. */
enum class FollowMode { FREE, CENTERED, FOLLOW_NORTH, FOLLOW_HEADING }

data class NextWaypointInfo(
    val pinIndex: Int,
    val visibleIndex: Int,
    val label: String,
    val remainingM: Double,
    val remainingAscentM: Int?
)

data class NextCueInfo(
    val cue: CuePoint,
    val remainingM: Double
)

data class NextRiskInfo(
    val risk: RouteRisk,
    val remainingM: Double
)

data class RideProgressState(
    val status: RideStatus = RideStatus.IDLE,
    val alongM: Double = 0.0,
    val riddenM: Double = 0.0,
    val remainingM: Double = 0.0,
    val remainingAscentM: Int? = null,
    val currentLegIndex: Int = 0,
    val totalLegs: Int = 0,
    val nextWaypoint: NextWaypointInfo? = null,
    val nextCue: NextCueInfo? = null,
    val nextRisk: NextRiskInfo? = null,
    val offRouteDistanceM: Double = 0.0,
    val nearestRoutePoint: Place? = null,
    val manualAnchor: Boolean = false
)

/**
 * Pure-Kotlin anti-jump progress matcher and next-stage recognizer.
 *
 * Uses a monotonic sliding window (`[lastAlong - 150 m, lastAlong + 800 m]`)
 * combined with a heading-angle penalty when moving (`speed >= 1.2 m/s`) so
 * out-and-back retraces and figure-8 intersections do not jump across legs.
 */
class RouteProgressEngine {
    private var lastAlongM: Double? = null
    private var lastTrackRef: Track? = null
    private var offRouteStreak = 0
    private var outOfWindowStreak = 0

    fun reset() {
        lastAlongM = null
        lastTrackRef = null
        offRouteStreak = 0
        outOfWindowStreak = 0
    }

    fun update(
        track: Track,
        plan: Plan,
        fix: RiderFix,
        placeLabelLookup: (Place) -> String = { "" }
    ): RideProgressState {
        if (lastTrackRef !== track) {
            lastTrackRef = track
            lastAlongM = null
            offRouteStreak = 0
            outOfWindowStreak = 0
        }
        val rider = Place(fix.lonWgs84, fix.latWgs84)
        val totalM = track.meters
        val prevAlong = lastAlongM

        val useHeading = fix.bearingDeg != null &&
            fix.bearingDeg.isFinite() &&
            fix.speedMps != null &&
            fix.speedMps >= 1.2f

        val windowHit = if (prevAlong != null) {
            findBestProjection(
                track = track,
                rider = rider,
                minAlongM = max(0.0, prevAlong - 150.0),
                maxAlongM = min(totalM, prevAlong + 800.0),
                bearingDeg = if (useHeading) fix.bearingDeg else null
            )
        } else null

        val hit = if (windowHit != null && windowHit.distM <= OFF_ROUTE_THRESHOLD_M) {
            outOfWindowStreak = 0
            windowHit
        } else {
            outOfWindowStreak++
            if (prevAlong == null || outOfWindowStreak >= 3) {
                findBestProjection(
                    track = track,
                    rider = rider,
                    minAlongM = 0.0,
                    maxAlongM = totalM,
                    bearingDeg = if (useHeading) fix.bearingDeg else null
                ) ?: windowHit
            } else {
                // While temporarily out of window (1-2 fixes), check full distance to report true nearest point
                // without jumping progress prematurely.
                findBestProjection(
                    track = track,
                    rider = rider,
                    minAlongM = 0.0,
                    maxAlongM = totalM,
                    bearingDeg = if (useHeading) fix.bearingDeg else null
                ) ?: windowHit
            }
        } ?: return RideProgressState()

        val distToEnd = rider.distance(track.nodes.last())
        val isNearEnd = (hit.alongM >= totalM - 120.0) || ((totalM - hit.alongM) <= 60.0)
        if (distToEnd <= ARRIVED_RADIUS_M && (isNearEnd || prevAlong == null)) {
            offRouteStreak = 0
            outOfWindowStreak = 0
            lastAlongM = totalM
            return buildState(
                track = track,
                plan = plan,
                alongM = totalM,
                status = RideStatus.ARRIVED,
                offRouteDistM = 0.0,
                nearestPt = track.nodes.last(),
                manualAnchor = false,
                placeLabelLookup = placeLabelLookup
            )
        }

        if (hit.distM <= ON_ROUTE_THRESHOLD_M) {
            // Do not jump progress wildly on a single non-window hit if we already had a valid lock.
            val nextAlong = if (prevAlong != null && outOfWindowStreak in 1..2 && abs(hit.alongM - prevAlong) > 800.0) {
                prevAlong
            } else {
                outOfWindowStreak = 0
                hit.alongM
            }
            offRouteStreak = 0
            lastAlongM = nextAlong
            return buildState(
                track = track,
                plan = plan,
                alongM = nextAlong,
                status = RideStatus.ON_ROUTE,
                offRouteDistM = 0.0,
                nearestPt = hit.point,
                manualAnchor = false,
                placeLabelLookup = placeLabelLookup
            )
        }

        if (hit.distM > OFF_ROUTE_THRESHOLD_M) {
            offRouteStreak++
            if (offRouteStreak >= 3) {
                // Keep lastAlongM frozen so progress bar / stage doesn't jitter during detour.
                val frozenAlong = lastAlongM ?: hit.alongM
                return buildState(
                    track = track,
                    plan = plan,
                    alongM = frozenAlong,
                    status = RideStatus.OFF_ROUTE,
                    offRouteDistM = hit.distM,
                    nearestPt = hit.point,
                    manualAnchor = false,
                    placeLabelLookup = placeLabelLookup
                )
            }
        }

        // Hysteresis zone (45..80 m or <3 consecutive off-route fixes): keep last confirmed state.
        val holdAlong = lastAlongM ?: hit.alongM
        return buildState(
            track = track,
            plan = plan,
            alongM = holdAlong,
            status = RideStatus.ON_ROUTE,
            offRouteDistM = hit.distM,
            nearestPt = hit.point,
            manualAnchor = false,
            placeLabelLookup = placeLabelLookup
        )
    }

    fun anchorAtPoint(
        track: Track,
        plan: Plan,
        point: Place,
        placeLabelLookup: (Place) -> String = { "" }
    ): RideProgressState {
        lastTrackRef = track
        offRouteStreak = 0
        outOfWindowStreak = 0
        val hit = findBestProjection(track, point, 0.0, track.meters, bearingDeg = null)
        val alongM = hit?.alongM ?: 0.0
        return anchorAtAlong(track, plan, alongM, placeLabelLookup)
    }

    fun anchorAtAlong(
        track: Track,
        plan: Plan,
        alongM: Double,
        placeLabelLookup: (Place) -> String = { "" }
    ): RideProgressState {
        lastTrackRef = track
        offRouteStreak = 0
        outOfWindowStreak = 0
        val clamped = alongM.coerceIn(0.0, track.meters)
        lastAlongM = clamped
        val status = if (track.meters - clamped <= 30.0) RideStatus.ARRIVED else RideStatus.ON_ROUTE
        return buildState(
            track = track,
            plan = plan,
            alongM = clamped,
            status = status,
            offRouteDistM = 0.0,
            nearestPt = interpolateAtAlong(track, clamped),
            manualAnchor = true,
            placeLabelLookup = placeLabelLookup
        )
    }

    private data class ProjHit(
        val alongM: Double,
        val distM: Double,
        val score: Double,
        val point: Place,
        val segIndex: Int
    )

    private fun findBestProjection(
        track: Track,
        rider: Place,
        minAlongM: Double,
        maxAlongM: Double,
        bearingDeg: Float?
    ): ProjHit? {
        val nodes = track.nodes
        if (nodes.size < 2) return null
        val scale = cos(Math.toRadians(rider.lat))
        var best: ProjHit? = null
        for (i in 1..nodes.lastIndex) {
            val s0 = track.along[i - 1]
            val s1 = track.along[i]
            if (s1 < minAlongM || s0 > maxAlongM) continue
            val a = nodes[i - 1]
            val b = nodes[i]
            val dx = (b.lon - a.lon) * scale
            val dy = b.lat - a.lat
            val denom = dx * dx + dy * dy
            val rawT = if (denom <= 1e-20) 0.0 else {
                (((rider.lon - a.lon) * scale * dx + (rider.lat - a.lat) * dy) / denom).coerceIn(0.0, 1.0)
            }
            val projAlong = s0 + (s1 - s0) * rawT
            if (projAlong < minAlongM - 1e-6 || projAlong > maxAlongM + 1e-6) continue
            val projPt = lerpPlace(a, b, rawT)
            val dist = rider.distance(projPt)
            val penalty = if (bearingDeg != null && (s1 - s0) >= 2.0) {
                val segBrg = segmentBearingDeg(a, b)
                val diff = angleDiffDeg(bearingDeg.toDouble(), segBrg)
                when {
                    diff < 60.0 -> 0.0
                    diff <= 120.0 -> 25.0
                    else -> 180.0
                }
            } else 0.0
            val score = dist + penalty
            if (best == null || score < best.score || (abs(score - best.score) < 1e-6 && dist < best.distM)) {
                best = ProjHit(projAlong, dist, score, projPt, i)
            }
        }
        return best
    }

    private fun buildState(
        track: Track,
        plan: Plan,
        alongM: Double,
        status: RideStatus,
        offRouteDistM: Double,
        nearestPt: Place?,
        manualAnchor: Boolean,
        placeLabelLookup: (Place) -> String
    ): RideProgressState {
        val totalM = track.meters
        val clamped = alongM.coerceIn(0.0, totalM)
        val remainingM = (totalM - clamped).coerceAtLeast(0.0)
        val remAsc = computeRemainingAscentM(track, clamped, totalM)

        val visiblePinIndices = plan.pins.indices.filterNot { plan.pins[it].shape }
        val visibleHits = if (visiblePinIndices.size >= 2) {
            match(track.nodes, visiblePinIndices.map { plan.pins[it].point })
        } else emptyList()
        val totalLegs = (visiblePinIndices.size - 1).coerceAtLeast(0)

        var currentLeg = 0
        var nextWp: NextWaypointInfo? = null
        if (visibleHits.size >= 2) {
            val nextVisIdx = visibleHits.indices.firstOrNull { idx ->
                idx >= 1 && visibleHits[idx].along > clamped + 15.0
            } ?: visibleHits.lastIndex
            currentLeg = (nextVisIdx - 1).coerceIn(0, (totalLegs - 1).coerceAtLeast(0))
            if (status != RideStatus.ARRIVED && nextVisIdx in visibleHits.indices) {
                val pinIdx = visiblePinIndices[nextVisIdx]
                val pin = plan.pins[pinIdx]
                val wpAlong = visibleHits[nextVisIdx].along
                val rawLabel = pin.label.ifBlank { placeLabelLookup(pin.point) }
                val fallbackLabel = if (nextVisIdx == visibleHits.lastIndex) "终点" else "途经点 $nextVisIdx"
                nextWp = NextWaypointInfo(
                    pinIndex = pinIdx,
                    visibleIndex = nextVisIdx,
                    label = rawLabel.ifBlank { fallbackLabel },
                    remainingM = (wpAlong - clamped).coerceAtLeast(0.0),
                    remainingAscentM = computeRemainingAscentM(track, clamped, wpAlong)
                )
            }
        }

        val nextCue = if (status != RideStatus.ARRIVED && plan.cues.isNotEmpty()) {
            plan.cues.mapNotNull { cue ->
                val proj = findBestProjection(track, cue.point, 0.0, totalM, bearingDeg = null) ?: return@mapNotNull null
                val rem = proj.alongM - clamped
                if (rem > 20.0) NextCueInfo(cue, rem) else null
            }.minByOrNull { it.remainingM }
        } else null

        val dismissed = plan.dismissedRisks
        val nextRisk = if (status != RideStatus.ARRIVED && track.risks.isNotEmpty()) {
            track.risks
                .filterNot { it.id in dismissed }
                .mapNotNull { r ->
                    val rem = r.startDistM - clamped
                    if (rem > 10.0) NextRiskInfo(r, rem) else null
                }
                .minByOrNull { it.remainingM }
        } else null

        return RideProgressState(
            status = status,
            alongM = clamped,
            riddenM = clamped,
            remainingM = remainingM,
            remainingAscentM = remAsc,
            currentLegIndex = currentLeg,
            totalLegs = totalLegs,
            nextWaypoint = nextWp,
            nextCue = nextCue,
            nextRisk = nextRisk,
            offRouteDistanceM = offRouteDistM,
            nearestRoutePoint = nearestPt,
            manualAnchor = manualAnchor
        )
    }

    companion object {
        const val ON_ROUTE_THRESHOLD_M = 45.0
        const val OFF_ROUTE_THRESHOLD_M = 80.0
        const val ARRIVED_RADIUS_M = 60.0

        private fun lerpPlace(a: Place, b: Place, t: Double): Place = Place(
            lon = a.lon + (b.lon - a.lon) * t,
            lat = a.lat + (b.lat - a.lat) * t,
            height = if (a.height == null || b.height == null) null else a.height + (b.height - a.height) * t
        )

        fun segmentBearingDeg(a: Place, b: Place): Double {
            val phi1 = Math.toRadians(a.lat)
            val phi2 = Math.toRadians(b.lat)
            val dLon = Math.toRadians(b.lon - a.lon)
            val y = sin(dLon) * cos(phi2)
            val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLon)
            val deg = Math.toDegrees(atan2(y, x))
            return (deg + 360.0) % 360.0
        }

        fun angleDiffDeg(a: Double, b: Double): Double {
            val d = abs((a - b) % 360.0)
            return if (d > 180.0) 360.0 - d else d
        }

        fun interpolateAtAlong(track: Track, targetAlongM: Double): Place {
            val nodes = track.nodes
            if (nodes.isEmpty()) error("Empty track")
            val clamped = targetAlongM.coerceIn(0.0, track.meters)
            if (clamped <= 0.0) return nodes.first()
            if (clamped >= track.meters) return nodes.last()
            for (i in 1..nodes.lastIndex) {
                val s0 = track.along[i - 1]
                val s1 = track.along[i]
                if (clamped <= s1) {
                    val segLen = s1 - s0
                    val t = if (segLen <= 1e-9) 0.0 else (clamped - s0) / segLen
                    return lerpPlace(nodes[i - 1], nodes[i], t)
                }
            }
            return nodes.last()
        }

        /**
         * Splits the route at `alongM` into `(riddenNodes, remainingNodes)` sharing
         * an exact interpolated split vertex so MapLibre renders zero gap.
         */
        fun splitTrackAtAlong(track: Track, alongM: Double): Pair<List<Place>, List<Place>> {
            val nodes = track.nodes
            if (nodes.size < 2) return emptyList<Place>() to nodes
            val clamped = alongM.coerceIn(0.0, track.meters)
            if (clamped <= 1.0) return emptyList<Place>() to nodes
            if (clamped >= track.meters - 1.0) return nodes to emptyList()
            val ridden = ArrayList<Place>()
            val remaining = ArrayList<Place>()
            ridden.add(nodes.first())
            var splitDone = false
            for (i in 1..nodes.lastIndex) {
                val s0 = track.along[i - 1]
                val s1 = track.along[i]
                if (!splitDone && clamped <= s1) {
                    val segLen = s1 - s0
                    val t = if (segLen <= 1e-9) 0.0 else (clamped - s0) / segLen
                    val mid = lerpPlace(nodes[i - 1], nodes[i], t)
                    if (mid.distance(ridden.last()) > 0.2) ridden.add(mid)
                    remaining.add(mid)
                    if (nodes[i].distance(mid) > 0.2) remaining.add(nodes[i])
                    splitDone = true
                } else if (!splitDone) {
                    ridden.add(nodes[i])
                } else {
                    remaining.add(nodes[i])
                }
            }
            return (if (ridden.size >= 2) ridden else emptyList()) to (if (remaining.size >= 2) remaining else emptyList())
        }

        /**
         * Exact peak-valley hysteresis ascent (`band = 1.5 m`) over `[startAlongM, endAlongM]`.
         * Strictly returns `null` whenever ANY node or edge inside the interval is missing elevation.
         */
        fun computeRemainingAscentM(track: Track, startAlongM: Double, endAlongM: Double): Int? {
            val s0 = startAlongM.coerceIn(0.0, track.meters)
            val s1 = endAlongM.coerceIn(s0, track.meters)
            if (s1 - s0 < 1.0) return if (track.complete) 0 else null
            val nodes = track.nodes
            val slice = ArrayList<Place>()
            var missing = false
            for (i in 1..nodes.lastIndex) {
                val a0 = track.along[i - 1]
                val a1 = track.along[i]
                if (a1 < s0 || a0 > s1) continue
                if (i in track.unknownEdges) {
                    missing = true
                    break
                }
                val segLen = a1 - a0
                if (slice.isEmpty()) {
                    val t0 = if (segLen <= 1e-9) 0.0 else ((s0 - a0) / segLen).coerceIn(0.0, 1.0)
                    val p0 = lerpPlace(nodes[i - 1], nodes[i], t0)
                    if (p0.height == null) { missing = true; break }
                    slice.add(p0)
                }
                val t1 = if (segLen <= 1e-9) 1.0 else ((s1 - a0) / segLen).coerceIn(0.0, 1.0)
                val p1 = lerpPlace(nodes[i - 1], nodes[i], t1)
                if (p1.height == null) { missing = true; break }
                slice.add(p1)
                if (a1 >= s1) break
            }
            if (missing || slice.size < 2 || slice.any { it.height == null }) return null

            val band = 1.5
            var up = 0.0
            var anchor = 0
            var peak = 0
            var direction = 0
            var low = 0
            var high = 0
            fun commitPeak() {
                if (direction == 0 || peak <= anchor) return
                val delta = slice[peak].height!! - slice[anchor].height!!
                if (delta > 0) up += delta
                anchor = peak
            }
            for (i in 1 until slice.size) {
                val z = slice[i].height!!
                if (direction == 0) {
                    if (z < slice[low].height!!) low = i
                    if (z > slice[high].height!!) high = i
                    if (slice[high].height!! - slice[low].height!! > band) {
                        direction = if (i == high) 1 else -1
                        anchor = if (direction == 1) low else high
                        peak = i
                    }
                } else {
                    val step = direction * (z - slice[peak].height!!)
                    if (step > 0) peak = i
                    else if (step < -band) {
                        commitPeak()
                        peak = i
                        direction = -direction
                    }
                }
            }
            commitPeak()
            return up.roundToInt()
        }
    }
}

/** Pure plan transformations for the 3 high-frequency on-ride quick reroute actions. */
object RidePlanMutations {
    /** Rejoin from `currentPos` directly toward `nextWaypoint` (preserving remaining legs & metadata). */
    fun rejoinFromCurrent(plan: Plan, progress: RideProgressState, currentPos: Place): Plan? {
        val nextWp = progress.nextWaypoint ?: return null
        val targetPinIdx = nextWp.pinIndex
        if (targetPinIdx !in plan.pins.indices) return null
        val tail = plan.pins.subList(targetPinIdx, plan.pins.size)
        val newPins = listOf(Pin(currentPos, label = "当前位置")) + tail
        val newLegCount = (newPins.count { !it.shape } - 1).coerceAtLeast(0)
        val remainingLegModes = if (plan.isMixedStrategy && newLegCount > 0) {
            val all = plan.effectiveLegModes()
            val startLeg = (nextWp.visibleIndex - 1).coerceIn(0, (all.size - 1).coerceAtLeast(0))
            val slice = all.subList(startLeg, all.size)
            if (slice.size == newLegCount && slice.distinct().size > 1) slice else null
        } else null
        val shiftedDirect = plan.directLegs
            .map { it - (nextWp.visibleIndex - 1) }
            .filter { it in 0 until newLegCount }
            .toSet()
        return plan.copy(pins = newPins, legModes = remainingLegModes, directLegs = shiftedDirect)
    }

    /** Skip the next intermediate waypoint (never removes the final destination). */
    fun skipNextWaypoint(plan: Plan, progress: RideProgressState): Plan? {
        val nextWp = progress.nextWaypoint ?: return null
        val visIndices = plan.pins.indices.filterNot { plan.pins[it].shape }
        if (nextWp.visibleIndex !in 1 until visIndices.lastIndex) return null
        val removeIdx = nextWp.pinIndex
        val prevVisPin = visIndices[nextWp.visibleIndex - 1]
        val nextVisPin = visIndices[nextWp.visibleIndex + 1]
        // Drop the skipped waypoint and any shape bends attached solely to its adjacent legs.
        val filtered = plan.pins.filterIndexed { i, p ->
            i != removeIdx && !(p.shape && i in (prevVisPin + 1) until nextVisPin)
        }
        if (filtered.size < 2) return null
        val newLegCount = (filtered.count { !it.shape } - 1).coerceAtLeast(0)
        val updatedModes = if (plan.isMixedStrategy) {
            val list = plan.effectiveLegModes().toMutableList()
            val dropLeg = (nextWp.visibleIndex - 1).coerceIn(0, (list.size - 1).coerceAtLeast(0))
            if (list.size > dropLeg) list.removeAt(dropLeg)
            if (list.size == newLegCount && list.distinct().size > 1) list else null
        } else null
        val updatedDirect = plan.directLegs
            .filter { it < newLegCount }
            .toSet()
        return plan.copy(pins = filtered, legModes = updatedModes, directLegs = updatedDirect)
    }

    /** Insert a stop (convenience store / meal / hotel) right before the next waypoint inside the current leg. */
    fun insertBeforeNextWaypoint(plan: Plan, progress: RideProgressState, target: Place, label: String = ""): Plan? {
        val nextWp = progress.nextWaypoint ?: return null
        val insertIdx = nextWp.pinIndex.coerceIn(1, plan.pins.lastIndex)
        val nextPins = plan.pins.toMutableList().apply {
            add(insertIdx, Pin(target, shape = false, label = label))
        }
        val splitLeg = (nextWp.visibleIndex - 1).coerceAtLeast(0)
        val updatedModes = if (plan.isMixedStrategy) {
            val all = plan.effectiveLegModes().toMutableList()
            val mode = all.getOrElse(splitLeg) { plan.mode }
            all.add(splitLeg.coerceIn(0, all.size), mode)
            all
        } else null
        val updatedDirect = plan.directLegs.map { if (it > splitLeg) it + 1 else it }.toSet()
        return plan.copy(pins = nextPins, legModes = updatedModes, directLegs = updatedDirect)
    }
}
