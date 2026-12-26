package cn.meridian.pocket

import java.util.Locale
import java.util.UUID
import kotlin.math.*

/**
 * Phase 3 planning domain models aligned with desktop `src/shared/opacity.ts`,
 * `src/shared/meridian-book.ts`, and `src/main/routing/brouter-service.ts`.
 */
data class AvoidPoint(
    val id: String = "nogo_${UUID.randomUUID().toString().take(8)}",
    val point: Place,
    val radiusM: Double = DEFAULT_NOGO_RADIUS_M,
    val label: String = ""
) {
    companion object {
        const val DEFAULT_NOGO_RADIUS_M = 150.0
    }
}

enum class CueKind(
    val wireId: String,
    val label: String,
    val colorHex: String,
    val fitTypeByte: Int
) {
    LODGING("lodging", "住宿", "#8B5CF6", 27), // Garmin campsite
    WATER("water", "补水", "#0EA5E9", 3),
    FOOD("food", "补给", "#F59E0B", 4),
    SUMMIT("summit", "垭口", "#10B981", 1),
    GENERIC("generic", "提示", "#64748B", 0);

    companion object {
        fun fromWireId(id: String?): CueKind =
            entries.firstOrNull { it.wireId.equals(id?.trim(), ignoreCase = true) } ?: GENERIC
    }
}

data class CuePoint(
    val id: String = "cue_${UUID.randomUUID().toString().take(8)}",
    val kind: CueKind = CueKind.GENERIC,
    val text: String = "",
    val point: Place,
    val slot: Int = 0
)

/** Exact port of desktop `inferCueTypeFromText` from `src/shared/opacity.ts`. */
fun inferCueKindFromText(text: String): CueKind? {
    val s = text.trim()
    if (s.isEmpty()) return null
    if (Regex("酒店|宾馆|民宿|客栈|青旅|旅馆|住宿|营地|露营|汉庭|如家|全季|招待所|hotel|inn|hostel", RegexOption.IGNORE_CASE).containsMatchIn(s)) {
        return CueKind.LODGING
    }
    if (Regex("补水|买水|饮水|加水|便利店|小卖部|超市|水源|water", RegexOption.IGNORE_CASE).containsMatchIn(s)) {
        return CueKind.WATER
    }
    if (Regex("补给|吃饭|午餐|晚餐|早餐|餐馆|饭店|面馆|咖啡|休息|food|cafe", RegexOption.IGNORE_CASE).containsMatchIn(s)) {
        return CueKind.FOOD
    }
    if (Regex("垭口|山顶|坡顶|爬坡|峰|岭|summit|pass", RegexOption.IGNORE_CASE).containsMatchIn(s)) {
        return CueKind.SUMMIT
    }
    return null
}

/** Exact port of desktop `formatCueDisplayText` from `src/shared/opacity.ts`. */
fun formatCueDisplayText(kind: CueKind, text: String): String {
    val trimmed = text.trim()
    return if (trimmed.isEmpty() || trimmed == kind.label) kind.label else "${kind.label} · $trimmed"
}

enum class StrategyScope(val title: String) {
    ALL("全程"),
    NEXT_LEG("下一段")
}

data class RouteRisk(
    val id: String,
    val kind: String, // "contraflow" | "bridge" | "tunnel" | "ferry" | "steep" | "road-access" | "direct"
    val label: String,
    val startIdx: Int,
    val endIdx: Int,
    val startDistM: Double,
    val endDistM: Double,
    val midPoint: Place,
    val distanceM: Double,
    val gradePct: Double? = null,
    val elevationChangeM: Double? = null,
    val access: String = ""
) {
    val dismissKey: String
        get() = "$kind:${(startDistM / 25.0).roundToInt()}:${(endDistM / 25.0).roundToInt()}"

    val groupName: String
        get() = when {
            access == "prohibited" || kind == "contraflow" || kind == "road-access" -> "逆行与禁行"
            kind == "bridge" || kind == "tunnel" -> "桥梁与隧道"
            kind == "ferry" -> "渡轮"
            else -> "陡坡与待核"
        }
}

/** Formats user avoid points for BRouter `nogos` query parameter (matches desktop `formatNogosParam`). */
fun formatNogosParam(
    waypoints: List<Place>,
    nogos: List<AvoidPoint>,
    minimumRadiusM: Double = 20.0
): String {
    if (nogos.isEmpty() || waypoints.isEmpty()) return ""
    val minLon = waypoints.minOf { it.lon }
    val maxLon = waypoints.maxOf { it.lon }
    val minLat = waypoints.minOf { it.lat }
    val maxLat = waypoints.maxOf { it.lat }
    val pad = 1.2
    val filtered = nogos.filter { n ->
        n.point.lon.isFinite() && n.point.lat.isFinite() &&
            n.point.lon in (minLon - pad)..(maxLon + pad) &&
            n.point.lat in (minLat - pad)..(maxLat + pad)
    }
    if (filtered.isEmpty()) return ""
    return filtered.take(64).joinToString("|") { n ->
        val r = max(minimumRadiusM, n.radiusM.takeIf { it.isFinite() && it > 0 } ?: AvoidPoint.DEFAULT_NOGO_RADIUS_M).roundToInt()
        String.format(Locale.US, "%.6f,%.6f,%d", n.point.lon, n.point.lat, r)
    }
}

/** Builds a closed circle polygon in WGS-84 approximating `radiusM` around `center` for native GeoJSON rendering. */
fun nogoCirclePolygon(center: Place, radiusM: Double, segments: Int = 32): List<Place> {
    val r = radiusM.coerceIn(10.0, 50_000.0)
    val dLat = r / 111_320.0
    val cosLat = max(0.1, cos(Math.toRadians(center.lat)))
    val dLon = r / (111_320.0 * cosLat)
    val out = ArrayList<Place>(segments + 1)
    for (i in 0..segments) {
        val angle = 2.0 * PI * (i % segments) / segments
        out.add(Place(center.lon + dLon * cos(angle), center.lat + dLat * sin(angle)))
    }
    return out
}

/** Returns true if polyline crosses or touches any avoid circle. */
fun trackConflictsWithNogos(nodes: List<Place>, nogos: List<AvoidPoint>): Boolean {
    if (nodes.size < 2 || nogos.isEmpty()) return false
    for (nogo in nogos) {
        val r = max(20.0, nogo.radiusM)
        val c = nogo.point
        val cosLat = cos(Math.toRadians(c.lat))
        for (i in 1 until nodes.size) {
            val a = nodes[i - 1]
            val b = nodes[i]
            val ax = (a.lon - c.lon) * cosLat * 111_320.0
            val ay = (a.lat - c.lat) * 111_320.0
            val bx = (b.lon - c.lon) * cosLat * 111_320.0
            val by = (b.lat - c.lat) * 111_320.0
            val dx = bx - ax
            val dy = by - ay
            val len2 = dx * dx + dy * dy
            val t = if (len2 > 1e-6) (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0) else 0.0
            val px = ax + dx * t
            val py = ay + dy * t
            if (hypot(px, py) < r - 1.0) return true
        }
    }
    return false
}

/** Pure Kotlin risk extractor for bridges, tunnels, ferries, contraflow edges, and steep climbs/descents. */
object RiskAudit {
    fun analyze(
        nodes: List<Place>,
        along: DoubleArray,
        spans: List<Span>,
        unknownEdges: Set<Int>,
        contraflowEdges: Set<Int> = emptySet(),
        extra: List<RouteRisk> = emptyList()
    ): List<RouteRisk> {
        if (nodes.size < 2 || along.size != nodes.size) return extra
        val out = mutableListOf<RouteRisk>()
        var seq = 0
        fun makeRisk(
            kind: String,
            label: String,
            s: Int,
            e: Int,
            gradePct: Double? = null,
            eleDelta: Double? = null,
            access: String = ""
        ): RouteRisk {
            val lo = s.coerceIn(0, nodes.lastIndex)
            val hi = e.coerceIn(lo, nodes.lastIndex)
            val mid = (lo + hi) / 2
            val d0 = along[lo]
            val d1 = along[hi]
            return RouteRisk(
                id = "${kind}_${seq++}",
                kind = kind,
                label = label,
                startIdx = lo,
                endIdx = hi,
                startDistM = d0,
                endDistM = d1,
                midPoint = nodes[mid],
                distanceM = max(0.0, d1 - d0),
                gradePct = gradePct,
                elevationChangeM = eleDelta,
                access = access
            )
        }

        // 1. Structure spans (bridge / tunnel / ferry / direct)
        for (span in spans) {
            val dist = along[span.end.coerceIn(0, nodes.lastIndex)] - along[span.start.coerceIn(0, nodes.lastIndex)]
            when (span.kind) {
                "tunnel" -> out.add(
                    makeRisk("tunnel", "隧道 ${formatMeters(dist)}", span.start, span.end, access = "caution")
                )
                "bridge" -> if (dist >= 150.0) {
                    out.add(makeRisk("bridge", "长桥 ${formatMeters(dist)}", span.start, span.end))
                }
                "ferry" -> out.add(makeRisk("ferry", "渡轮接驳 ${formatMeters(dist)}", span.start, span.end))
                "direct" -> out.add(makeRisk("direct", "手绘连线 ${formatMeters(dist)}", span.start, span.end))
            }
        }

        // 2. Contiguous contraflow runs
        if (contraflowEdges.isNotEmpty()) {
            val sorted = contraflowEdges.filter { it in 1..nodes.lastIndex }.sorted()
            var runStart = sorted.first()
            var runEnd = runStart
            for (k in 1 until sorted.size) {
                if (sorted[k] <= runEnd + 2) runEnd = sorted[k]
                else {
                    val d = along[runEnd] - along[runStart - 1]
                    out.add(makeRisk("contraflow", "疑似逆行 ${formatMeters(d)}", runStart - 1, runEnd, access = "caution"))
                    runStart = sorted[k]; runEnd = runStart
                }
            }
            val d = along[runEnd] - along[runStart - 1]
            out.add(makeRisk("contraflow", "疑似逆行 ${formatMeters(d)}", runStart - 1, runEnd, access = "caution"))
        }

        // 3. Steep grade sliding window (>= 8% sustained over >= 120 m, excluding unknown/null edges)
        var i = 0
        while (i < nodes.lastIndex) {
            val z0 = nodes[i].height
            if (z0 == null || (i + 1) in unknownEdges) { i++; continue }
            var j = i + 1
            var valid = true
            while (j < nodes.size && along[j] - along[i] < 120.0) {
                if (nodes[j].height == null || j in unknownEdges) { valid = false; break }
                j++
            }
            if (!valid || j >= nodes.size) { i = max(i + 1, j); continue }
            val dist = along[j] - along[i]
            val dz = nodes[j].height!! - z0
            val grade = if (dist > 0) dz / dist * 100.0 else 0.0
            if (abs(grade) >= 8.0 && abs(grade) <= 45.0) {
                var endIdx = j
                val sign = if (grade > 0) 1.0 else -1.0
                var k = j + 1
                while (k < nodes.size) {
                    val zk = nodes[k].height ?: break
                    val zp = nodes[k - 1].height ?: break
                    if (k in unknownEdges) break
                    val stepD = along[k] - along[k - 1]
                    val stepG = if (stepD > 1.0) (zk - zp) / stepD * 100.0 * sign else 0.0
                    if (stepG < 5.0) break
                    endIdx = k
                    k++
                }
                val totalD = along[endIdx] - along[i]
                val totalDz = nodes[endIdx].height!! - z0
                val avgGrade = if (totalD > 0) totalDz / totalD * 100.0 else grade
                if (abs(avgGrade) <= 45.0) {
                    val dirLabel = if (avgGrade >= 0) "陡上坡" else "陡下坡"
                    out.add(
                        makeRisk(
                            "steep",
                            String.format(Locale.US, "%s %.1f%% · %s", dirLabel, abs(avgGrade), formatMeters(totalD)),
                            i, endIdx,
                            gradePct = avgGrade,
                            eleDelta = totalDz
                        )
                    )
                }
                i = endIdx + 1
            } else {
                i++
            }
        }

        return (out + extra).sortedBy { it.startDistM }
    }

    private fun formatMeters(m: Double): String =
        if (m >= 1000.0) String.format(Locale.US, "%.2f km", m / 1000.0) else "${m.roundToInt()} m"
}

/**
 * Computes per-edge slope grade % for elevation profile coloring.
 * Strictly returns `null` when either endpoint has missing elevation or the edge is unknown/estimated.
 */
fun computeEdgeGradePct(a: Place, b: Place, distM: Double, unknownEdge: Boolean): Double? {
    if (unknownEdge || distM < 1.0) return null
    val za = a.height ?: return null
    val zb = b.height ?: return null
    val g = (zb - za) / distM * 100.0
    return if (g.isFinite()) g.coerceIn(-45.0, 45.0) else null
}
