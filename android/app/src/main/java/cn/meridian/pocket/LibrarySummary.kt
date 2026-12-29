package cn.meridian.pocket

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos

internal object LibraryPreview {
    const val LIMIT = 150

    fun compact(encoded: String): String = encode(TrackParser.decodePolyline6(encoded))

    fun encode(nodes: List<Place>): String {
        val path = if (nodes.size <= LIMIT) nodes else {
            val selected = ArrayList<Place>(LIMIT)
            selected += nodes.first()
            val bucket = (nodes.size - 2).toDouble() / (LIMIT - 2)
            for (index in 0 until LIMIT - 2) {
                val from = 1 + (index * bucket).toInt()
                val limit = (1 + ((index + 1) * bucket).toInt()).coerceAtMost(nodes.lastIndex)
                val future = (1 + ((index + 2) * bucket).toInt()).coerceAtMost(nodes.size)
                val anchor = selected.last()
                var lon = 0.0
                var lat = 0.0
                for (k in limit until future) {
                    lon += delta(nodes[k].lon - anchor.lon)
                    lat += nodes[k].lat - anchor.lat
                }
                var best = from
                var max = -1.0
                for (j in from until limit) {
                    val p = nodes[j]
                    val area = abs(delta(p.lon - anchor.lon) * lat - (p.lat - anchor.lat) * lon)
                    if (area > max) {
                        max = area
                        best = j
                    }
                }
                selected += nodes[best]
            }
            selected += nodes.last()
            selected
        }
        return TrackParser.encodePolyline6(path.map { ParsedTrackPoint(it.lat, it.lon, null, null) })
    }

    private fun delta(d: Double) = when {
        d > 180 -> d - 360
        d < -180 -> d + 360
        else -> d
    }

    fun project(encoded: String): FloatArray {
        val path = TrackParser.decodePolyline6(encoded)
        if (path.size < 2 || path.size > LIMIT) return floatArrayOf()
        val scale = cos(Math.toRadians(path.first().lat)).coerceAtLeast(0.01)
        val xy = FloatArray(path.size * 2)
        var x = 0.0
        var west = 0.0
        var east = 0.0
        var north = 0.0
        var south = 0.0
        for (i in path.indices) {
            if (i > 0) x += delta(path[i].lon - path[i - 1].lon) * scale
            val y = path.first().lat - path[i].lat
            west = minOf(west, x)
            east = maxOf(east, x)
            north = minOf(north, y)
            south = maxOf(south, y)
            xy[i * 2] = x.toFloat()
            xy[i * 2 + 1] = y.toFloat()
        }
        val span = maxOf(east - west, south - north, 1E-9)
        for (index in xy.indices step 2) {
            xy[index] = ((xy[index] - west) / span).toFloat()
            xy[index + 1] = ((xy[index + 1] - north) / span).toFloat()
        }
        return xy
    }
}

internal data class RouteSummary(
    val distance: Double,
    val ascent: Double?,
    val partial: Boolean,
    val steep: Int,
    val start: String,
    val finish: String,
    val regions: String,
    val preview: String,
    val key: String,
    val tiles: String
) {
    fun writeTo(row: MeridianDb.BookRow) {
        row.distanceM = distance
        row.ascentM = ascent
        row.partialElevation = partial
        row.steepCount = steep
        row.startLabel = start
        row.endLabel = finish
        row.regions = regions
        row.previewPolyline = preview
        row.offlineKey = key
        row.tileNames = tiles
    }
}

internal fun describeLibraryRoute(board: Board, cached: (Place) -> Address? = { null }): RouteSummary? {
    val track = board.route ?: return null
    val stops = board.plan.visible
    val regions = board.plan.portable?.regions.orEmpty()
    val names = linkedSetOf<String>()
    fun regionLabel(stop: Pin?): String {
        if (stop == null) return ""
        val area = regions[stop.point.pair()]?.trim().orEmpty()
        val place = if (area.isEmpty()) cached(stop.point) else null
        val region = area.ifEmpty { place?.subtitle.orEmpty() }
        if (region.isNotBlank()) names += region
        val local = stop.label.trim().ifEmpty { place?.title.orEmpty() }
        return region.substringAfterLast('·').trim().substringAfterLast(' ').ifBlank { local }.take(64)
    }
    val first = regionLabel(stops.firstOrNull())
    val last = regionLabel(stops.lastOrNull())
    names.addAll(regions.values)
    stops.forEach { if (it.label.isNotBlank()) names += it.label }
    return RouteSummary(
        distance = track.meters,
        ascent = track.ascent.toDouble().takeIf { track.hasElevation },
        partial = track.partialElevation,
        steep = track.steepCount,
        start = first,
        finish = last,
        regions = names.joinToString(" ").take(1024),
        preview = LibraryPreview.encode(track.nodes),
        key = computeOfflineRouteKey(track.nodes),
        tiles = requiredTiles(track.nodes).joinToString(",")
    )
}

internal enum class LibraryFilter(val title: String) {
    ALL("全部"), COMPUTER("电脑同步"), OFFLINE("离线可用"), RIDES("历史骑行")
}

internal enum class LibraryOrder(val title: String) {
    RECENT("最近更新"), LONGEST("里程最长"), CLIMB("累计爬升最多")
}

internal data class HomeIndex(
    val focus: MeridianDb.BookRow?,
    val handoff: SyncHandoffEvent?,
    val routes: List<MeridianDb.BookRow>,
    val rides: List<MeridianDb.RideRow>,
    val counts: Map<LibraryFilter, Int>
)

/** A newer revision, another copy or a stale draft must still be available in the list. */
internal fun MeridianDb.BookRow.isOpenRevision(id: String?, hash: String?): Boolean =
    !id.isNullOrBlank() && !hash.isNullOrBlank() && documentId == id && manifestSha256 == hash

internal fun MeridianDb.BookRow.offlineAvailable(tiles: Set<String>, state: OfflineRouteState): Boolean {
    if (offlineKey.isBlank() || tileNames.isBlank()) return false
    val available = if (state.routeKey == offlineKey && state.kind != OfflineStateKind.IDLE)
        state.kind == OfflineStateKind.READY else offlineReady
    return available && tileNames.split(',').all { it in tiles }
}

internal fun libraryIndex(
    books: List<MeridianDb.BookRow>,
    rides: List<MeridianDb.RideRow>,
    filter: LibraryFilter,
    query: String,
    installed: Set<String>,
    offline: OfflineRouteState,
    handoff: SyncHandoffEvent?,
    order: LibraryOrder = LibraryOrder.RECENT,
    pinPending: Boolean = true
): HomeIndex {
    val search = query.trim()
    val match = books.filter { book ->
        book.deleted == 0 && (search.isEmpty() || book.title.contains(search, true) || book.regions.contains(search, true) ||
            book.startLabel.contains(search, true) || book.endLabel.contains(search, true))
    }
    val transfers = match.filter { it.syncState == "synced" || it.syncState == "conflict" || it.filePath.orEmpty().endsWith(".relay") }
    val ready = match.filter { it.offlineAvailable(installed, offline) }
    val history = if (search.isEmpty()) rides else rides.filter {
        it.title.contains(search, true) || it.sourceFormat.contains(search, true) ||
            it.sourceApp.orEmpty().contains(search, true) || rideSource(it).contains(search, true) || rideDate(it).contains(search, true)
    }
    val incoming = handoff?.takeIf {
        (filter == LibraryFilter.ALL || filter == LibraryFilter.COMPUTER) && it.title.contains(search, true)
    }
    val routes = when (filter) {
        LibraryFilter.ALL -> match
        LibraryFilter.COMPUTER -> transfers
        LibraryFilter.OFFLINE -> ready
        LibraryFilter.RIDES -> emptyList()
    }
    val focus = if (incoming != null) routes.firstOrNull {
        it.documentId == incoming.documentId && it.manifestSha256 == incoming.manifestSha256
    } else routes.firstOrNull { it.newFromDesktop || (pinPending && it.syncState == "pending") }
    val others = routes.filterNot { it === focus || incoming?.documentId == it.documentId }
    val shown = if (filter == LibraryFilter.ALL || filter == LibraryFilter.RIDES) history else emptyList()
    return HomeIndex(focus, incoming, when (order) {
        LibraryOrder.RECENT -> others
        LibraryOrder.LONGEST -> others.sortedByDescending { it.distanceM }
        LibraryOrder.CLIMB -> others.sortedByDescending { it.ascentM }
    }, when (order) {
        LibraryOrder.RECENT -> shown
        LibraryOrder.LONGEST -> shown.sortedByDescending { it.distanceM }
        LibraryOrder.CLIMB -> shown.sortedByDescending { it.ascentM }
    }, mapOf(
        LibraryFilter.ALL to match.size + history.size, LibraryFilter.COMPUTER to transfers.size,
        LibraryFilter.OFFLINE to ready.size, LibraryFilter.RIDES to history.size
    ))
}

private val libraryTime = DateTimeFormatter.ofPattern("yyyy.M.d  HH:mm", Locale.CHINA)
private val libraryDate = DateTimeFormatter.ofPattern("MM-dd", Locale.CHINA)
private val libraryClock = DateTimeFormatter.ofPattern("HH:mm", Locale.CHINA)

internal fun updatedLabel(ms: Long, now: Long = System.currentTimeMillis()): String {
    if (ms <= 0) return ""
    val zone = ZoneId.systemDefault()
    val updated = Instant.ofEpochMilli(ms).atZone(zone)
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    return when {
        now - ms in 0..59_999L -> "刚刚"
        updated.toLocalDate() == today -> "今天 " + libraryClock.format(updated)
        updated.toLocalDate() == today.minusDays(1) -> "昨天 " + libraryClock.format(updated)
        else -> libraryDate.format(updated)
    }
}

internal fun rideDate(row: MeridianDb.RideRow): String {
    val ms = row.startTimeMs.takeIf { it > 0 } ?: row.importedAtMs
    return libraryTime.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))
}

internal fun rideSource(row: MeridianDb.RideRow): String {
    val name = row.sourceApp.orEmpty().lowercase(Locale.US)
    return when {
        "igpsport" in name -> "iGPSPORT"
        "imxingzhe" in name -> "行者"
        "garmin" in name -> "佳明"
        "strava" in name -> "Strava"
        "wahoo" in name -> "Wahoo"
        else -> row.sourceFormat.uppercase(Locale.US)
    }
}
