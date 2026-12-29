package cn.meridian.pocket

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlin.math.*

// OpenFreeMap's vector source ends at 14. MapLibre overzooms these tiles at street level.
private const val GRID_ZOOM = 14
private const val GRID = 1 shl GRID_ZOOM
private const val REGION_TILES = 2700
private const val OVERVIEW = 9
internal const val OFFLINE_VECTOR_TILES = "https://tiles.openfreemap.org/planet/latest/{z}/{x}/{y}.pbf?meridian_offline=1"

internal data class OfflineMapPart(
    val title: String,
    val centres: List<Place>,
    val minZoom: Double,
    val maxZoom: Double,
    val labels: Boolean,
    val tileCount: Int
)

private fun centre(id: Int, z: Int): Place {
    val width = 1 shl z
    return Place(
        (id % width + 0.5) / width * 360 - 180,
        Math.toDegrees(atan(sinh(PI * (1 - 2 * (id / width + 0.5) / width))))
    )
}

/**
 * Each point represents one buffered grid cell. MapLibre's MultiPoint tile cover
 * coalesces the parent tiles at lower zooms. Unlike a bounding box this stays
 * narrow on diagonals, U-turns and routes crossing the antimeridian.
 */
internal fun offlineMapPlan(nodes: List<Place>, checkActive: () -> Unit = {}): List<OfflineMapPart> {
    require(nodes.size >= 2)
    val cells = linkedSetOf<Int>()
    val ends = linkedSetOf<Int>()
    var prevX = 0.0
    var prevY = 0.0
    var prevRadius = 0.0
    for ((index, p) in nodes.withIndex()) {
        if (index % 512 == 0) checkActive()
        require(p.lat in -90.0..90.0 && p.lon in -180.0..180.0)
        val latitude = Math.toRadians(p.lat.coerceIn(-85.051128, 85.051128))
        val x = (p.lon + 180) * GRID / 360
        val y = (1 - asinh(tan(latitude)) / PI) * GRID / 2
        val radius = OFFLINE_MAP_BUFFER_KM * GRID / (40075 * cos(latitude))
        if (index == 0) {
            prevX = x
            prevY = y
            prevRadius = radius
        }
        val dx = x - prevX - round((x - prevX) / GRID) * GRID
        val dy = y - prevY
        // Bound the envelope of every subsegment, including sparse two-point imports.
        val steps = ceil(2 * max(abs(dx), abs(dy))).toInt().coerceAtLeast(1)
        for (step in 1..steps) {
            if (step % 512 == 0) checkActive()
            val cx = prevX + dx * step / steps
            val cy = prevY + dy * step / steps
            val r = prevRadius + (radius - prevRadius) * step / steps
            val west = floor(cx - max(0.0, dx / steps) - r).toInt()
            val east = floor(cx - min(0.0, dx / steps) + r).toInt()
            val north = floor(cy - max(0.0, dy / steps) - r).toInt().coerceAtLeast(0)
            val south = floor(cy - min(0.0, dy / steps) + r).toInt().coerceAtMost(GRID - 1)
            for (row in north..south) for (col in west..east) {
                val id = row * GRID + Math.floorMod(col, GRID)
                cells.add(id)
                if (index == 0 || index == nodes.lastIndex && step == steps) ends.add(id)
            }
        }
        prevX = x
        prevY = y
        prevRadius = radius
    }

    // One native MultiPoint region includes each parent once. Count actual source
    // tiles (Z15 is overzoom) instead of multiplying every point by 16 levels.
    fun parent(id:Int, from:Int, to:Int):Int {
        val shift=from-to
        val x=(id and ((1 shl from)-1)) shr shift
        return ((id shr from shr shift) shl to) + x
    }
    fun tileCount(ids:Collection<Int>, min:Int, max:Int):Int {
        var level=ids
        var total=level.size
        for(z in max downTo min+1){
            checkActive()
            level=level.mapTo(HashSet()) { parent(it,z,z-1) }
            total+=level.size
        }
        return total
    }
    if(cells.size<=REGION_TILES){
        val cost=tileCount(cells,0,GRID_ZOOM)
        if(cost<=REGION_TILES)return listOf(OfflineMapPart("沿线地图",cells.map { centre(it,GRID_ZOOM) },
            0.0,OFFLINE_MAP_MAX_ZOOM,true,cost))
    }
    // Long routes keep one overview, then whole Z10 families. Sibling regions
    // never ask Native to enumerate or persist the same street tile twice.
    val min=OFFLINE_MAP_MIN_ZOOM.toInt()
    val groups=(ends+cells).groupBy { parent(it,GRID_ZOOM,min) }
    val overview=groups.keys.mapTo(linkedSetOf()) { parent(it,min,OVERVIEW) }
    return buildList {
        // Even a very long itinerary remains within the per-action ceiling.
        overview.chunked(REGION_TILES/(OVERVIEW+1)).forEachIndexed { index, ids ->
            add(OfflineMapPart("路线概览",ids.map { centre(it,OVERVIEW) },0.0,OVERVIEW.toDouble(),
                index==0,tileCount(ids,0,OVERVIEW)))
        }
        var chunk=mutableListOf<Place>()
        var count=0
        fun flush(){
            if(chunk.isEmpty())return
            add(OfflineMapPart("沿线地图",chunk,OFFLINE_MAP_MIN_ZOOM,OFFLINE_MAP_MAX_ZOOM,false,count))
            chunk=mutableListOf()
            count=0
        }
        for(ids in groups.values){
            val cost=tileCount(ids,min,GRID_ZOOM)
            if(count+cost>REGION_TILES)flush()
            ids.mapTo(chunk) { centre(it,GRID_ZOOM) }
            count+=cost
        }
        flush()
    }
}

/**
 * Native downloads every declared source and all glyph ranges of every font
 * stack. Keep one font stack (once per route) and no raster/sprite dependency.
 * NativeMap adds current route overlays back when restoring the local style.
 */
internal fun offlineMapStyle(liberty: String, labels: Boolean, legacy: Boolean = false): String {
    val raw = JsonParser.parseString(liberty).asJsonObject
    val vector = raw.getAsJsonObject("sources").getAsJsonObject("openmaptiles")
    if (!legacy) {
        // /planet returns a dated TileJSON template which changes weekly. The
        // offline renderer and the downloader must always use the same URL key.
        vector.remove("url")
        vector.add("tiles", MapStyles.arr(OFFLINE_VECTOR_TILES))
        vector.addProperty("minzoom", 0)
        vector.addProperty("maxzoom", GRID_ZOOM)
        vector.addProperty("attribution", "OpenFreeMap © OpenMapTiles © OpenStreetMap contributors")
    }
    val layers = JsonArray()
    for (layer in MapStyles.localizeAndSanitizeLayers(raw.getAsJsonArray("layers"), false, true)) {
        if (layer["source"]?.asString?.let { it != "openmaptiles" } == true) continue
        if (layer.getAsJsonObject("paint")?.has("fill-pattern") == true) continue
        if (layer["type"].asString == "symbol") {
            val layout = layer.getAsJsonObject("layout")
            if (!labels || layout?.has("text-field") != true) continue
            layout.remove("icon-image")
            layout.add("text-font", MapStyles.arr("Noto Sans Regular"))
        }
        layers.add(layer)
    }
    return JsonObject().apply {
        addProperty("version", 8)
        if (labels) addProperty("glyphs", raw["glyphs"].asString + if (legacy) "" else "?meridian_offline=1")
        add("sources", JsonObject().apply { add("openmaptiles", vector) })
        add("layers", layers)
    }.toString()
}

/** The SDK's isComplete alone also accepts 0/0 and imprecise counts. */
internal fun hasCompleteMapResources(precise: Boolean, done: Long, required: Long, tiles: Long, tileBytes: Long) =
    precise && required > 0 && done >= required && tiles > 0 && tileBytes > 0

internal class MapDownloadWatchdog(startMs: Long, private val stallMs: Long = 90_000L) {
    private var lastChange = startMs
    private var bytes = 0L
    private var resources = 0L
    private var transfer = 0L

    fun observeTransfer(now: Long, received: Long) {
        if (received > transfer) {
            lastChange = now
            transfer = received
        }
    }

    fun observe(now: Long, completedBytes: Long, completedResources: Long) {
        if (completedBytes > bytes || completedResources > resources) lastChange = now
        bytes = max(bytes, completedBytes)
        resources = max(resources, completedResources)
    }

    fun stalled(now: Long) = now - lastChange >= stallMs
}
