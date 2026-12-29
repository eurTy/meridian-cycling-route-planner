package cn.meridian.pocket

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.URI
import kotlin.math.*

internal const val BUILDINGS_3D = "building-3d"
internal const val PERSPECTIVE_PITCH = 48.0
internal fun isPerspective(pitch: Double) = pitch > 0.5
internal fun showOrientation(bearing: Double, tilted: Boolean) =
    tilted || abs(MapViewport.normalizeBearing(bearing)) > 1.0

/** Constrain the horizon on wide views without raising a user-selected lower pitch. */
internal fun maxMapPitch(zoom: Double): Double = when {
    zoom <= 6.0 -> 15.0
    zoom < 9.0 -> 15.0 + (zoom - 6.0) * (10.0 / 3.0)
    zoom < 11.0 -> 25.0 + (zoom - 9.0) * 5.5
    zoom < 13.0 -> 36.0 + (zoom - 11.0) * 6.0
    else -> PERSPECTIVE_PITCH
}

/** Use the current OpenMapTiles vector source only. Flat footprints remain
 * available if a feature has no usable height or the camera is overhead. */
private fun MapStyles.vectorLayers(style: JsonObject, opts: MapStyleOptions): List<JsonObject> {
    val base = localizeAndSanitizeLayers(style.getAsJsonArray("layers"), opts.useWithinExpression, opts.inChinaRegion)
    if (opts.dark) darkCartography(base)
    val source = style.getAsJsonObject("sources")?.getAsJsonObject("openmaptiles")
    if (source?.get("type")?.asString != "vector") return base
    val layers = base.filterNot { it["id"]?.asString == BUILDINGS_3D }.toMutableList()
    val footprint = layers.indexOfLast {
        it["type"]?.asString == "fill" && it["source"]?.asString == "openmaptiles" &&
            it["source-layer"]?.asString == "building"
    }
    if (footprint < 0) return layers
    // Liberty originally replaces its flat footprint at z14 with an always-on extrusion.
    layers[footprint].remove("maxzoom")
    val height = arr("to-number", arr("get", "render_height"), 0)
    val bottom = arr("to-number", arr("get", "render_min_height"), 0)
    layers.add(footprint + 1, JsonObject().apply {
        addProperty("id", BUILDINGS_3D)
        addProperty("type", "fill-extrusion")
        addProperty("source", "openmaptiles")
        addProperty("source-layer", "building")
        addProperty("minzoom", 14)
        add("filter", arr("all", arr("!", arr("has", "hide_3d")), arr(">", height, 0)))
        add("layout", JsonObject().apply { addProperty("visibility", "none") })
        add("paint", JsonObject().apply {
            add("fill-extrusion-height", height)
            add("fill-extrusion-base", arr("max", 0, arr("min", height, bottom)))
            addProperty("fill-extrusion-color", if (opts.dark) "#536878" else "#d8d1c6")
            addProperty("fill-extrusion-opacity", 0.78)
        })
    })
    return layers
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

private fun MapStyles.assemble(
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
fun MapStyles.buildStyleJson(opts: MapStyleOptions, loadBaseStyle: (String) -> String): String {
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
            if(opts.dark)darkCartography(localized)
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
            val localized = vectorLayers(positron, opts)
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
            val layers = insertBeforeWater(insertBeforeFirstSymbol(localized, extra), terrainLayers(sources, opts)) + overlays
            return assemble(sources, layers, positron.get("sprite"), positron.get("glyphs"))
        }

        BasemapId.CYCLOSM -> {
            val bright = JsonParser.parseString(loadBaseStyle("bright")).asJsonObject
            val localized = vectorLayers(bright, opts)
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
            addOverlaySources(sources, opts)
            val withCycle = insertBeforeFirstSymbol(localized, cycleExtra)
            val withTerrain = insertBeforeWater(withCycle, terrainLayers(sources, opts))
            return assemble(sources, withTerrain + overlays, bright.get("sprite"), bright.get("glyphs"))
        }

        BasemapId.OSM -> {
            val liberty = JsonParser.parseString(loadBaseStyle("liberty")).asJsonObject
            val localized = vectorLayers(liberty, opts)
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
            val layers = insertBeforeWater(insertBeforeFirstSymbol(localized, heatLayers), terrainLayers(sources, opts)) + overlays
            return assemble(sources, layers, liberty.get("sprite"), liberty.get("glyphs"))
        }
    }
}

/**
 * Self-contained offline fallback style backed by bundled `asset://nanchang.geojson`
 * with identical route/alternative/dash/preview source IDs and strategy palette layers.
 */
fun MapStyles.buildOfflineFallbackStyle(rawOfflineStyleJson: String, opts: MapStyleOptions): String {
    val obj = JsonParser.parseString(rawOfflineStyleJson).asJsonObject
    obj.remove("sprite")
    val sources = obj.getAsJsonObject("sources")
    for (name in listOf("route", "alternative", "preview", "nogos-src", "risk-highlight-src", "freehand-src", "cues-src", "pins-src", "cursor-src")) {
        sources.add(name, emptyGeoJsonSource())
    }
    val layers = obj.getAsJsonArray("layers")
    val kept = JsonArray()
    for (el in layers) {
        val l = el.asJsonObject
        val id = l.get("id")?.asString.orEmpty()
        if (id in setOf(
                "alternative-halo", "alternative-line", "route-halo", "route-line", "preview-halo", "preview-line",
                "nogos-fill", "nogos-line", "risk-highlight-casing", "risk-highlight-line", "freehand-line", "cues-layer", "cue-bubbles",
                "offline-pin-text", "pins-layer", "cursor-layer"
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
    if(sources.has("offline")){
        sources.add("offline-pin-names",emptyGeoJsonSource())
        kept.add(JsonObject().apply {
            addProperty("id","offline-pin-text")
            addProperty("type","symbol")
            addProperty("source","offline-pin-names")
            add("layout",JsonObject().apply {
                addProperty("visibility","none")
                add("icon-image",arr("get","labelIcon"))
                addProperty("icon-anchor","top")
                add("icon-offset",arr(0,17))
                addProperty("icon-padding",4)
                addProperty("icon-allow-overlap",false)
                addProperty("icon-ignore-placement",false)
            })
        })
    }
    routeOverlayLayers(opts).forEach(kept::add)
    obj.add("layers", kept)
    return gson.toJson(obj)
}

fun MapStyles.localizedSymbolLayerIds(rawBaseStyleJson: String): List<String> {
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


private fun MapStyles.terrainLayers(sources: JsonObject, opts: MapStyleOptions): List<JsonObject> {
    val terrainLayers = if (opts.hillshade) {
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

    if (!opts.showContours) return terrainLayers
    sources.add("terrain-contours", emptyGeoJsonSource())
    return terrainLayers + JsonObject().apply {
        addProperty("id", "terrain-contour-lines")
        addProperty("type", "line")
        addProperty("source", "terrain-contours")
        addProperty("minzoom", 10)
        add("paint", JsonObject().apply {
            addProperty("line-color", if (opts.dark) "#886748" else "#85613D")
            addProperty("line-width", 0.85)
            addProperty("line-opacity", 0.52)
        })
    }
}

fun MapStyles.restoreOfflineVectors(cached: String, opts: MapStyleOptions): String {
    val style = JsonParser.parseString(buildOfflineFallbackStyle(cached, opts)).asJsonObject
    val local = vectorLayers(style, opts.copy(useWithinExpression = false))
    style.add("layers", JsonArray().apply { local.forEach(::add) })
    return gson.toJson(style)
}

private fun darkCartography(layers:List<JsonObject>){
    for(layer in layers){
        val paint=layer.getAsJsonObject("paint") ?: continue
        val source=layer["source-layer"]?.asString
        val id=layer["id"]?.asString.orEmpty()
        when(layer["type"]?.asString){
            "background"->paint.addProperty("background-color","#17252b")
            "fill"-> {
                val fill=when(source) {
                    "water"->"#173a50"
                    "building"->"#33424c"
                    "aeroway"->"#374951"
                    "park","landcover"->"#213c37"
                    "landuse"->if(id.contains("residential"))"#243238" else "#2a3d3d"
                    "transportation"->"#35454a"
                    else->continue
                }
                paint.addProperty("fill-color",fill)
                if(paint.has("fill-outline-color"))paint.addProperty("fill-outline-color","#314345")
            }
            "line"-> {
                val color=when(source){
                    "transportation"->when {
                        "casing" in id->"#19262c"
                        "rail" in id->"#45565b"
                        "motorway" in id || "primary" in id || "trunk" in id->"#8a8061"
                        "secondary" in id->"#687579"
                        else->"#4c5e65"
                    }
                    "waterway"->"#265369"
                    "boundary"->"#516169"
                    "park"->"#34514b"
                    "aeroway"->"#4d585f"
                    else->continue
                }
                paint.addProperty("line-color",color)
            }
            "symbol"->if(layer.getAsJsonObject("layout")?.has("text-field")==true){
                paint.addProperty("text-color","#d9e8eb")
                paint.addProperty("text-halo-color","#1a2831")
                paint.addProperty("text-halo-width",1.2)
            }
        }
    }
}
