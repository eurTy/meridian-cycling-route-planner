package cn.meridian.pocket

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import kotlin.math.*

internal inline fun forEachPinIcon(pins: List<Pin>, showBends: Boolean, emit: (Int, String) -> Unit) {
    var via = 0
    for (i in pins.indices) {
        if (pins[i].shape && !showBends) continue
        emit(i, when {
            pins[i].shape -> "pin-bend"
            i == 0 -> "pin-start"
            i == pins.lastIndex -> "pin-end"
            else -> "pin-via-${++via}"
        })
    }
}

fun MapStyles.buildPinsGeoJson(
    pins: List<Pin>,
    crs: MapCrs,
    draggedIndex: Int = -1,
    draggedPoint: Place? = null,
    showBends: Boolean = true
): String {
    val features = JsonArray()
    forEachPinIcon(pins, showBends) { i, icon ->
        val pin = pins[i]
        val p = (if (i == draggedIndex && draggedPoint != null) draggedPoint else pin.point).toDisplay(crs)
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

fun MapStyles.buildCursorGeoJson(point: Place?, crs: MapCrs): String {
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

fun MapStyles.buildNogosGeoJson(nogos: List<AvoidPoint>, crs: MapCrs): String {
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

fun MapStyles.buildRiskHighlightGeoJson(track: Track?, risk: RouteRisk?, crs: MapCrs): String {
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

fun MapStyles.buildFreehandGeoJson(points: List<Place>, crs: MapCrs): String {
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

fun MapStyles.buildCuesGeoJson(cues: List<CuePoint>, crs: MapCrs): String {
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

fun MapStyles.buildSimpleLineGeoJson(points: List<Place>, crs: MapCrs, color: String? = null, renderId: Long? = null): String {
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
                if (renderId!=null) addProperty("renderId",renderId)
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

/**
 * Splits a Track into colored GeoJSON LineString segments by per-leg strategy
 * (`CYCLING_ROUTE_PALETTE`) and special spans (`ferry` / `direct`).
 */
fun MapStyles.buildRouteSegmentsGeoJson(plan: Plan, track: Track, crs: MapCrs, overview: Boolean = false, renderId: Long? = null): String {
    data class Seg(val start: Int, val end: Int, val color: String)
    val n = track.nodes.size
    if (n < 2) return gson.toJson(emptyFeatureCollection())

    val legBounds = mutableListOf(0)
    val visible = plan.visible.map { it.point }
    if (visible.size >= 3 && plan.isMixedStrategy) {
        val hits = match(track.nodes, visible)
        for (i in 1 until hits.lastIndex) {
            if (legBounds.last() >= n - 2) break
            legBounds.add(hits[i].end.coerceIn(legBounds.last() + 1, n - 2))
        }
    }
    legBounds.add(n - 1)

    val modes = plan.effectiveLegModes()
    var leg = 0
    val edgeColors = Array(n - 1) { edgeIdx ->
        while (leg + 1 < legBounds.lastIndex && edgeIdx >= legBounds[leg + 1]) leg++
        RoutePalette.colorForStrategy(modes.getOrNull(leg) ?: plan.mode)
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
        val points = track.nodes.subList(seg.start, seg.end + 1)
        val budget = max(2, 2000 * (seg.end - seg.start) / (n - 1))
        for (node in if (overview && n > 2500) overviewPoints(points, budget) else points) {
            val p = node.toDisplay(crs)
            coords.add(JsonArray().apply { add(p.lon); add(p.lat) })
        }
        features.add(JsonObject().apply {
            addProperty("type", "Feature")
            add("properties", JsonObject().apply {
                addProperty("color",seg.color)
                if (renderId!=null) addProperty("renderId",renderId)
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

/** Largest-triangle sampling retains corners within each ordered bucket. Never mutates the track. */
internal fun overviewPoints(points:List<Place>, budget:Int=2000):List<Place> {
    if (points.size<=budget || points.size<=2) return points
    if (budget<=2) return listOf(points.first(),points.last())
    val buckets=budget-2
    val vertices=ArrayList<Place>(budget)
    fun start(i:Int)=1+(i.toLong()*(points.size-2)/buckets).toInt()
    vertices.add(points.first())
    for (i in 0 until buckets) {
        val lo=start(i)
        val hi=start(i+1)
        val end=if(i+1==buckets) points.size else start(i+2)
        var x=0.0
        var y=0.0
        for(j in hi until end) { x+=points[j].lon; y+=points[j].lat }
        val a=vertices.last()
        val dx=x/(end-hi)-a.lon
        val dy=y/(end-hi)-a.lat
        var best=(lo+hi-1)/2
        var area=0.0
        for(j in lo until hi){
            val b=points[j]
            val score=abs((b.lon-a.lon)*dy-(b.lat-a.lat)*dx)
            if(score>area){best=j;area=score}
        }
        vertices.add(points[best])
    }
    vertices.add(points.last())
    return vertices
}

internal data class PinLabel(val name:String,val at:Place)

internal fun offlinePinLabels(plan:Plan,places:Map<String,Address>):List<PinLabel> {
    val names=plan.cues.mapTo(mutableSetOf()){it.text.trim()}
    val labels=mutableListOf<PinLabel>()
    for(pin in plan.pins){
        if(pin.shape)continue
        val at=pin.point
        val text=sequenceOf(places[bucket(at)]?.title,pin.label,plan.portable?.regions?.get(at.pair()))
            .filterNotNull().map{it.trim()}.firstOrNull{it.any(Char::isLetter)}?.take(12) ?: continue
        if(names.add(text))labels.add(PinLabel(text,at))
        if(labels.size==64)break
    }
    return labels
}

internal fun MapStyles.pinNameFeatures(labels:List<PinLabel>):String {
    val json=emptyFeatureCollection()
    val features=json.getAsJsonArray("features")
    labels.forEachIndexed { i,p ->
        features.add(JsonObject().apply {
            addProperty("type","Feature")
            add("properties",JsonObject().apply{addProperty("labelIcon","name-$i")})
            add("geometry",JsonObject().apply{
                addProperty("type","Point")
                add("coordinates",arr(p.at.lon,p.at.lat))
            })
        })
    }
    return gson.toJson(json)
}
