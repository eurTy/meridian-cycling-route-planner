package cn.meridian.pocket

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class MapPerspectiveTest {
    private fun base(name: String) = File("../../src/shared/styles/$name.json").readText()
    private fun parse(text: String) = JsonParser.parseString(text).asJsonObject
    private fun layers(style: JsonObject) = style.getAsJsonArray("layers").map { it.asJsonObject }

    @Test fun actualCameraAngleControlsTheIndicatorForButtonsAndGestures() {
        assertFalse(isPerspective(0.0))
        assertFalse(isPerspective(0.00001))
        assertTrue(isPerspective(13.0))
        assertTrue(isPerspective(PERSPECTIVE_PITCH))
        assertTrue(PERSPECTIVE_PITCH in 1.0..60.0)
    }

    @Test fun pitchLimitIsContinuousAndOrientationOnlyHidesInNorthUpPlanView() {
        for ((zoom, pitch) in listOf(2 to 15, 6 to 15, 9 to 25, 11 to 36, 13 to 48, 18 to 48)) {
            assertEquals(pitch.toDouble(), maxMapPitch(zoom.toDouble()), .0001)
            assertEquals(pitch.toDouble(), maxMapPitch(zoom - .00001), .001)
            assertEquals(pitch.toDouble(), maxMapPitch(zoom + .00001), .001)
        }
        assertEquals(30.5, maxMapPitch(10.0), .0001)
        assertFalse(showOrientation(0.0, false))
        assertFalse(showOrientation(359.5, false))
        assertTrue(showOrientation(0.0, true))
        assertTrue(showOrientation(-20.0, false))
    }

    private fun assertBuildings(style: JsonObject) {
        val all = layers(style)
        val extrusion = all.single { it["id"].asString == BUILDINGS_3D }
        val footprint = all.first { it["id"].asString == "building" }
        assertFalse(footprint.has("maxzoom"))
        assertEquals("openmaptiles", extrusion["source"].asString)
        assertEquals("building", extrusion["source-layer"].asString)
        assertEquals("fill-extrusion", extrusion["type"].asString)
        assertEquals("none", extrusion.getAsJsonObject("layout")["visibility"].asString)
        assertEquals(14, extrusion["minzoom"].asInt)
        val filter = extrusion["filter"].toString()
        assertTrue(filter.contains("hide_3d"))
        assertTrue(filter.contains("render_height"))
        val paint = extrusion.getAsJsonObject("paint")
        assertTrue(paint["fill-extrusion-height"].toString().contains("render_height"))
        assertTrue(paint["fill-extrusion-base"].toString().contains("render_min_height"))
        assertTrue(all.indexOf(footprint) < all.indexOf(extrusion))
        for (id in listOf("route-line", "preview-line", "pins-layer")) {
            assertTrue(all.indexOf(extrusion) < all.indexOfFirst { it["id"].asString == id })
        }
    }

    @Test fun onlyVectorBuildingStylesAddExtrusionsWithoutNewTerrainSources() {
        for (dark in listOf(false, true)) for (basemap in BasemapId.entries) {
            val opts = MapStyleOptions(basemap, dark = dark, hillshade = false)
            val style = parse(MapStyles.buildStyleJson(opts, ::base))
            assertFalse(style.has("terrain"))
            assertFalse(style.getAsJsonObject("sources").has("terrain-dem"))
            if (basemap in setOf(BasemapId.OSM, BasemapId.CYCLOSM, BasemapId.STRAVA_HEATMAP)) {
                assertBuildings(style)
            } else {
                assertFalse(layers(style).any { it["type"].asString == "fill-extrusion" })
            }
        }
    }

    @Test fun offlineReloadIsIdempotentAndAddsNoRemoteResources() {
        val opts = MapStyleOptions(BasemapId.OSM, dark = true)
        var restored = base("liberty")
        val original = parse(restored).getAsJsonObject("sources")["openmaptiles"]
        repeat(2) {
            restored = MapStyles.restoreOfflineVectors(restored, opts)
            val style = parse(restored)
            assertBuildings(style)
            assertEquals(original, style.getAsJsonObject("sources")["openmaptiles"])
            assertFalse(style.has("sprite"))
            assertFalse(style.getAsJsonObject("sources").has("terrain-dem"))
        }
        val bundled = File("src/main/assets/style.json").readText()
        val fallback = parse(MapStyles.restoreOfflineVectors(bundled, opts))
        assertFalse(fallback.getAsJsonObject("sources").has("openmaptiles"))
        assertFalse(layers(fallback).any { it["id"].asString == BUILDINGS_3D })
    }
}
