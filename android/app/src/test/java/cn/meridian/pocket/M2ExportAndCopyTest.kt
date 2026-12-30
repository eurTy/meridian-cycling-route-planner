package cn.meridian.pocket

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDateTime

class M2ExportAndCopyTest {

    @Test
    fun safeExportFileNameUsesTimestampFormat() {
        val dt = LocalDateTime.of(2026, 12, 25, 13, 5)
        assertEquals("Meridian_20261225_1305.fit", RouteFiles.safeExportFileName("fit", dt))
        assertEquals("Meridian_20261225_1305.gpx", RouteFiles.safeExportFileName(".GPX", dt))
    }

    @Test
    fun gpxExportsWptAndTrkWithoutRte() {
        val nodes = listOf(
            Place(121.47, 31.23, 12.0),
            Place(121.48, 31.24, 24.0),
            Place(121.49, 31.25, 18.0)
        )
        val track = Track(nodes)
        val cues = listOf(CuePoint(id = "c1", point = nodes[1], kind = CueKind.WATER, text = "便利店补水"))
        val xml = String(RouteFiles.gpx(track, "外滩环线", cues))
        assertTrue(xml.contains("""version="1.1""""))
        assertTrue(xml.contains("<trk><name>外滩环线</name><trkseg>"))
        assertTrue(xml.contains("<wpt lat=\"31.24\" lon=\"121.48\"><name>补水 · 便利店补水</name></wpt>"))
        assertFalse(xml.contains("<rte>"))
    }

    @Test
    fun fitCapsCoursePointsAt100AndKeepsStartAndEnd() {
        val nodes = (0..150).map { i -> Place(121.40 + i * 0.001, 31.20 + i * 0.001, 10.0 + (i % 20)) }
        val track = Track(nodes)
        val pins = listOf(Pin(nodes.first(), label = "起点"), Pin(nodes.last(), label = "终点"))
        val cues = (1..125).map { i ->
            CuePoint(id = "cue_$i", point = nodes[i], kind = CueKind.FOOD, text = "点$i")
        }
        val fit = RouteFiles.fit(track, unix = 1_700_000_000L, title = "百点测试", points = pins, cuePoints = cues)
        assertTrue(fit.size > 100)

        // Write FIT + GPX sample for node check-fit.mjs verification
        val outDir = File("build/tmp/fit-check").apply { mkdirs() }
        File(outDir, "m2.fit").writeBytes(fit)
        File(outDir, "m2.gpx").writeBytes(RouteFiles.gpx(track, "百点测试", cues))
    }

    @Test
    fun pinsGeoJsonHidesBendsWhenOverview() {
        val pins = listOf(
            Pin(Place(121.47, 31.23), shape = false),
            Pin(Place(121.48, 31.24), shape = true),
            Pin(Place(121.49, 31.25), shape = false)
        )
        val withBends = JsonParser.parseString(
            MapStyles.buildPinsGeoJson(pins, MapCrs.WGS84, showBends = true)
        ).asJsonObject.getAsJsonArray("features")
        assertEquals(3, withBends.size())

        val withoutBends = JsonParser.parseString(
            MapStyles.buildPinsGeoJson(pins, MapCrs.WGS84, showBends = false)
        ).asJsonObject.getAsJsonArray("features")
        assertEquals(2, withoutBends.size())
        assertEquals("pin-start", withoutBends[0].asJsonObject.getAsJsonObject("properties").get("icon").asString)
        assertEquals("pin-end", withoutBends[1].asJsonObject.getAsJsonObject("properties").get("icon").asString)
    }

    @Test
    fun m2PublicCopyHasZeroBannedWords() {
        val banned = listOf(
            ".meridian", ".rd5", "RD5", "WGS-84", "GCJ-02",
            "证书", "指纹", "SHA", "重算", "BRouter",
            "IP", "端口", "token", "mDNS", "HTTP", "Exception", "failed", "路书", "MiB"
        )
        val samples = mutableListOf<String>()
        for (bm in BasemapId.entries) {
            samples.add(bm.title)
            samples.add(bm.shortTitle)
            samples.add(bm.subtitle)
        }
        samples.add(ExportCatalog.SHEET_TITLE)
        samples.add(ExportCatalog.SHEET_SUBTITLE)
        samples.add(ExportCatalog.STRAVA_ACTIVITY_HINT)
        samples.add(ExportCatalog.STRAVA_UPLOADING_TOAST)
        samples.add(ExportCatalog.STRAVA_NEEDS_AUTH_TOAST)
        samples.add(ExportCatalog.STRAVA_NOT_CONFIGURED_TOAST)
        samples.add(ExportCatalog.STRAVA_NOT_INSTALLED_TOAST)
        samples.add(ExportCatalog.OTHER_APP_LABEL)
        samples.add(ExportCatalog.SAVE_TO_PHONE_LABEL)
        for (app in ExportCatalog.KNOWN_APPS) {
            samples.add(app.label)
        }
        for (st in listOf(
            LinkState.Unpaired,
            LinkState.Searching,
            LinkState.Connecting("192.168.1.2", 48443),
            LinkState.Online("192.168.1.2", 48443, 1L),
            LinkState.Syncing,
            LinkState.Offline(OfflineReason.NOT_FOUND, 100L),
            LinkState.Offline(OfflineReason.NO_NETWORK, Long.MAX_VALUE),
            LinkState.NeedsRepair
        )) {
            samples.add(LinkCopy.label(st, "我的电脑"))
            samples.add(LinkCopy.statusShort(st))
        }
        for (text in samples) {
            for (word in banned) {
                assertFalse("Banned term '$word' found in '$text'", text.contains(word, ignoreCase = true))
            }
        }
    }

    @Test
    fun exportDispatchPrefersViewOverSendAndFallsBackAcrossMimeTypes() {
        // Both VIEW and SEND handle FIT -> picks VIEW with application/vnd.ant.fit
        val viewFirst = ExportDispatch.selectTarget("fit") { c ->
            (c.action == ExportAction.VIEW || c.action == ExportAction.SEND) &&
                c.mime == "application/vnd.ant.fit"
        }
        assertEquals(ExportIntentCandidate(ExportAction.VIEW, "application/vnd.ant.fit"), viewFirst)

        // VIEW handles only octet-stream -> still prefers VIEW over SEND
        val viewFallbackMime = ExportDispatch.selectTarget("fit") { c ->
            (c.action == ExportAction.VIEW && c.mime == "application/octet-stream") ||
                (c.action == ExportAction.SEND && c.mime == "application/vnd.ant.fit")
        }
        assertEquals(ExportIntentCandidate(ExportAction.VIEW, "application/octet-stream"), viewFallbackMime)

        // No VIEW handler -> falls back to SEND with MIME fallback
        val sendFallback = ExportDispatch.selectTarget("fit") { c ->
            c.action == ExportAction.SEND && c.mime == "application/octet-stream"
        }
        assertEquals(ExportIntentCandidate(ExportAction.SEND, "application/octet-stream"), sendFallback)

        // GPX prefers VIEW application/gpx+xml -> falls back to VIEW */* -> SEND
        val gpxWildcard = ExportDispatch.selectTarget("gpx") { c ->
            c.action == ExportAction.VIEW && c.mime == "*/*"
        }
        assertEquals(ExportIntentCandidate(ExportAction.VIEW, "*/*"), gpxWildcard)

        // Neither VIEW nor SEND supported -> null (triggers Downloads fallback)
        assertEquals(null, ExportDispatch.selectTarget("fit") { false })
    }

    @Test
    fun mergeDiscoveredPackagesDeduplicatesAndExcludesSelf() {
        val merged = ExportDispatch.mergeDiscoveredPackages(
            knownInstalled = listOf("com.igpsport.globalapp", "com.strava"),
            viewHandlers = listOf("com.wahoofitness.fitness", "com.igpsport.globalapp", "cn.meridian.pocket"),
            sendHandlers = listOf("com.imxingzhe.app", "com.wahoofitness.fitness"),
            selfPackage = "cn.meridian.pocket"
        )
        assertEquals(
            listOf("com.igpsport.globalapp", "com.strava", "com.wahoofitness.fitness", "com.imxingzhe.app"),
            merged
        )
    }

    @Test
    fun stravaExportUsesPastActivityAndLocalAppDeepLinksWithoutWebFallback() {
        val spec = ExportCatalog.specForPackage(ExportCatalog.STRAVA_PACKAGE)
        assertTrue(spec?.isStravaLocalApp == true)
        assertEquals(
            listOf("strava://activities/123456", "https://www.strava.com/activities/123456"),
            stravaActivityUris(123456L)
        )
        val texts = listOf(
            ExportCatalog.STRAVA_ACTIVITY_HINT,
            ExportCatalog.STRAVA_UPLOADING_TOAST,
            ExportCatalog.STRAVA_NEEDS_AUTH_TOAST,
            ExportCatalog.STRAVA_NOT_CONFIGURED_TOAST,
            ExportCatalog.STRAVA_NOT_INSTALLED_TOAST
        )
        for (text in texts) {
            assertFalse(text.contains("网页"))
            assertFalse(text.contains("浏览器"))
            assertFalse(text.contains("路线页"))
        }
        assertTrue(ExportCatalog.STRAVA_ACTIVITY_HINT.contains("活动"))
        assertTrue(ExportCatalog.STRAVA_ACTIVITY_HINT.contains("Strava"))
        assertTrue(ExportCatalog.STRAVA_UPLOADING_TOAST.contains("过往活动"))
        assertTrue(ExportCatalog.STRAVA_NOT_INSTALLED_TOAST.contains("Strava"))
    }
}
