package cn.meridian.pocket

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import kotlin.math.cos

enum class OfflineSource { NONE, DESKTOP_ONLY, NETWORK }

// Keep existing persisted values. A batch boundary gates only the map provider.
internal enum class OfflineIntent(val value: String) {
    AUTO(""), REQUESTED("requested"), PAUSE("pause"), NEXT("next"),
    INTERRUPTED("interrupted"), INTERRUPTED_AUTO("interrupted-auto");

    val interrupted get() = this == INTERRUPTED || this == INTERRUPTED_AUTO
    val explicit get() = this == REQUESTED || this == INTERRUPTED
    fun allowRoads(automatic: Boolean, routing: Boolean) = this != PAUSE && (automatic || explicit || routing)
    fun allowMap(automatic: Boolean) = this != NEXT && allowRoads(automatic, false)
    fun afterInterruption() = when {
        this == PAUSE || this == NEXT -> this
        explicit -> INTERRUPTED
        else -> INTERRUPTED_AUTO
    }

    companion object {
        fun read(value: String?) = entries.firstOrNull { it.value == value } ?: AUTO
    }
}

internal enum class OfflineServiceLoss { RESTRICTED, TIMEOUT, STOPPED }

internal fun shouldInterruptOffline(visible: Boolean, background: Boolean, downloading: Boolean) =
    !visible && !background && downloading

fun offlineSource(unmeteredWifi: Boolean, allowDownload: Boolean, allowRelay: Boolean): OfflineSource = when {
    unmeteredWifi && allowDownload -> OfflineSource.NETWORK
    allowRelay -> OfflineSource.DESKTOP_ONLY
    else -> OfflineSource.NONE
}

// ── Pure Kotlin Offline State, Copy & Geometry Helpers (zero android.*) ────

enum class OfflineStateKind {
    IDLE,
    PREPARING,
    READY,
    NEEDS_WIFI,
    DEGRADED,
    LOW_SPACE,
    PAUSED,
    NEXT_BATCH,
    INTERRUPTED
}

data class OfflineRouteState(
    val kind: OfflineStateKind = OfflineStateKind.IDLE,
    val progressPct: Int = 0,
    val routeKey: String = "",
    val roads: OfflinePart = OfflinePart(),
    val map: OfflinePart = OfflinePart(),
    val reason: String = "",
    val foregroundOnly: Boolean = false
) {
    val active get() = if (roads.complete) map else roads
    val caption get() = when (kind) {
        OfflineStateKind.PREPARING -> when {
            active.percent != null -> "准备离线 ${active.percent}%"
            active.count > 0 -> "准备离线 · ${active.count} 项"
            active.bytes > 0 -> "准备离线 · " + bytesLabel(active.bytes)
            else -> "准备离线中"
        }
        OfflineStateKind.READY -> "离线可用"
        OfflineStateKind.LOW_SPACE -> "空间不足"
        OfflineStateKind.PAUSED -> "离线已暂停"
        OfflineStateKind.NEXT_BATCH -> "离线待完成 · 下一批"
        OfflineStateKind.INTERRUPTED -> "离线准备已中断"
        OfflineStateKind.NEEDS_WIFI -> "离线待完成 · 等 Wi-Fi"
        OfflineStateKind.DEGRADED -> if (roads.complete) "导航可用 · 地图待完成" else "离线待完成"
        OfflineStateKind.IDLE -> "准备离线"
    }
}

data class OfflinePart(
    val name: String = "",
    val bytes: Long = 0,
    val total: Long = -1,
    val speed: Long = 0,
    val count: Long = 0,
    val expected: Long = -1,
    val stage: String = "",
    val complete: Boolean = false
) {
    val percent: Int? get() = when {
        complete -> 100
        expected > 0 -> (100.0 * count / expected).toInt().coerceIn(0,99)
        total > 0 -> (100.0 * bytes / total).toInt().coerceIn(0,99)
        else -> null
    }
    val caption: String get() = when {
        complete -> "$name 可用"
        percent != null -> "$name $percent%"
        count > 0 -> "$name $count 项"
        bytes > 0 -> "$name " + bytesLabel(bytes)
        else -> "$name 准备中"
    }
}

data class OfflineRegionMeta(
    val routeKey: String,
    val sizeBytes: Long,
    val lastUsedMs: Long
)

internal fun offlineRoadProgress(
    names: List<String>, installed: Map<String, Long>, partialBytes: (String) -> Long
): OfflinePart {
    val completed = names.count { it in installed }
    val ready = names.isNotEmpty() && names.size == completed
    val bytes = names.sumOf { installed[it] ?: partialBytes(it).coerceAtLeast(0L) }
    return OfflinePart("路网", bytes, if (ready) bytes else -1L,
        stage = if (ready) "已校验" else "已校验 $completed/${names.size} 区", complete = ready)
}

internal fun offlineRoadTransfer(cachedBytes: Long, received: Long, total: Long, speed: Long, stage: String) =
    OfflinePart("路网", received + cachedBytes, if (total > 0) total + cachedBytes else -1L, speed, stage = stage)

object OfflineCopy {
    const val READY = "✓ 离线可用"
    const val NEEDS_WIFI = "离线待完成 · 等 Wi-Fi"
    const val DEGRADED = "离线准备未完成，在线时仍可正常使用"
    const val LOW_SPACE = "离线空间已满，已清理最久未用的路线"
    const val SWITCHED_OFFLINE_MAP = "已切换至离线地图"

    fun label(state: OfflineRouteState): String = when (state.kind) {
        OfflineStateKind.PAUSED -> "已暂停，继续时复用本机数据"
        OfflineStateKind.NEXT_BATCH -> OFFLINE_MORE
        OfflineStateKind.INTERRUPTED -> "系统中断了后台下载，回到应用后可继续"
        OfflineStateKind.IDLE -> ""
        OfflineStateKind.PREPARING -> {
            state.caption
        }
        OfflineStateKind.READY -> READY
        OfflineStateKind.NEEDS_WIFI -> NEEDS_WIFI
        OfflineStateKind.DEGRADED -> DEGRADED
        OfflineStateKind.LOW_SPACE -> LOW_SPACE
    }
}

const val OFFLINE_MAP_LIMIT_BYTES: Long = 300L * 1024L * 1024L
const val OFFLINE_MAP_MIN_ZOOM: Double = 10.0
const val OFFLINE_MAP_MAX_ZOOM: Double = 15.0
const val OFFLINE_MAP_BUFFER_KM: Double = 1.5

/** Pure helper computing a closed WGS-84 buffered polygon ring around a route for offline map caching. */
fun buildOfflinePolygonCoords(
    nodes: List<Place>,
    bufferKm: Double = OFFLINE_MAP_BUFFER_KM,
    maxSamples: Int = 24
): List<Pair<Double, Double>> {
    if (nodes.isEmpty()) return emptyList()
    val safeBuf = bufferKm.coerceIn(0.3, 5.0)
    val sampled = if (nodes.size <= maxSamples) {
        nodes
    } else {
        (0 until maxSamples).map { i ->
            val idx = ((i.toLong() * (nodes.lastIndex)) / (maxSamples - 1)).toInt()
            nodes[idx]
        }
    }
    var minLon = Double.POSITIVE_INFINITY
    var maxLon = Double.NEGATIVE_INFINITY
    var minLat = Double.POSITIVE_INFINITY
    var maxLat = Double.NEGATIVE_INFINITY
    for (p in sampled) {
        if (p.lon < minLon) minLon = p.lon
        if (p.lon > maxLon) maxLon = p.lon
        if (p.lat < minLat) minLat = p.lat
        if (p.lat > maxLat) maxLat = p.lat
    }
    val midLat = ((minLat + maxLat) / 2.0).coerceIn(-85.0, 85.0)
    val dLat = safeBuf / 111.0
    val dLon = safeBuf / (111.0 * cos(Math.toRadians(midLat)).coerceAtLeast(0.1))

    val south = (minLat - dLat).coerceIn(-85.0, 85.0)
    val north = (maxLat + dLat).coerceIn(-85.0, 85.0)
    val west = (minLon - dLon).coerceIn(-180.0, 180.0)
    val east = (maxLon + dLon).coerceIn(-180.0, 180.0)

    // For compact routes use a clean buffered envelope; for longer routes build a tighter directional strip.
    if (sampled.size < 3) {
        return listOf(
            west to south,
            east to south,
            east to north,
            west to north,
            west to south
        )
    }

    val left = ArrayList<Pair<Double, Double>>(sampled.size)
    val right = ArrayList<Pair<Double, Double>>(sampled.size)
    for (i in sampled.indices) {
        val prev = sampled[(i - 1).coerceAtLeast(0)]
        val next = sampled[(i + 1).coerceAtMost(sampled.lastIndex)]
        val cur = sampled[i]
        val dx = (next.lon - prev.lon) * cos(Math.toRadians(cur.lat.coerceIn(-85.0, 85.0))).coerceAtLeast(0.1)
        val dy = next.lat - prev.lat
        val len = kotlin.math.hypot(dx, dy)
        val (nx, ny) = if (len > 1e-9) (-dy / len) to (dx / len) else 0.0 to 1.0
        val latOff = ny * dLat
        val lonOff = nx * dLon
        left.add((cur.lon + lonOff).coerceIn(-180.0, 180.0) to (cur.lat + latOff).coerceIn(-85.0, 85.0))
        right.add((cur.lon - lonOff).coerceIn(-180.0, 180.0) to (cur.lat - latOff).coerceIn(-85.0, 85.0))
    }
    return buildList(left.size + right.size + 1) {
        addAll(left)
        addAll(right.asReversed())
        add(left.first())
    }
}

/** Pure LRU eviction selector honoring a 300 MB budget and protected route keys. */
fun selectOfflineRegionsToEvict(
    regions: List<OfflineRegionMeta>,
    limitBytes: Long = OFFLINE_MAP_LIMIT_BYTES,
    protectedKeys: Set<String> = emptySet()
): List<String> {
    var total = regions.sumOf { it.sizeBytes.coerceAtLeast(0L) }
    if (total <= limitBytes) return emptyList()
    val candidates = regions
        .filter { it.routeKey !in protectedKeys }
        .sortedBy { it.lastUsedMs }
    val evicted = mutableListOf<String>()
    for (r in candidates) {
        if (total <= limitBytes) break
        evicted.add(r.routeKey)
        total -= r.sizeBytes.coerceAtLeast(0L)
    }
    return evicted
}

fun offlineSnapshot(
    key: String, roads: OfflinePart, map: OfflinePart, phase: OfflineStateKind,
    reason: String = "", foregroundOnly: Boolean = false
): OfflineRouteState {
    val ready = roads.complete && map.complete
    val current = if (roads.complete) map else roads
    return OfflineRouteState(
        if (ready) OfflineStateKind.READY else phase,
        if (ready) 100 else current.percent ?: 0,
        key, roads, map, if (ready) "" else reason, foregroundOnly
    )
}

/** Computes a deterministic key for a route so repeated downloads reuse the cached offline region. */
fun computeOfflineRouteKey(nodes: List<Place>): String {
    if (nodes.isEmpty()) return ""
    val digest = MessageDigest.getInstance("SHA-256")
    val step = (nodes.size / 16).coerceAtLeast(1)
    for (i in nodes.indices step step) {
        val p = nodes[i]
        val s = "%.3f,%.3f;".format(java.util.Locale.US, p.lon, p.lat)
        digest.update(s.toByteArray(StandardCharsets.UTF_8))
    }
    val last = nodes.last()
    digest.update("%.3f,%.3f".format(java.util.Locale.US, last.lon, last.lat).toByteArray(StandardCharsets.UTF_8))
    return "rt_" + digest.digest().joinToString("") { "%02x".format(it) }.take(16)
}
