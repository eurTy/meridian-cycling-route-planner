package cn.meridian.pocket

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.URI
import kotlin.math.*

enum class BasemapId(
    val id: String,
    val title: String,
    val shortTitle: String,
    val subtitle: String,
    val crs: MapCrs,
    val maxZoom: Double,
    val attribution: String
) {
    OSM(
        id = "osm",
        title = "标准地图",
        shortTitle = "标准",
        subtitle = "全球中英矢量地图",
        crs = MapCrs.WGS84,
        maxZoom = 19.0,
        attribution = "© OpenFreeMap & OpenStreetMap"
    ),
    CYCLOSM(
        id = "cyclosm",
        title = "骑行地图",
        shortTitle = "骑行",
        subtitle = "骑行道高亮与地形阴影",
        crs = MapCrs.WGS84,
        maxZoom = 20.0,
        attribution = "© OpenFreeMap & OpenStreetMap"
    ),
    STRAVA_HEATMAP(
        id = "strava-heatmap",
        title = "骑行热力底图",
        shortTitle = "热力",
        subtitle = "素雅底图与骑行热图",
        crs = MapCrs.WGS84,
        maxZoom = 19.0,
        attribution = "© OpenFreeMap"
    ),
    ESRI_SAT(
        id = "esri-sat",
        title = "卫星混合图",
        shortTitle = "卫星",
        subtitle = "高清卫星与道路地名",
        crs = MapCrs.WGS84,
        maxZoom = 18.0,
        attribution = "© Esri, OpenFreeMap Labels"
    ),
    AMAP_ROAD(
        id = "amap-road",
        title = "高德地图",
        shortTitle = "高德",
        subtitle = "国内详尽街道",
        crs = MapCrs.GCJ02,
        maxZoom = 18.0,
        attribution = "© 高德地图"
    ),
    CUSTOM(
        id = "custom",
        title = "自定义底图",
        shortTitle = "自定义",
        subtitle = "自定义在线地图源",
        crs = MapCrs.WGS84,
        maxZoom = 19.0,
        attribution = "Custom Map"
    );

    companion object {
        fun fromId(id: String?): BasemapId = entries.firstOrNull { it.id == id } ?: OSM
    }
}

object RoutePalette {
    const val MAIN = "#F97316"
    const val FRONTAGE = "#10B981"
    const val SHORTEST = "#2563EB"
    const val FERRY = "#0891B2"
    const val FREEHAND = "#EC4899"
    const val PREVIEW = "#0EA5E9"
    const val ALTERNATIVE_LIGHT = "#475569"
    const val ALTERNATIVE_DARK = "#CBD5E1"
    const val HALO_LIGHT = "#FFFFFF"
    const val HALO_DARK = "#0C131A"

    fun colorForStrategy(strategy: Strategy): String = when (strategy) {
        Strategy.MAIN -> MAIN
        Strategy.CLIMB -> FRONTAGE
        Strategy.SHORT -> SHORTEST
    }

    fun colorForSpan(kind: String, fallback: Strategy): String = when (kind) {
        "ferry" -> FERRY
        "direct" -> FREEHAND
        else -> colorForStrategy(fallback)
    }
}

data class MapStyleOptions(
    val basemap: BasemapId,
    val dark: Boolean = false,
    val customTileUrl: String = "",
    val heatmapTileUrl: String = "",
    val showHeatmap: Boolean = false,
    val showContours: Boolean = false,
    val showAlternatives: Boolean = true,
    val useWithinExpression: Boolean = false,
    val inChinaRegion: Boolean = true,
    val hillshade: Boolean = true
)

/**
 * Port of desktop `src/shared/map-style.ts` for MapLibre Native 11.11.0.
 * Shares `liberty.json`, `bright.json`, and `positron.json` from `src/shared/styles`
 * via the Gradle `runtimeAssets` Sync task.
 */
object MapStyles {
    const val DEFAULT_CUSTOM_OSM = "https://tile.openstreetmap.org/{z}/{x}/{y}.png"
    const val ESRI_WORLD_IMAGERY = "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}"
    const val TERRARIUM_DEM = "https://s3.amazonaws.com/elevation-tiles-prod/terrarium/{z}/{x}/{y}.png"
    val AMAP_TILES = listOf(
        "https://webrd01.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8&x={x}&y={y}&z={z}",
        "https://webrd02.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8&x={x}&y={y}&z={z}",
        "https://webrd03.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8&x={x}&y={y}&z={z}",
        "https://webrd04.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8&x={x}&y={y}&z={z}"
    )

    private val BUILTIN_HOSTS = setOf(
        "tiles.openfreemap.org",
        "server.arcgisonline.com",
        "webrd01.is.autonavi.com",
        "webrd02.is.autonavi.com",
        "webrd03.is.autonavi.com",
        "webrd04.is.autonavi.com",
        "tile.openstreetmap.org"
    )
    const val TERRARIUM_HOST = "s3.amazonaws.com"
    const val TERRARIUM_PATH_PREFIX = "/elevation-tiles-prod/"

    internal val gson = Gson()

    /** Mainland China, Hainan, Hong Kong, Macao, and Taiwan polygon (matches desktop `CHINA_LABEL_POLYGON`). */
    val CHINA_LABEL_RINGS: List<List<Pair<Double, Double>>> = listOf(
        listOf(
            124.15 to 39.75, 121.6 to 38.75, 119.5 to 39.8, 117.85 to 39.0, 118.9 to 38.0,
            122.75 to 37.4, 120.5 to 35.0, 122.8 to 31.3, 122.4 to 29.8, 118.4 to 24.4,
            114.6 to 22.15, 110.6 to 20.15, 111.15 to 19.95, 109.5 to 18.1, 108.6 to 18.8,
            108.05 to 21.55, 105.4 to 22.9, 103.95 to 22.48, 101.8 to 21.12, 100.15 to 21.45,
            97.55 to 23.95, 98.7 to 28.2, 96.95 to 28.2, 92.5 to 27.75, 88.9 to 27.3,
            88.1 to 27.85, 85.0 to 28.3, 81.0 to 30.2, 78.5 to 32.5, 75.0 to 36.8,
            73.45 to 39.4, 75.5 to 40.5, 78.2 to 41.9, 80.25 to 42.3, 80.4 to 44.3,
            82.9 to 45.2, 85.7 to 47.0, 86.8 to 49.15, 87.8 to 49.15, 90.5 to 47.7,
            91.0 to 45.1, 96.4 to 42.75, 105.2 to 41.55, 111.9 to 45.0, 118.4 to 46.8,
            115.4 to 49.85, 117.4 to 49.65, 121.4 to 53.56, 124.2 to 53.4, 127.6 to 50.25,
            134.8 to 48.42, 134.25 to 47.5, 133.1 to 45.1, 131.15 to 44.8, 130.65 to 42.45,
            128.1 to 41.4, 126.2 to 41.4, 124.55 to 40.28, 124.48 to 40.08, 124.15 to 39.75
        ),
        listOf(
            119.9 to 21.8, 122.15 to 21.8, 122.15 to 25.45, 119.9 to 25.45, 119.9 to 21.8
        )
    )

    private fun pointInRing(lon: Double, lat: Double, ring: List<Pair<Double, Double>>): Boolean {
        var inside = false
        var j = ring.lastIndex
        for (i in ring.indices) {
            val (xi, yi) = ring[i]
            val (xj, yj) = ring[j]
            val intersect = (yi > lat) != (yj > lat) &&
                lon < (xj - xi) * (lat - yi) / (yj - yi + 1e-18) + xi
            if (intersect) inside = !inside
            j = i
        }
        return inside
    }

    fun isPointInChinaLabelZone(lon: Double, lat: Double): Boolean =
        CHINA_LABEL_RINGS.any { pointInRing(lon, lat, it) }

    private val chinese = listOf("name:zh-Hans", "name:zh", "name_zh")
    private val domesticNames = chinese + listOf("name:nonlatin", "name")
    private val internationalNames = chinese + listOf("name:en", "name_en", "name:latin", "name:ja-Latn")
    internal fun nameFields(inChina: Boolean) = if (inChina) domesticNames else internationalNames

    fun resolveLocalizedFeatureName(props: Map<String, String?>, inChina: Boolean): String =
        nameFields(inChina).firstNotNullOfOrNull { props[it]?.trim()?.takeIf(String::isNotEmpty) }.orEmpty()

    fun chinaLabelPolygonGeoJson(): JsonObject = JsonObject().apply {
        addProperty("type", "MultiPolygon")
        val polys = JsonArray()
        for (ring in CHINA_LABEL_RINGS) {
            val polyArr = JsonArray()
            val ringArr = JsonArray()
            for ((lon, lat) in ring) {
                ringArr.add(JsonArray().apply { add(lon); add(lat) })
            }
            polyArr.add(ringArr)
            polys.add(polyArr)
        }
        add("coordinates", polys)
    }

    fun localizedNameExpressionForRegion(inChina: Boolean): JsonArray = JsonArray().apply {
        add("coalesce")
        for (field in nameFields(inChina)) add(arr("get", field))
        add("")
    }

    fun localizedNameExpression(useWithin: Boolean = false, inChinaRegion: Boolean = true): JsonArray {
        if (!useWithin) return localizedNameExpressionForRegion(inChinaRegion)
        return JsonArray().apply {
            add("case")
            add(JsonArray().apply {
                add("within")
                add(chinaLabelPolygonGeoJson())
            })
            add(localizedNameExpressionForRegion(true))
            add(localizedNameExpressionForRegion(false))
        }
    }

    fun isBlockedLocalOrPrivateHost(rawHost: String?): Boolean {
        val host = rawHost?.trim()?.lowercase()?.trim('[', ']') ?: return true
        if (host.isEmpty()) return true
        if (host == "localhost" || host == "::" || host == "::1" || host == "0.0.0.0" || host.endsWith(".local")) return true
        val unmapped = if (host.startsWith("::ffff:")) host.removePrefix("::ffff:") else host
        if (unmapped.startsWith("127.") || unmapped.startsWith("10.") || unmapped.startsWith("192.168.") || unmapped.startsWith("169.254.")) {
            return true
        }
        val m172 = Regex("^172\\.(\\d{1,3})\\.").find(unmapped)
        if (m172 != null) {
            val oct = m172.groupValues[1].toIntOrNull()
            if (oct != null && oct in 16..31) return true
        }
        if (unmapped.startsWith("fc") || unmapped.startsWith("fd") || unmapped.startsWith("fe80:") || unmapped.startsWith("fe8") || unmapped.startsWith("fe9") || unmapped.startsWith("fea") || unmapped.startsWith("feb")) {
            return true
        }
        return false
    }

    fun isValidHttpsXyzUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (!trimmed.startsWith("https://")) return false
        if (!trimmed.contains("{z}") || !trimmed.contains("{x}") || !trimmed.contains("{y}")) return false
        val sample = trimmed.replace("{z}", "1").replace("{x}", "0").replace("{y}", "0")
        val uri = runCatching { URI(sample) }.getOrNull() ?: return false
        val host = uri.host ?: return false
        return uri.scheme.equals("https", ignoreCase = true) && !isBlockedLocalOrPrivateHost(host)
    }

    fun extractHost(url: String): String? {
        if (!isValidHttpsXyzUrl(url)) return null
        val sample = url.trim().replace("{z}", "1").replace("{x}", "0").replace("{y}", "0")
        return runCatching { URI(sample).host?.lowercase() }.getOrNull()
    }

    fun isAllowedMapHost(rawHost: String?, customUrl: String = "", heatmapUrl: String = ""): Boolean {
        val host = rawHost?.trim()?.lowercase() ?: return false
        if (isBlockedLocalOrPrivateHost(host)) return false
        if (host in BUILTIN_HOSTS) return true
        extractHost(customUrl)?.let { if (host == it) return true }
        extractHost(heatmapUrl)?.let { if (host == it) return true }
        return false
    }

    fun isAllowedMapRequest(
        rawHost: String?,
        rawPath: String?,
        customUrl: String = "",
        heatmapUrl: String = ""
    ): Boolean {
        val host = rawHost?.trim()?.lowercase() ?: return false
        if (isBlockedLocalOrPrivateHost(host)) return false
        if (host == TERRARIUM_HOST) {
            return rawPath?.startsWith(TERRARIUM_PATH_PREFIX) == true
        }
        return isAllowedMapHost(host, customUrl, heatmapUrl)
    }

    internal fun arr(vararg items: Any): JsonArray = JsonArray().apply {
        for (item in items) {
            when (item) {
                is JsonElement -> add(item)
                is String -> add(item)
                is Number -> add(item)
                is Boolean -> add(item)
                else -> add(item.toString())
            }
        }
    }

    internal fun emptyFeatureCollection(): JsonObject = JsonObject().apply {
        addProperty("type", "FeatureCollection")
        add("features", JsonArray())
    }

    internal fun emptyGeoJsonSource(): JsonObject = JsonObject().apply {
        addProperty("type", "geojson")
        add("data", emptyFeatureCollection())
        addProperty("maxzoom", 18)
        addProperty("tolerance", 0)
    }

    /**
     * Recursively normalizes MapLibre GL JS expressions that are stricter in MapLibre Native C++
     * (for example `["interpolate", ["linear", 1], ...]` in OpenFreeMap `boundary_3` -> `["linear"]`).
     */
    fun sanitizeExpression(el: JsonElement): JsonElement {
        if (el.isJsonArray) {
            val src = el.asJsonArray
            val out = JsonArray()
            if (src.size() >= 2 && src[0].isJsonPrimitive && src[0].asJsonPrimitive.isString && src[0].asString == "linear") {
                out.add("linear")
                return out
            }
            for (item in src) {
                out.add(sanitizeExpression(item))
            }
            return out
        }
        if (el.isJsonObject) {
            val out = JsonObject()
            for ((k, v) in el.asJsonObject.entrySet()) {
                out.add(k, sanitizeExpression(v))
            }
            return out
        }
        return el.deepCopy()
    }

    internal fun localizeAndSanitizeLayers(
        rawLayers: JsonArray,
        useWithin: Boolean,
        inChinaRegion: Boolean,
        localizedIdsOut: MutableList<String>? = null
    ): List<JsonObject> {
        val localizedExpr = localizedNameExpression(useWithin, inChinaRegion)
        val out = ArrayList<JsonObject>(rawLayers.size())
        for (el in rawLayers) {
            val layer = sanitizeExpression(el).asJsonObject
            if (layer.get("type")?.asString == "symbol") {
                val layout = layer.getAsJsonObject("layout")
                val tf = layout?.get("text-field")
                if (tf != null && tf.toString().contains("\"name")) {
                    layout.add("text-field", localizedExpr.deepCopy())
                    layout.addProperty("text-allow-overlap", false)
                    layout.addProperty("text-ignore-placement", false)
                    if (layout.get("text-font") == null) layout.add("text-font", arr("Noto Sans Regular"))
                    layer.get("id")?.asString?.let { localizedIdsOut?.add(it) }
                }
            }
            out.add(layer)
        }
        return out
    }

    internal fun addOverlaySources(sources: JsonObject, opts: MapStyleOptions) {
        for (name in listOf("alternative", "dash", "route", "preview", "nogos-src", "risk-highlight-src", "freehand-src", "cues-src", "pins-src", "cursor-src")) {
            sources.add(name, emptyGeoJsonSource())
        }
        if (isValidHttpsXyzUrl(opts.heatmapTileUrl)) {
            sources.add("custom-heatmap-src", JsonObject().apply {
                addProperty("type", "raster")
                add("tiles", JsonArray().apply { add(opts.heatmapTileUrl.trim()) })
                addProperty("tileSize", 256)
                addProperty("maxzoom", 19)
            })
        }
    }

    internal fun heatmapLayers(opts: MapStyleOptions): List<JsonObject> {
        if (!isValidHttpsXyzUrl(opts.heatmapTileUrl)) return emptyList()
        val vis = if (opts.showHeatmap) "visible" else "none"
        return listOf(JsonObject().apply {
            addProperty("id", "custom-heatmap-layer")
            addProperty("type", "raster")
            addProperty("source", "custom-heatmap-src")
            addProperty("minzoom", 0)
            addProperty("maxzoom", 22)
            add("layout", JsonObject().apply { addProperty("visibility", vis) })
            add("paint", JsonObject().apply { addProperty("raster-opacity", 0.88) })
        })
    }

    internal fun routeOverlayLayers(opts: MapStyleOptions): List<JsonObject> {
        val halo = if (opts.dark) RoutePalette.HALO_DARK else RoutePalette.HALO_LIGHT
        val altColor = if (opts.dark) RoutePalette.ALTERNATIVE_DARK else RoutePalette.ALTERNATIVE_LIGHT
        val altVis = if (opts.showAlternatives) "visible" else "none"
        fun lineLayer(
            id: String,
            source: String,
            color: JsonElement,
            width: Double,
            opacity: Double = 1.0,
            visibility: String = "visible"
        ): JsonObject = JsonObject().apply {
            addProperty("id", id)
            addProperty("type", "line")
            addProperty("source", source)
            add("layout", JsonObject().apply {
                addProperty("visibility", visibility)
                addProperty("line-cap", "round")
                addProperty("line-join", "round")
            })
            add("paint", JsonObject().apply {
                add("line-color", color)
                addProperty("line-width", width)
                addProperty("line-opacity", opacity)
            })
        }
        return listOf(
            lineLayer("alternative-halo", "alternative", gson.toJsonTree(halo), 6.0, 0.86, altVis),
            lineLayer("alternative-line", "alternative", gson.toJsonTree(altColor), 3.8, 1.0, altVis).apply {
                getAsJsonObject("paint").add("line-dasharray",arr(2.8,2.2))
            },
            lineLayer("route-halo", "route", gson.toJsonTree(halo), 8.2, 0.94),
            lineLayer(
                "route-line",
                "route",
                arr("coalesce", arr("get", "color"), RoutePalette.MAIN),
                5.0,
                0.98
            ),
            lineLayer("preview-halo", "preview", gson.toJsonTree(halo), 8.0, 0.92),
            lineLayer("preview-line", "preview", gson.toJsonTree(RoutePalette.PREVIEW), 4.6, 0.96),
            JsonObject().apply {
                addProperty("id", "nogos-fill")
                addProperty("type", "fill")
                addProperty("source", "nogos-src")
                add("paint", JsonObject().apply {
                    addProperty("fill-color", "#EF4444")
                    addProperty("fill-opacity", 0.22)
                })
            },
            lineLayer("nogos-line", "nogos-src", gson.toJsonTree("#DC2626"), 2.0, 0.9),
            lineLayer("risk-highlight-casing", "risk-highlight-src", gson.toJsonTree(halo), 10.5, 0.92),
            lineLayer("risk-highlight-line", "risk-highlight-src", arr("coalesce", arr("get", "color"), "#EF4444"), 6.2, 0.98),
            lineLayer("freehand-line", "freehand-src", gson.toJsonTree(RoutePalette.FREEHAND), 4.2, 0.95),
            JsonObject().apply {
                addProperty("id", "cues-layer")
                addProperty("type", "symbol")
                addProperty("source", "cues-src")
                add("layout", JsonObject().apply {
                    add("icon-image", arr("get", "icon"))
                    addProperty("icon-allow-overlap", true)
                    addProperty("icon-ignore-placement", false)
                    addProperty("icon-padding", 3)
                    addProperty("icon-anchor", "center")
                })
            },
            JsonObject().apply {
                addProperty("id", "cue-bubbles")
                addProperty("type", "symbol")
                addProperty("source", "cues-src")
                add("layout", JsonObject().apply {
                    addProperty("visibility", "none")
                    add("icon-image", arr("get", "bubble"))
                    addProperty("icon-allow-overlap", false)
                    addProperty("icon-ignore-placement", false)
                    addProperty("icon-anchor", "bottom")
                    add("icon-offset", arr(0, -13))
                    addProperty("icon-padding", 3)
                })
            },
            JsonObject().apply {
                addProperty("id", "pins-layer")
                addProperty("type", "symbol")
                addProperty("source", "pins-src")
                add("layout", JsonObject().apply {
                    add("icon-image", arr("get", "icon"))
                    addProperty("icon-allow-overlap", true)
                    addProperty("icon-ignore-placement", false)
                    addProperty("icon-padding", 3)
                    addProperty("icon-anchor", "center")
                })
            },
            JsonObject().apply {
                addProperty("id", "cursor-layer")
                addProperty("type", "symbol")
                addProperty("source", "cursor-src")
                add("layout", JsonObject().apply {
                    addProperty("icon-image", "pin-cursor")
                    addProperty("icon-allow-overlap", true)
                    addProperty("icon-ignore-placement", false)
                    addProperty("icon-padding", 3)
                    addProperty("icon-anchor", "center")
                })
            }
        )
    }

}
