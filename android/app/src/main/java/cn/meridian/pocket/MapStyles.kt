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
    val inChinaRegion: Boolean = true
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

    private val gson = Gson()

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

    fun resolveLocalizedFeatureName(props: Map<String, String?>, inChina: Boolean): String {
        fun g(k: String) = props[k]?.trim().orEmpty()
        return if (inChina) {
            g("name:zh-Hans").ifEmpty { g("name:zh") }.ifEmpty { g("name") }
        } else {
            g("name:zh-Hans").ifEmpty { g("name:zh") }.ifEmpty { g("name:en") }
                .ifEmpty { g("name:latin") }.ifEmpty { g("name:ja-Latn") }
        }
    }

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

    fun localizedNameExpressionForRegion(inChina: Boolean): JsonArray =
        if (inChina) {
            arr("coalesce", arr("get", "name:zh-Hans"), arr("get", "name:zh"), arr("get", "name"), "")
        } else {
            arr(
                "coalesce",
                arr("get", "name:zh-Hans"),
                arr("get", "name:zh"),
                arr("get", "name:en"),
                arr("get", "name:latin"),
                arr("get", "name:ja-Latn"),
                ""
            )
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

    private fun arr(vararg items: Any): JsonArray = JsonArray().apply {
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

    private fun emptyFeatureCollection(): JsonObject = JsonObject().apply {
        addProperty("type", "FeatureCollection")
        add("features", JsonArray())
    }

    private fun emptyGeoJsonSource(): JsonObject = JsonObject().apply {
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

    private fun localizeAndSanitizeLayers(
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
                    layer.get("id")?.asString?.let { localizedIdsOut?.add(it) }
                }
            }
            out.add(layer)
        }
        return out
    }

    private fun addOverlaySources(sources: JsonObject, opts: MapStyleOptions) {
        for (name in listOf("alternative", "dash", "route-ridden", "route", "preview", "nogos-src", "risk-highlight-src", "freehand-src", "cues-src", "pins-src", "cursor-src", "rider-acc-src", "rider-src")) {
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

    private fun heatmapLayers(opts: MapStyleOptions): List<JsonObject> {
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

    private fun routeOverlayLayers(opts: MapStyleOptions): List<JsonObject> {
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
            lineLayer("alternative-line", "dash", gson.toJsonTree(altColor), 3.8, 1.0, altVis),
            lineLayer("route-ridden-line", "route-ridden", gson.toJsonTree("#64748B"), 4.8, 0.50),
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
                    addProperty("icon-ignore-placement", true)
                    addProperty("icon-anchor", "center")
                })
            },
            JsonObject().apply {
                addProperty("id", "pins-layer")
                addProperty("type", "symbol")
                addProperty("source", "pins-src")
                add("layout", JsonObject().apply {
                    add("icon-image", arr("get", "icon"))
                    addProperty("icon-allow-overlap", true)
                    addProperty("icon-ignore-placement", true)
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
                    addProperty("icon-ignore-placement", true)
                    addProperty("icon-anchor", "center")
                })
            },
            JsonObject().apply {
                addProperty("id", "rider-acc-fill")
                addProperty("type", "fill")
                addProperty("source", "rider-acc-src")
                add("paint", JsonObject().apply {
                    addProperty("fill-color", "#3B82F6")
                    addProperty("fill-opacity", 0.16)
                })
            },
            lineLayer("rider-acc-line", "rider-acc-src", gson.toJsonTree("#3B82F6"), 1.2, 0.38),
            JsonObject().apply {
                addProperty("id", "rider-layer")
                addProperty("type", "symbol")
                addProperty("source", "rider-src")
                add("layout", JsonObject().apply {
                    add("icon-image", arr("get", "icon"))
                    add("icon-rotate", arr("coalesce", arr("get", "bearing"), 0))
                    addProperty("icon-rotation-alignment", "map")
                    addProperty("icon-allow-overlap", true)
                    addProperty("icon-ignore-placement", true)
                    addProperty("icon-anchor", "center")
                })
            }
        )
    }

    private fun insertBeforeFirstSymbol(base: List<JsonObject>, extra: List<JsonObject>): List<JsonObject> {
        if (extra.isEmpty()) return base
        val idx = base.indexOfFirst { it.get("type")?.asString == "symbol" }
        if (idx < 0) return base + extra
        return base.subList(0, idx) + extra + base.subList(idx, base.size)
    }

    private fun insertBeforeWater(base: List<JsonObject>, extra: List<JsonObject>): List<JsonObject> {
        if (extra.isEmpty()) return base
        val idx = base.indexOfFirst {
            val sl = it.get("source-layer")?.asString
            sl == "waterway" || sl == "water"
        }
        if (idx < 0) return base + extra
        return base.subList(0, idx) + extra + base.subList(idx, base.size)
    }

    private fun assemble(
        sources: JsonObject,
        layers: List<JsonObject>,
        sprite: JsonElement? = null,
        glyphs: JsonElement? = null
    ): String {
        val style = JsonObject().apply {
            addProperty("version", 8)
            if (sprite != null && !sprite.isJsonNull) add("sprite", sprite)
            if (glyphs != null && !glyphs.isJsonNull) add("glyphs", glyphs)
            add("sources", sources)
            add("layers", JsonArray().apply { layers.forEach(::add) })
        }
        return gson.toJson(style)
    }

    /**
     * Build the full MapLibre style JSON for the selected basemap.
     * `loadBaseStyle` receives one of `"liberty"`, `"bright"`, or `"positron"` and returns
     * the raw JSON text from `assets/styles/<name>.json`.
     */
    fun buildStyleJson(opts: MapStyleOptions, loadBaseStyle: (String) -> String): String {
        val sources = JsonObject()
        val overlays = routeOverlayLayers(opts)
        val heatLayers = heatmapLayers(opts)

        when (opts.basemap) {
            BasemapId.AMAP_ROAD -> {
                sources.add("amap-road-src", JsonObject().apply {
                    addProperty("type", "raster")
                    add("tiles", JsonArray().apply { AMAP_TILES.forEach(::add) })
                    addProperty("tileSize", 256)
                    addProperty("maxzoom", 18)
                })
                addOverlaySources(sources, opts)
                val layers = mutableListOf(
                    JsonObject().apply {
                        addProperty("id", "bg")
                        addProperty("type", "background")
                        add("paint", JsonObject().apply {
                            addProperty("background-color", if (opts.dark) "#0f172a" else "#f1f5f9")
                        })
                    },
                    JsonObject().apply {
                        addProperty("id", "raster-amap-road")
                        addProperty("type", "raster")
                        addProperty("source", "amap-road-src")
                        if (opts.dark) {
                            add("paint", JsonObject().apply {
                                addProperty("raster-brightness-max", 0.72)
                                addProperty("raster-contrast", 0.08)
                                addProperty("raster-saturation", -0.25)
                            })
                        }
                    }
                )
                layers += heatLayers
                layers += overlays
                return assemble(sources, layers)
            }

            BasemapId.CUSTOM -> {
                val tile = if (isValidHttpsXyzUrl(opts.customTileUrl)) opts.customTileUrl.trim() else DEFAULT_CUSTOM_OSM
                sources.add("custom-raster-src", JsonObject().apply {
                    addProperty("type", "raster")
                    add("tiles", JsonArray().apply { add(tile) })
                    addProperty("tileSize", 256)
                    addProperty("maxzoom", 19)
                })
                addOverlaySources(sources, opts)
                val layers = mutableListOf(
                    JsonObject().apply {
                        addProperty("id", "bg")
                        addProperty("type", "background")
                        add("paint", JsonObject().apply {
                            addProperty("background-color", if (opts.dark) "#0f172a" else "#1e293b")
                        })
                    },
                    JsonObject().apply {
                        addProperty("id", "raster-custom")
                        addProperty("type", "raster")
                        addProperty("source", "custom-raster-src")
                    }
                )
                layers += heatLayers
                layers += overlays
                return assemble(sources, layers)
            }

            BasemapId.ESRI_SAT -> {
                val bright = JsonParser.parseString(loadBaseStyle("bright")).asJsonObject
                val localized = localizeAndSanitizeLayers(bright.getAsJsonArray("layers"), opts.useWithinExpression, opts.inChinaRegion)
                val satOverlays = mutableListOf<JsonObject>()
                for (layer in localized) {
                    val type = layer.get("type")?.asString
                    val sl = layer.get("source-layer")?.asString
                    if (type == "line" && sl == "transportation") {
                        val idLower = layer.get("id")?.asString.orEmpty().lowercase()
                        if ("casing" in idLower || "rail" in idLower) continue
                        val paint = layer.getAsJsonObject("paint") ?: JsonObject().also { layer.add("paint", it) }
                        when {
                            "motorway" in idLower || "trunk" in idLower -> {
                                paint.addProperty("line-color", "#f97316")
                                paint.addProperty("line-opacity", 0.82)
                            }
                            "primary" in idLower -> {
                                paint.addProperty("line-color", "#fb923c")
                                paint.addProperty("line-opacity", 0.78)
                            }
                            "secondary" in idLower || "tertiary" in idLower -> {
                                paint.addProperty("line-color", "#fde047")
                                paint.addProperty("line-opacity", 0.65)
                            }
                            else -> {
                                paint.addProperty("line-color", "#f8fafc")
                                paint.addProperty("line-opacity", 0.42)
                            }
                        }
                        satOverlays += layer
                    } else if (type == "line" && sl == "boundary") {
                        val paint = layer.getAsJsonObject("paint") ?: JsonObject().also { layer.add("paint", it) }
                        paint.addProperty("line-color", "#fde047")
                        paint.addProperty("line-opacity", 0.85)
                        satOverlays += layer
                    } else if (type == "symbol") {
                        val paint = layer.getAsJsonObject("paint") ?: JsonObject().also { layer.add("paint", it) }
                        val layout = layer.getAsJsonObject("layout")
                        if (paint.has("text-color") || layout?.has("text-field") == true) {
                            paint.addProperty(
                                "text-color",
                                if (sl == "water_name" || sl == "waterway") "#93c5fd" else "#f8fafc"
                            )
                            paint.addProperty("text-halo-color", "#0f172a")
                            paint.addProperty("text-halo-width", 1.8)
                        }
                        satOverlays += layer
                    }
                }
                sources.add("esri-imagery-src", JsonObject().apply {
                    addProperty("type", "raster")
                    add("tiles", JsonArray().apply { add(ESRI_WORLD_IMAGERY) })
                    addProperty("tileSize", 256)
                    addProperty("maxzoom", 18)
                })
                sources.add("openmaptiles", bright.getAsJsonObject("sources").get("openmaptiles").deepCopy())
                addOverlaySources(sources, opts)
                val layers = mutableListOf(JsonObject().apply {
                    addProperty("id", "bg")
                    addProperty("type", "background")
                    add("paint", JsonObject().apply { addProperty("background-color", "#0f172a") })
                }, JsonObject().apply {
                    addProperty("id", "raster-esri-sat")
                    addProperty("type", "raster")
                    addProperty("source", "esri-imagery-src")
                })
                layers += insertBeforeFirstSymbol(satOverlays, heatLayers)
                layers += overlays
                return assemble(sources, layers, bright.get("sprite"), bright.get("glyphs"))
            }

            BasemapId.STRAVA_HEATMAP -> {
                val positron = JsonParser.parseString(loadBaseStyle("positron")).asJsonObject
                val localized = localizeAndSanitizeLayers(positron.getAsJsonArray("layers"), opts.useWithinExpression, opts.inChinaRegion)
                for (layer in localized) {
                    val id = layer.get("id")?.asString
                    if (id == "water" && layer.get("type")?.asString == "fill") {
                        layer.getAsJsonObject("paint")?.addProperty("fill-color", if (opts.dark) "#1b3b5a" else "#7ec0ee")
                    } else if (id == "park" && layer.get("type")?.asString == "fill") {
                        layer.getAsJsonObject("paint")?.apply {
                            addProperty("fill-color", if (opts.dark) "#1f3a31" else "#cdebb0")
                            addProperty("fill-opacity", 0.8)
                        }
                    } else if (opts.dark && id == "background") {
                        layer.getAsJsonObject("paint")?.addProperty("background-color", "#141920")
                    }
                }
                val extra = mutableListOf(JsonObject().apply {
                    addProperty("id", "strava-cycleway-highlight")
                    addProperty("type", "line")
                    addProperty("source", "openmaptiles")
                    addProperty("source-layer", "transportation")
                    addProperty("minzoom", 11)
                    add("filter", arr("any", arr("==", arr("get", "subclass"), "cycleway"), arr("==", arr("get", "bicycle"), "designated")))
                    add("layout", JsonObject().apply {
                        addProperty("line-cap", "round")
                        addProperty("line-join", "round")
                    })
                    add("paint", JsonObject().apply {
                        addProperty("line-color", "#16a34a")
                        add("line-width", arr("interpolate", arr("linear"), arr("zoom"), 11, 1.2, 16, 3.2))
                        addProperty("line-opacity", 0.82)
                    })
                })
                extra += heatLayers
                for ((k, v) in positron.getAsJsonObject("sources").entrySet()) {
                    sources.add(k, v.deepCopy())
                }
                addOverlaySources(sources, opts)
                val layers = insertBeforeFirstSymbol(localized, extra) + overlays
                return assemble(sources, layers, positron.get("sprite"), positron.get("glyphs"))
            }

            BasemapId.CYCLOSM -> {
                val bright = JsonParser.parseString(loadBaseStyle("bright")).asJsonObject
                val localized = localizeAndSanitizeLayers(bright.getAsJsonArray("layers"), opts.useWithinExpression, opts.inChinaRegion)
                val cycleExtra = mutableListOf(JsonObject().apply {
                    addProperty("id", "cyclosm-dedicated-cycleway")
                    addProperty("type", "line")
                    addProperty("source", "openmaptiles")
                    addProperty("source-layer", "transportation")
                    addProperty("minzoom", 10)
                    add("filter", arr(
                        "any",
                        arr("==", arr("get", "subclass"), "cycleway"),
                        arr("==", arr("get", "bicycle"), "designated"),
                        arr("==", arr("get", "class"), "track")
                    ))
                    add("layout", JsonObject().apply {
                        addProperty("line-cap", "round")
                        addProperty("line-join", "round")
                    })
                    add("paint", JsonObject().apply {
                        add("line-color", arr(
                            "case",
                            arr("any", arr("==", arr("get", "subclass"), "cycleway"), arr("==", arr("get", "bicycle"), "designated")),
                            "#0284c7",
                            "#16a34a"
                        ))
                        add("line-width", arr("interpolate", arr("linear"), arr("zoom"), 10, 1.4, 16, 4.2))
                        add("line-dasharray", arr(2, 1))
                    })
                })
                cycleExtra += heatLayers
                for ((k, v) in bright.getAsJsonObject("sources").entrySet()) {
                    sources.add(k, v.deepCopy())
                }
                val terrainLayers = if (opts.showContours) {
                    sources.add("terrain-dem", JsonObject().apply {
                        addProperty("type", "raster-dem")
                        add("tiles", JsonArray().apply { add(TERRARIUM_DEM) })
                        addProperty("encoding", "terrarium")
                        addProperty("tileSize", 256)
                        addProperty("maxzoom", 14)
                    })
                    listOf(JsonObject().apply {
                        addProperty("id", "terrain-hillshade")
                        addProperty("type", "hillshade")
                        addProperty("source", "terrain-dem")
                        addProperty("minzoom", 6)
                        add("paint", JsonObject().apply {
                            addProperty("hillshade-exaggeration", 0.30)
                            addProperty("hillshade-shadow-color", "#3f3528")
                            addProperty("hillshade-highlight-color", "#ffffff")
                            addProperty("hillshade-accent-color", "#524434")
                        })
                    })
                } else emptyList()
                addOverlaySources(sources, opts)
                val withCycle = insertBeforeFirstSymbol(localized, cycleExtra)
                val withTerrain = insertBeforeWater(withCycle, terrainLayers)
                return assemble(sources, withTerrain + overlays, bright.get("sprite"), bright.get("glyphs"))
            }

            BasemapId.OSM -> {
                val liberty = JsonParser.parseString(loadBaseStyle("liberty")).asJsonObject
                val localized = localizeAndSanitizeLayers(liberty.getAsJsonArray("layers"), opts.useWithinExpression, opts.inChinaRegion)
                if (opts.dark) {
                    for (layer in localized) {
                        val id = layer.get("id")?.asString
                        if (id == "background") layer.getAsJsonObject("paint")?.addProperty("background-color", "#141a21")
                        else if (id == "water" && layer.get("type")?.asString == "fill") {
                            layer.getAsJsonObject("paint")?.addProperty("fill-color", "#1a354f")
                        }
                    }
                }
                for ((k, v) in liberty.getAsJsonObject("sources").entrySet()) {
                    sources.add(k, v.deepCopy())
                }
                addOverlaySources(sources, opts)
                val layers = insertBeforeFirstSymbol(localized, heatLayers) + overlays
                return assemble(sources, layers, liberty.get("sprite"), liberty.get("glyphs"))
            }
        }
    }

    /**
     * Self-contained offline fallback style backed by bundled `asset://nanchang.geojson`
     * with identical route/alternative/dash/preview source IDs and strategy palette layers.
     */
    fun buildOfflineFallbackStyle(rawOfflineStyleJson: String, opts: MapStyleOptions): String {
        val obj = JsonParser.parseString(rawOfflineStyleJson).asJsonObject
        val sources = obj.getAsJsonObject("sources")
        for (name in listOf("route-ridden", "nogos-src", "risk-highlight-src", "freehand-src", "cues-src", "pins-src", "cursor-src", "rider-acc-src", "rider-src")) {
            if (!sources.has(name)) sources.add(name, emptyGeoJsonSource())
        }
        val layers = obj.getAsJsonArray("layers")
        val kept = JsonArray()
        for (el in layers) {
            val l = el.asJsonObject
            val id = l.get("id")?.asString.orEmpty()
            if (id in setOf(
                    "alternative-halo", "alternative-line", "route-ridden-line", "route-halo", "route-line", "preview-halo", "preview-line",
                    "nogos-fill", "nogos-line", "risk-highlight-casing", "risk-highlight-line", "freehand-line", "cues-layer",
                    "pins-layer", "cursor-layer", "rider-acc-fill", "rider-acc-line", "rider-layer"
                )
            ) {
                continue
            }
            kept.add(l)
        }
        if (opts.dark) {
            fun recolor(id: String, prop: String, hex: String) {
                for (el in kept) {
                    val l = el.asJsonObject
                    if (l.get("id")?.asString == id) {
                        l.getAsJsonObject("paint")?.addProperty(prop, hex)
                    }
                }
            }
            recolor("paper", "background-color", "#151e26")
            recolor("park", "fill-color", "#203e35")
            recolor("shops", "fill-color", "#2a2b30")
            recolor("campus", "fill-color", "#362b36")
            recolor("water", "fill-color", "#164761")
            recolor("river", "line-color", "#17465c")
            recolor("rail", "line-color", "#737883")
            recolor("road-case", "line-color", "#222d36")
            recolor("road", "line-color", "#435261")
            recolor("under", "line-color", "#3e4549")
            recolor("secondary-case", "line-color", "#26303a")
            recolor("secondary", "line-color", "#646556")
            recolor("primary-case", "line-color", "#34383e")
            recolor("primary", "line-color", "#887552")
        }
        routeOverlayLayers(opts).forEach(kept::add)
        obj.add("layers", kept)
        return gson.toJson(obj)
    }

    fun localizedSymbolLayerIds(rawBaseStyleJson: String): List<String> {
        val obj = JsonParser.parseString(rawBaseStyleJson).asJsonObject
        val out = mutableListOf<String>()
        for (el in obj.getAsJsonArray("layers")) {
            val layer = el.asJsonObject
            if (layer.get("type")?.asString == "symbol") {
                val tf = layer.getAsJsonObject("layout")?.get("text-field")
                if (tf != null && tf.toString().contains("\"name")) {
                    layer.get("id")?.asString?.let(out::add)
                }
            }
        }
        return out
    }

    /** Builds GeoJSON for MapLibre native bitmap `pins-layer` (works on all 6 basemaps + offline with zero glyphs dependency). */
    fun buildPinsGeoJson(
        pins: List<Pin>,
        crs: MapCrs,
        draggedIndex: Int = -1,
        draggedPoint: Place? = null,
        showBends: Boolean = true
    ): String {
        val features = JsonArray()
        var viaNum = 0
        for (i in pins.indices) {
            val pin = pins[i]
            if (pin.shape && !showBends) continue
            val p = (if (i == draggedIndex && draggedPoint != null) draggedPoint else pin.point).toDisplay(crs)
            val icon = when {
                pin.shape -> "pin-bend"
                i == 0 -> "pin-start"
                i == pins.lastIndex -> "pin-end"
                else -> "pin-via-${++viaNum}"
            }
            features.add(JsonObject().apply {
                addProperty("type", "Feature")
                add("properties", JsonObject().apply {
                    addProperty("icon", icon)
                    addProperty("index", i)
                    addProperty("shape", pin.shape)
                })
                add("geometry", JsonObject().apply {
                    addProperty("type", "Point")
                    add("coordinates", JsonArray().apply { add(p.lon); add(p.lat) })
                })
            })
        }
        return gson.toJson(JsonObject().apply {
            addProperty("type", "FeatureCollection")
            add("features", features)
        })
    }

    fun buildCursorGeoJson(point: Place?, crs: MapCrs): String {
        val features = JsonArray()
        if (point != null) {
            val p = point.toDisplay(crs)
            features.add(JsonObject().apply {
                addProperty("type", "Feature")
                add("properties", JsonObject())
                add("geometry", JsonObject().apply {
                    addProperty("type", "Point")
                    add("coordinates", JsonArray().apply { add(p.lon); add(p.lat) })
                })
            })
        }
        return gson.toJson(JsonObject().apply {
            addProperty("type", "FeatureCollection")
            add("features", features)
        })
    }

    fun buildNogosGeoJson(nogos: List<AvoidPoint>, crs: MapCrs): String {
        val features = JsonArray()
        for (nogo in nogos) {
            val ring = JsonArray()
            for (pt in nogoCirclePolygon(nogo.point, nogo.radiusM, 32)) {
                val d = pt.toDisplay(crs)
                ring.add(JsonArray().apply { add(d.lon); add(d.lat) })
            }
            features.add(JsonObject().apply {
                addProperty("type", "Feature")
                add("properties", JsonObject().apply { addProperty("id", nogo.id) })
                add("geometry", JsonObject().apply {
                    addProperty("type", "Polygon")
                    add("coordinates", JsonArray().apply { add(ring) })
                })
            })
        }
        return gson.toJson(JsonObject().apply {
            addProperty("type", "FeatureCollection")
            add("features", features)
        })
    }

    fun buildRiskHighlightGeoJson(track: Track?, risk: RouteRisk?, crs: MapCrs): String {
        val features = JsonArray()
        if (track != null && risk != null && track.nodes.size >= 2) {
            val lo = risk.startIdx.coerceIn(0, track.nodes.lastIndex)
            val hi = risk.endIdx.coerceIn(lo, track.nodes.lastIndex)
            if (hi > lo) {
                val coords = JsonArray()
                for (i in lo..hi) {
                    val d = track.nodes[i].toDisplay(crs)
                    coords.add(JsonArray().apply { add(d.lon); add(d.lat) })
                }
                val color = when {
                    risk.access == "prohibited" || risk.kind == "contraflow" -> "#DC2626"
                    risk.kind == "steep" -> "#EA580C"
                    risk.kind == "ferry" -> "#0891B2"
                    risk.kind == "direct" -> "#EC4899"
                    else -> "#D97706"
                }
                features.add(JsonObject().apply {
                    addProperty("type", "Feature")
                    add("properties", JsonObject().apply { addProperty("color", color) })
                    add("geometry", JsonObject().apply {
                        addProperty("type", "LineString")
                        add("coordinates", coords)
                    })
                })
            }
        }
        return gson.toJson(JsonObject().apply {
            addProperty("type", "FeatureCollection")
            add("features", features)
        })
    }

    fun buildFreehandGeoJson(points: List<Place>, crs: MapCrs): String {
        val features = JsonArray()
        if (points.size >= 2) {
            val coords = JsonArray()
            for (pt in points) {
                val d = pt.toDisplay(crs)
                coords.add(JsonArray().apply { add(d.lon); add(d.lat) })
            }
            features.add(JsonObject().apply {
                addProperty("type", "Feature")
                add("properties", JsonObject())
                add("geometry", JsonObject().apply {
                    addProperty("type", "LineString")
                    add("coordinates", coords)
                })
            })
        }
        return gson.toJson(JsonObject().apply {
            addProperty("type", "FeatureCollection")
            add("features", features)
        })
    }

    fun buildCuesGeoJson(cues: List<CuePoint>, crs: MapCrs): String {
        val features = JsonArray()
        for (cp in cues) {
            val d = cp.point.toDisplay(crs)
            features.add(JsonObject().apply {
                addProperty("type", "Feature")
                add("properties", JsonObject().apply {
                    addProperty("id", cp.id)
                    addProperty("icon", "cue-${cp.kind.wireId}")
                })
                add("geometry", JsonObject().apply {
                    addProperty("type", "Point")
                    add("coordinates", JsonArray().apply { add(d.lon); add(d.lat) })
                })
            })
        }
        return gson.toJson(JsonObject().apply {
            addProperty("type", "FeatureCollection")
            add("features", features)
        })
    }

    fun buildSimpleLineGeoJson(points: List<Place>, crs: MapCrs, color: String? = null): String {
        val features = JsonArray()
        if (points.size >= 2) {
            val coords = JsonArray()
            for (pt in points) {
                val d = pt.toDisplay(crs)
                coords.add(JsonArray().apply { add(d.lon); add(d.lat) })
            }
            features.add(JsonObject().apply {
                addProperty("type", "Feature")
                add("properties", JsonObject().apply {
                    if (!color.isNullOrBlank()) addProperty("color", color)
                })
                add("geometry", JsonObject().apply {
                    addProperty("type", "LineString")
                    add("coordinates", coords)
                })
            })
        }
        return gson.toJson(JsonObject().apply {
            addProperty("type", "FeatureCollection")
            add("features", features)
        })
    }

    fun buildRiderGeoJson(fix: RiderFix?, crs: MapCrs): String {
        val features = JsonArray()
        if (fix != null) {
            val d = Place(fix.lonWgs84, fix.latWgs84).toDisplay(crs)
            val moving = fix.bearingDeg != null && fix.bearingDeg.isFinite() && (fix.speedMps ?: 0f) >= 1.2f
            features.add(JsonObject().apply {
                addProperty("type", "Feature")
                add("properties", JsonObject().apply {
                    addProperty("icon", if (moving) "rider-arrow" else "rider-dot")
                    addProperty("bearing", if (moving) fix.bearingDeg!!.toDouble() else 0.0)
                })
                add("geometry", JsonObject().apply {
                    addProperty("type", "Point")
                    add("coordinates", JsonArray().apply { add(d.lon); add(d.lat) })
                })
            })
        }
        return gson.toJson(JsonObject().apply {
            addProperty("type", "FeatureCollection")
            add("features", features)
        })
    }

    fun buildRiderAccuracyGeoJson(fix: RiderFix?, crs: MapCrs): String {
        val features = JsonArray()
        if (fix != null && fix.source != FixSource.MANUAL && fix.accuracyM in 4f..120f) {
            val rLat = fix.accuracyM / 111_320.0
            val rLon = rLat / cos(Math.toRadians(fix.latWgs84)).coerceAtLeast(0.1)
            val ring = JsonArray()
            val steps = 28
            for (i in 0..steps) {
                val a = (i % steps) * (2.0 * PI / steps)
                val d = Place(fix.lonWgs84 + rLon * cos(a), fix.latWgs84 + rLat * sin(a)).toDisplay(crs)
                ring.add(JsonArray().apply { add(d.lon); add(d.lat) })
            }
            features.add(JsonObject().apply {
                addProperty("type", "Feature")
                add("properties", JsonObject())
                add("geometry", JsonObject().apply {
                    addProperty("type", "Polygon")
                    add("coordinates", JsonArray().apply { add(ring) })
                })
            })
        }
        return gson.toJson(JsonObject().apply {
            addProperty("type", "FeatureCollection")
            add("features", features)
        })
    }

    /**
     * Splits a Track into colored GeoJSON LineString segments by per-leg strategy
     * (`CYCLING_ROUTE_PALETTE`) and special spans (`ferry` / `direct`).
     */
    fun buildRouteSegmentsGeoJson(plan: Plan, track: Track, crs: MapCrs): String {
        data class Seg(val start: Int, val end: Int, val color: String)
        val n = track.nodes.size
        if (n < 2) return gson.toJson(emptyFeatureCollection())

        val legBounds = mutableListOf(0)
        val visible = plan.visible.map { it.point }
        if (visible.size >= 3 && plan.isMixedStrategy) {
            val hits = match(track.nodes, visible)
            for (i in 1 until hits.lastIndex) {
                val idx = hits[i].end.coerceIn(legBounds.last() + 1, n - 2)
                legBounds.add(idx)
            }
        }
        legBounds.add(n - 1)

        val edgeColors = Array(n - 1) { edgeIdx ->
            val legIdx = (0 until legBounds.lastIndex).firstOrNull {
                edgeIdx >= legBounds[it] && edgeIdx < legBounds[it + 1]
            } ?: 0
            RoutePalette.colorForStrategy(plan.modeOf(legIdx))
        }
        for (span in track.spans) {
            if (span.kind == "ferry" || span.kind == "direct") {
                val c = RoutePalette.colorForSpan(span.kind, plan.mode)
                val lo = span.start.coerceIn(0, n - 2)
                val hi = (span.end - 1).coerceIn(lo, n - 2)
                for (i in lo..hi) edgeColors[i] = c
            }
        }

        val segs = mutableListOf<Seg>()
        var s = 0
        for (i in 1 until edgeColors.size) {
            if (edgeColors[i] != edgeColors[s]) {
                segs.add(Seg(s, i, edgeColors[s]))
                s = i
            }
        }
        segs.add(Seg(s, edgeColors.size, edgeColors[s]))

        val features = JsonArray()
        for (seg in segs) {
            val coords = JsonArray()
            for (i in seg.start..seg.end) {
                val p = track.nodes[i].toDisplay(crs)
                coords.add(JsonArray().apply { add(p.lon); add(p.lat) })
            }
            features.add(JsonObject().apply {
                addProperty("type", "Feature")
                add("properties", JsonObject().apply { addProperty("color", seg.color) })
                add("geometry", JsonObject().apply {
                    addProperty("type", "LineString")
                    add("coordinates", coords)
                })
            })
        }
        return gson.toJson(JsonObject().apply {
            addProperty("type", "FeatureCollection")
            add("features", features)
        })
    }
}
