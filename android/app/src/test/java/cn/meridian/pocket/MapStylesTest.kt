package cn.meridian.pocket

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class MapStylesTest {
    private val sharedStylesDir = File("../../src/shared/styles")
    private fun loadBase(name: String): String = File(sharedStylesDir, "$name.json").readText()

    @Test fun chinaLabelZoneMatchesDomesticAndAbroad() {
        assertTrue(MapStyles.isPointInChinaLabelZone(121.4737, 31.2304)) // Shanghai
        assertTrue(MapStyles.isPointInChinaLabelZone(116.3974, 39.9093)) // Beijing
        assertTrue(MapStyles.isPointInChinaLabelZone(121.5654, 25.0330)) // Taipei
        assertTrue(MapStyles.isPointInChinaLabelZone(114.1694, 22.3193)) // Hong Kong
        assertFalse(MapStyles.isPointInChinaLabelZone(139.6917, 35.6895)) // Tokyo
        assertFalse(MapStyles.isPointInChinaLabelZone(126.9780, 37.5665)) // Seoul
        assertFalse(MapStyles.isPointInChinaLabelZone(37.6173, 55.7558))  // Moscow
    }

    @Test fun localizedNamesAvoidNonLatinScriptsAbroad() {
        val tokyo = mapOf(
            "name" to "東京都",
            "name:en" to "Tokyo",
            "name:zh" to "东京都",
            "name:latin" to "Tokyo"
        )
        assertEquals("东京都", MapStyles.resolveLocalizedFeatureName(tokyo, inChina = false))
        val foreignLocalOnly = mapOf("name" to "서울특별시")
        assertEquals("", MapStyles.resolveLocalizedFeatureName(foreignLocalOnly, inChina = false))
        val shanghai = mapOf("name" to "上海", "name:en" to "Shanghai")
        assertEquals("上海", MapStyles.resolveLocalizedFeatureName(shanghai, inChina = true))
    }

    @Test fun allSixBasemapsBuildValidStyleJsonAndSanitizeLinear() {
        for (bm in BasemapId.entries) {
            val opts = MapStyleOptions(
                basemap = bm,
                dark = false,
                customTileUrl = "https://tile.example.org/{z}/{x}/{y}.png",
                heatmapTileUrl = "https://heat.example.org/{z}/{x}/{y}.png",
                showHeatmap = true,
                showContours = (bm == BasemapId.CYCLOSM),
                showAlternatives = true,
                useWithinExpression = false,
                inChinaRegion = true
            )
            val json = MapStyles.buildStyleJson(opts, ::loadBase)
            assertFalse("Must normalize ['linear', 1] in ${bm.id}", json.contains("[\"linear\",1]"))
            val obj = JsonParser.parseString(json).asJsonObject
            assertEquals(8, obj.get("version").asInt)
            val sources = obj.getAsJsonObject("sources")
            assertTrue(sources.has("route"))
            assertTrue(sources.has("alternative"))
            assertTrue(sources.has("dash"))
            assertTrue(sources.has("preview"))
            assertTrue(sources.has("pins-src"))
            assertTrue(sources.has("cursor-src"))
            val layerIds = obj.getAsJsonArray("layers").map { it.asJsonObject.get("id").asString }.toSet()
            assertTrue(layerIds.containsAll(setOf("route-halo", "route-line", "alternative-halo", "alternative-line", "preview-line", "pins-layer", "cursor-layer")))
            if (bm == BasemapId.CYCLOSM) {
                assertTrue(layerIds.contains("cyclosm-dedicated-cycleway"))
                assertTrue(layerIds.contains("terrain-hillshade"))
            }
            if (bm == BasemapId.ESRI_SAT) {
                assertTrue(sources.has("esri-imagery-src"))
                assertTrue(layerIds.contains("raster-esri-sat"))
            }
            if (bm == BasemapId.AMAP_ROAD) {
                assertTrue(sources.has("amap-road-src"))
                assertEquals(MapCrs.GCJ02, bm.crs)
            }
            // Fast viewport-region mode must NOT emit per-feature polygon `within` expression.
            assertFalse("Fast region mode must omit within in ${bm.id}", json.contains("\"within\""))
        }
    }

    @Test fun fallbackDisablesWithinExpression() {
        val opts = MapStyleOptions(basemap = BasemapId.OSM, useWithinExpression = false)
        val json = MapStyles.buildStyleJson(opts, ::loadBase)
        assertFalse(json.contains("\"within\""))
        assertTrue(json.contains("name:zh-Hans"))
    }

    @Test fun hostAllowlistAndSsrfProtection() {
        assertTrue(MapStyles.isAllowedMapRequest("tiles.openfreemap.org", "/planet"))
        assertTrue(MapStyles.isAllowedMapRequest("server.arcgisonline.com", "/ArcGIS/rest/services/World_Imagery/MapServer/tile/1/0/0"))
        assertTrue(MapStyles.isAllowedMapRequest("webrd01.is.autonavi.com", "/appmaptile"))
        assertTrue(MapStyles.isAllowedMapRequest("webrd04.is.autonavi.com", "/appmaptile"))
        assertTrue(MapStyles.isAllowedMapRequest("s3.amazonaws.com", "/elevation-tiles-prod/terrarium/1/0/0.png"))
        assertFalse(MapStyles.isAllowedMapRequest("s3.amazonaws.com", "/other-bucket/secret.png"))
        assertFalse(MapStyles.isAllowedMapRequest("evil.example.com", "/"))
        assertTrue(
            MapStyles.isAllowedMapRequest(
                "tiles.myserver.org",
                "/1/0/0.png",
                customUrl = "https://tiles.myserver.org/{z}/{x}/{y}.png"
            )
        )
        assertFalse(MapStyles.isValidHttpsXyzUrl("http://tile.example.org/{z}/{x}/{y}.png"))
        assertFalse(MapStyles.isValidHttpsXyzUrl("https://127.0.0.1/{z}/{x}/{y}.png"))
        assertFalse(MapStyles.isValidHttpsXyzUrl("https://192.168.1.5/{z}/{x}/{y}.png"))
        assertFalse(MapStyles.isValidHttpsXyzUrl("https://tiles.example.org/missing-tokens.png"))
        assertTrue(MapStyles.isBlockedLocalOrPrivateHost("localhost"))
        assertTrue(MapStyles.isBlockedLocalOrPrivateHost("10.0.0.1"))
        assertTrue(MapStyles.isBlockedLocalOrPrivateHost("172.16.0.5"))
        assertTrue(MapStyles.isBlockedLocalOrPrivateHost("::1"))
        assertTrue(MapStyles.isBlockedLocalOrPrivateHost("::ffff:127.0.0.1"))
        assertTrue(MapStyles.isBlockedLocalOrPrivateHost("::ffff:192.168.1.2"))
        assertTrue(MapStyles.isBlockedLocalOrPrivateHost("fe80::1"))
        assertTrue(MapStyles.isBlockedLocalOrPrivateHost("fc00::1"))
        assertFalse(MapStyles.isBlockedLocalOrPrivateHost("172.32.0.5"))
    }

    @Test fun pinsAndCursorGeoJsonTransformToGcj02() {
        val start = Place(121.4737, 31.2304)
        val end = Place(121.5060, 31.2400)
        val fc = JsonParser.parseString(MapStyles.buildPinsGeoJson(listOf(Pin(start), Pin(end)), MapCrs.GCJ02)).asJsonObject
        val features = fc.getAsJsonArray("features")
        assertEquals(2, features.size())
        assertEquals("pin-start", features[0].asJsonObject.getAsJsonObject("properties").get("icon").asString)
        assertEquals("pin-end", features[1].asJsonObject.getAsJsonObject("properties").get("icon").asString)
        val coord = features[0].asJsonObject.getAsJsonObject("geometry").getAsJsonArray("coordinates")
        val expected = start.toDisplay(MapCrs.GCJ02)
        assertEquals(expected.lon, coord[0].asDouble, 1e-6)
        assertEquals(expected.lat, coord[1].asDouble, 1e-6)
    }

    @Test fun routeSegmentsSplitByStrategyAndTransformToGcj02() {
        val p0 = Place(121.47, 31.23, 10.0)
        val p1 = Place(121.48, 31.23, 12.0)
        val p2 = Place(121.49, 31.23, 14.0)
        val plan = Plan(
            pins = listOf(Pin(p0), Pin(p1), Pin(p2)),
            mode = Strategy.MAIN,
            legModes = listOf(Strategy.MAIN, Strategy.SHORT)
        )
        val track = Track(listOf(p0, p1, p2), spans = emptyList())
        val gcjJson = MapStyles.buildRouteSegmentsGeoJson(plan, track, MapCrs.GCJ02)
        val fc = JsonParser.parseString(gcjJson).asJsonObject
        val features = fc.getAsJsonArray("features")
        assertEquals(2, features.size())
        assertEquals(RoutePalette.MAIN, features[0].asJsonObject.getAsJsonObject("properties").get("color").asString)
        assertEquals(RoutePalette.SHORTEST, features[1].asJsonObject.getAsJsonObject("properties").get("color").asString)
        val firstCoord = features[0].asJsonObject.getAsJsonObject("geometry").getAsJsonArray("coordinates")[0].asJsonArray
        val expected = p0.toDisplay(MapCrs.GCJ02)
        assertEquals(expected.lon, firstCoord[0].asDouble, 1e-6)
        assertEquals(expected.lat, firstCoord[1].asDouble, 1e-6)
    }

    @Test fun offlineFallbackStyleRetainsRouteLayers() {
        val raw = File("src/main/assets/style.json").readText()
        val json = MapStyles.buildOfflineFallbackStyle(raw, MapStyleOptions(BasemapId.OSM, dark = true))
        val obj = JsonParser.parseString(json).asJsonObject
        val ids = obj.getAsJsonArray("layers").map { it.asJsonObject.get("id").asString }
        assertTrue(ids.containsAll(listOf("paper", "route-halo", "route-line", "alternative-halo", "preview-line")))
    }
}
