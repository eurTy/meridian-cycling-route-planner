package cn.meridian.pocket

import com.google.gson.JsonParser
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException
import kotlin.math.abs
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class OfflineMapPlanTest {
    @Test fun corridorWorkload() {
        val nodes=listOf(Place(111.0,21.0),Place(115.0,26.0),Place(117.5,24.9))
        val plan=offlineMapPlan(nodes)
        val raw=File("../../src/shared/styles/liberty.json").readText()
        val styles=listOf(true,false).associateWith { offlineMapStyle(raw,it).toByteArray().size }
        fun tile(point:Place,z:Int):Long {
            val n=1 shl z
            val x=((point.lon+180)*n/360).toLong()
            val y=((1-kotlin.math.asinh(kotlin.math.tan(Math.toRadians(point.lat)))/Math.PI)*n/2).toLong()
            return (z.toLong() shl 32)+(y shl 16)+x
        }
        val resources=plan.map { part ->
            (part.minZoom.toInt()..minOf(14,part.maxZoom.toInt())).flatMap { z -> part.centres.map { tile(it,z) } }.toSet()
        }
        val union=resources.flatten().toSet()
        println("parts=${plan.size} tiles=${resources.sumOf { it.size }} unique=${union.size} z14=${union.count { it shr 32==14L }} styles=${plan.sumOf { styles.getValue(it.labels) }} labels=${plan.count { it.labels }}")
        assertEquals(2407,union.size)
        assertEquals(1492,union.count { it shr 32==14L })
        assertEquals(union.size,resources.sumOf { it.size })
        assertEquals(1,plan.size)
        assertEquals(union.size,plan.single().tileCount)
        assertTrue(plan.all { OfflineMapBudget.Batch().canStart(it) })
    }

    @Test fun shortRideUsesOnePartAndOverzoom() {
        val part = offlineMapPlan(listOf(Demo.start, Demo.finish)).single()
        assertEquals(0.0, part.minZoom, 0.0)
        assertEquals(OFFLINE_MAP_MAX_ZOOM, part.maxZoom, 0.0)
        assertTrue(part.labels)
        assertTrue(part.centres.any { it.distance(Demo.start) < 2_000 })
        assertTrue(part.centres.any { it.distance(Demo.finish) < 2_000 })
    }

    @Test fun sparseCrossProvinceRouteHasEndpointsAndOverviewBeforeBoundedDetails() {
        val start = Place(111.0, 21.0)
        val end = Place(124.0, 34.0)
        val plan = offlineMapPlan(listOf(start, end))
        assertTrue(plan.size in 2..4)
        val endpoints = plan.first { it.minZoom == OFFLINE_MAP_MIN_ZOOM }.centres
        assertTrue(endpoints.any { it.distance(start) < 2_000 })
        assertTrue(endpoints.any { it.distance(end) < 2_000 })
        assertEquals(0.0, plan.first().minZoom, 0.0)
        assertEquals(1, plan.count { it.labels })
        assertTrue(plan.all { it.tileCount in 1..2900 && it.centres.isNotEmpty() })
        val street = plan.filter { it.minZoom == OFFLINE_MAP_MIN_ZOOM }.flatMap { it.centres }
        assertEquals(street.size, street.distinct().size)
        assertTrue(street.size < 6_000)
        assertFalse(street.any { it.lat > 32 && it.lon < 113 })
        assertTrue(street.any { abs(it.lon - 117.5) < 0.025 && it.lat in 27.0..28.5 })
        assertEquals(plan, offlineMapPlan(listOf(start, end)))
    }

    @Test fun datelineWrapDoesNotRequestTheRestOfTheWorld() {
        val centres = offlineMapPlan(listOf(Place(179.99, 40.0), Place(-179.99, 40.0))).single().centres
        assertTrue(centres.all { abs(it.lon) > 179.90 })
        assertTrue(centres.any { it.lon < 0 })
        assertTrue(centres.any { it.lon > 0 })
    }

    @Test fun denseTracksKeepShortDetoursAndAllowCancellation() {
        val nodes = List(15_000) { if (it == 31) Place(116.15, 28.6) else Demo.start }
        val centres = offlineMapPlan(nodes).flatMap { it.centres }
        assertTrue(centres.any { it.distance(nodes[31]) < 2_000 })
        assertThrows(CancellationException::class.java) {
            offlineMapPlan(nodes) { throw CancellationException() }
        }
    }

    @Test fun offlineStyleSkipsUnneededDependenciesAndRestoresLiveOverlays() {
        val raw = File("../../src/shared/styles/liberty.json").readText()
        val full = offlineMapStyle(raw, true)
        val style = JsonParser.parseString(full).asJsonObject
        val tilesOnly = JsonParser.parseString(offlineMapStyle(raw, false)).asJsonObject
        assertEquals(setOf("openmaptiles"), style.getAsJsonObject("sources").keySet())
        assertEquals(style["sources"], tilesOnly["sources"])
        val source = style.getAsJsonObject("sources").getAsJsonObject("openmaptiles")
        assertFalse(source.has("url"))
        assertEquals(OFFLINE_VECTOR_TILES, source.getAsJsonArray("tiles").single().asString)
        assertEquals(14, source["maxzoom"].asInt)
        assertFalse(style.has("sprite"))
        assertFalse(full.contains("fill-pattern"))
        assertFalse(tilesOnly.has("glyphs"))
        assertTrue(style.has("glyphs"))
        val labels = style.getAsJsonArray("layers").map { it.asJsonObject }.filter { it["type"].asString == "symbol" }
        assertTrue(labels.isNotEmpty())
        assertTrue(labels.all {
            val layout = it.getAsJsonObject("layout")
            !layout.has("icon-image") && layout["text-font"] == MapStyles.arr("Noto Sans Regular")
        })
        val restored = JsonParser.parseString(MapStyles.restoreOfflineVectors(full, MapStyleOptions(BasemapId.OSM))).asJsonObject
        assertTrue(restored.getAsJsonObject("sources").has("route"))
        assertEquals(source, restored.getAsJsonObject("sources")["openmaptiles"])
        assertEquals(style["glyphs"], restored["glyphs"])
        val old = JsonParser.parseString(offlineMapStyle(raw, labels = true, legacy = true)).asJsonObject
        assertEquals("https://tiles.openfreemap.org/planet", old.getAsJsonObject("sources").getAsJsonObject("openmaptiles")["url"].asString)
        assertEquals(JsonParser.parseString(raw).asJsonObject["glyphs"], old["glyphs"])
    }

    @Test fun perDownloadBudgetIsIndependentOfTheCacheQuota() {
        val part = offlineMapPlan(listOf(Demo.start, Demo.finish)).single()
        val batch = OfflineMapBudget.Batch()
        assertTrue(batch.canStart(part))
        batch.charge(32_000_000)
        assertFalse(batch.canStart(part))
        assertThrows(IOException::class.java) { batch.charge(10_000_001) }
        assertTrue(batch.exhausted)
        val next = OfflineMapBudget.Batch()
        assertTrue(next.canStart(part))
        repeat(2900) { next.charge(0L, tile = true) }
        assertThrows(IOException::class.java) { next.charge(0, tile = true) }
    }

    @Test fun downloadBudgetOnlyAffectsOfflineStyleAndSendsCleanServiceUrls() {
        val client = OkHttpClient.Builder().addInterceptor(OfflineMapBudget).addInterceptor { chain ->
            val request = chain.request()
            assertNull(request.url.queryParameter("meridian_offline"))
            val network = Response.Builder().protocol(Protocol.HTTP_1_1).code(200).message("OK").request(request).build()
            network.newBuilder().networkResponse(network).body("data".toResponseBody()).build()
        }.build()
        fun read(path: String) = client.newCall(Request.Builder().url("https://tiles.openfreemap.org/$path").build())
            .execute().use { it.body!!.string() }
        val batch = OfflineMapBudget.Batch()
        OfflineMapBudget.current = batch
        try {
            assertEquals("data", read("planet/latest/10/841/426.pbf?meridian_offline=1"))
            batch.charge(41_999_996)
            assertThrows(IOException::class.java) { read("fonts/Test/0-255.pbf?meridian_offline=1") }
            assertEquals("data", read("planet"))
            assertEquals("data", read("planet/latest/10/841/426.pbf"))
            assertTrue(batch.exhausted)
        } finally {
            OfflineMapBudget.current = null
        }
    }

    @Test fun sdkCompleteWithoutRealTilesCannotMakeARouteReady() {
        assertFalse(hasCompleteMapResources(false, 4, 4, 2, 800))
        assertFalse(hasCompleteMapResources(true, 0, 0, 0, 0))
        assertFalse(hasCompleteMapResources(true, 2, 2, 0, 0))
        assertFalse(hasCompleteMapResources(true, 3, 4, 1, 800))
        assertFalse(hasCompleteMapResources(true, 4, 4, 2, 0))
        assertTrue(hasCompleteMapResources(true, 4, 4, 2, 800))
    }

    @Test fun progressWithoutPercentageChangeNeverHitsATotalDeadline() {
        val watch = MapDownloadWatchdog(0, 10_000)
        for (tick in 1L..80L) {
            val now = tick * 9_999
            assertFalse(watch.stalled(now))
            watch.observe(now, tick, 1)
        }
        val last = 80L * 9_999
        watch.observe(last + 5_000, 80, 2)
        watch.observe(last + 9_000, 70, 1)
        watch.observe(last + 12_000, 80, 2)
        assertFalse(watch.stalled(last + 14_999))
        assertTrue(watch.stalled(last + 15_000))
        watch.observeTransfer(last + 15_000, 100)
        watch.observeTransfer(last + 21_000, 100)
        assertFalse(watch.stalled(last + 24_999))
        assertTrue(watch.stalled(last + 25_000))
    }
}
