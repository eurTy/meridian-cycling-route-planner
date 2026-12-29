package cn.meridian.pocket

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import org.w3c.dom.Element
import org.w3c.dom.NodeList
import java.io.File
import java.time.Instant
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.abs
import kotlin.math.round

private const val TRANSFER = "transfer-water"
private const val CONTINUOUS = "continuous-water"
private const val UNIX = 1_767_225_600L
private const val METRES_PER_DEGREE = 111195.0802335329

private data class Section(val startM: Double, val distanceM: Double)
private data class Gpx(val sections: List<Section>, val waterM: List<Double>, val pointTimes: Int)
private fun NodeList.elements() = List(length) { item(it) as Element }

// All fixture points lie on the equator. Count only edges inside the same trkseg.
private fun readGpx(bytes: ByteArray): Gpx {
    val xml = DocumentBuilderFactory.newInstance().apply {
        setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
    }.newDocumentBuilder().parse(bytes.inputStream())
    fun east(point: Element): Double {
        assertEquals(0.0, point.getAttribute("lat").toDouble(), 0.0)
        return point.getAttribute("lon").toDouble() * METRES_PER_DEGREE
    }
    val sections = xml.getElementsByTagName("trkseg").elements().map { segment ->
        val points = segment.getElementsByTagName("trkpt").elements().map(::east)
        check(points.size >= 2)
        Section(points.first(), points.zipWithNext().sumOf { (a, b) -> abs(b - a) })
    }
    check(sections.isNotEmpty())
    val water = xml.getElementsByTagName("wpt").elements().filter {
        it.getElementsByTagName("name").item(0).textContent.contains("Water")
    }
    val times = xml.getElementsByTagName("trkpt").elements().sumOf { it.getElementsByTagName("time").length }
    return Gpx(sections, water.map(::east), times)
}

private data class Navigation(val ridingM: Double, val gpx: List<Section>, val fitLastM: Double?, val fitLapsM: List<Double>?)
private data class Output(val navigation: Navigation, val planWaterM: List<Double>, val gpx: Gpx, val course: CourseSummary?)

// The current FIT API returns a single file. A transfer must be refused until there is a
// multi-file API. Only accept an explicit, relevant refusal from the operation under test.
private inline fun <T> transferOperation(transfer: Boolean, operation: () -> T): T? {
    try {
        return operation()
    } catch (e: IllegalArgumentException) {
        val reason = e.message.orEmpty()
        if (!transfer || !Regex("非骑行接续|换乘|分段轨迹|多段 GPX").containsMatchIn(reason) ||
            !Regex("不支持|无法无损|分开导出|拒绝导出").containsMatchIn(reason)) throw e
        println("Explicit transfer refusal: $reason")
        return null
    }
}

// GPX is serialized to seven decimal degrees. Keep one fixed 0.05 m bound even on 11 legs.
private fun tenth(metres: Double) = round(metres * 10) / 10

private fun export(board: Board, transfer: Boolean): Output {
    val track = requireNotNull(board.route)
    val plan = board.plan
    val gpx = readGpx(RouteFiles.gpx(track, plan.title, plan.cues))
    val bytes = transferOperation(transfer) {
        RouteFiles.fit(track, unix = UNIX, title = plan.title, points = plan.visible, cuePoints = plan.cues)
    }
    val course = bytes?.let(::readCourse)
    val sections = gpx.sections.map { Section(tenth(it.startM), tenth(it.distanceM)) }
    val navigation = Navigation(tenth(track.meters), sections, course?.recordsM?.last(), course?.lapsM)
    val planWater = plan.cues.filter { it.kind == CueKind.WATER }.map { tenth(it.point.lon * METRES_PER_DEGREE) }
    println("trackM=${track.meters} direct=${plan.directLegs} planWaterM=$planWater GPX=$gpx " +
        "fitRecordsM=${course?.recordsM} fitLapsM=${course?.lapsM} fitWaterM=${course?.cues?.filter { it.type == 3 }?.map { it.distanceM }}")
    return Output(navigation, planWater, gpx, course)
}

private fun expectedNavigation(name: String): Navigation {
    val expected = interopJson(name).getAsJsonObject("expected")
    val sections = expected.list("sections").map { item ->
        val row = item.asJsonObject
        Section(row["startM"].asDouble, row["distanceM"].asDouble)
    }
    val single = sections.singleOrNull()?.distanceM
    return Navigation(expected["ridingM"].asDouble, sections, single, single?.let(::listOf))
}

private fun assertWater(output: Output) {
    val actual = mutableListOf(output.planWaterM, output.gpx.waterM.map(::tenth))
    val water = output.course?.cues?.filter { it.type == 3 }
    if (water != null) actual.add(water.map { it.distanceM })
    assertEquals("Water in plan, GPX and each accepted FIT", List(actual.size) { listOf(500.0) }, actual)
    if (water != null) assertTrue(water.single().name.contains("Water"))
}

class RouteInteropTest {
    @get:Rule val folder = TemporaryFolder()
    private val store = object : RideLocalStore {
        private val rows = mutableListOf<MeridianDb.RideRow>()
        override fun listActive() = rows.toList()
        override fun listAll() = rows.toList()
        override fun upsert(row: MeridianDb.RideRow) { rows.add(row) }
        override fun setSyncState(id: String, state: String) = error("No sync during import")
        override fun clearRawPath(id: String) = error("No cleanup during import")
        override fun softDelete(id: String, nowMs: Long) = error("No deletion during import")
    }

    private fun ingest(bytes: ByteArray) =
        RideInbox(folder.root, store) { error("No network during import") }
            .ingestBytes(bytes, "synthetic.gpx", nowMs = UNIX * 1000)

    private fun desktopGpx(name: String) = interopFixture("$name-desktop.gpx").readBytes()
    private fun desktopBook(name: String) = interopFixture("$name-desktop.meridian").readBytes()

    private fun importGpx(name: String): ImportedGpx {
        val bytes = desktopGpx(name)
        val source = readGpx(bytes)
        assertEquals(0, source.pointTimes)
        assertEquals(listOf(500.0), source.waterM.map(::tenth))
        assertEquals(expectedNavigation(name).gpx, source.sections.map { Section(tenth(it.startM), tenth(it.distanceM)) })
        assertEquals(RideImportOutcome.RouteInstead(ExternalTrackFormat.GPX), ingest(bytes))
        assertTrue(store.listAll().isEmpty())
        return RouteFiles.parseGpx(bytes.inputStream())
    }

    private fun segmentedPreview(): ImportedGpx {
        val preview = importGpx(TRANSFER)
        val expected = expectedNavigation(TRANSFER)
        val distances = preview.distancesM
        val sections = preview.segments.mapIndexed { i, points ->
            Section(tenth(points.first().lon * METRES_PER_DEGREE), tenth(distances[i]))
        }
        assertEquals(expected.gpx, sections)
        assertEquals(expected.ridingM, distances.sum(), 0.05)
        assertEquals(0, preview.skippedCues)
        val cue = preview.cues.single()
        assertEquals(CueKind.WATER, cue.kind)
        assertEquals("Water", cue.text)
        assertEquals(500.0, preview.segments.first().first().distance(cue.point), 0.05)
        println("preview segments=$sections Water=$cue")
        return preview
    }

    private fun assertSegmentedRefusal(preview: ImportedGpx) {
        val failure = assertThrows(IllegalArgumentException::class.java) { preview.toBoard(Strategy.MAIN) }
        assertEquals("多段 GPX 共 2 段，合计 2.00 km。无法无损合并，请按段分别导入。原规划已保留。", failure.message)
        assertEquals(failure.message, publicNotice(requireNotNull(failure.message)))
        println(failure.message)
    }

    @Test fun untimedSegmentedGpxIsClassifiedAsARouteBeforeAssembly() {
        val bytes = desktopGpx(TRANSFER)
        val scan = TrackParser.parseXmlBytes(bytes, ExternalTrackFormat.GPX)
        println("untimed scan history=${scan.isRideHistory} points=${scan.pointCount} metres=${scan.distanceM}")
        assertFalse(scan.isRideHistory)
        assertEquals(5, scan.pointCount)
        assertEquals(2000.0, scan.distanceM, 0.05)
        assertEquals(RideImportOutcome.RouteInstead(ExternalTrackFormat.GPX), ingest(bytes))
        assertTrue(store.listAll().isEmpty())
    }

    @Test fun timedSegmentedGpxIsOneHistoricalRideWithoutTheFiveKilometreGap() {
        var i = 0
        val timed = Regex("</trkpt>").replace(desktopGpx(TRANSFER).decodeToString()) {
            "<time>${Instant.ofEpochSecond(UNIX + 60 * i++)}</time></trkpt>"
        }.toByteArray()
        assertEquals(5, readGpx(timed).pointTimes)
        val history = ingest(timed)
        assertTrue(history.toString(), history is RideImportOutcome.Imported)
        val row = store.listAll().single()
        println("history start=${row.startTimeMs} duration=${row.durationS} metres=${row.distanceM}")
        assertEquals(UNIX * 1000, row.startTimeMs)
        assertEquals(240, row.durationS)
        assertEquals(2000.0, row.distanceM, 0.05)
    }

    @Test fun continuousGpxRemainsOneTwoKilometreCourse() {
        val board = importGpx(CONTINUOUS).toBoard(Strategy.MAIN)
        assertEquals(expectedNavigation(CONTINUOUS), export(board, false).navigation)
    }

    @Test fun continuousGpxRetainsWaterEvenWithoutATransfer() {
        val board = importGpx(CONTINUOUS).toBoard(Strategy.MAIN)
        assertWater(export(board, false))
    }

    @Test fun segmentedGpxRetainsTheBreakThroughAssemblyAndNavigation() {
        val preview = segmentedPreview()
        assertEquals(5000.0, preview.segments[0].last().distance(preview.segments[1].first()), 0.05)
        assertSegmentedRefusal(preview)
    }

    @Test fun segmentedGpxRetainsWaterAtFiveHundredMetres() {
        val preview = segmentedPreview()
        val water = preview.cues.single().point
        assertTrue(water in preview.segments.first())
        assertFalse(water in preview.segments.last())
        assertSegmentedRefusal(preview)
    }

    @Test fun coincidentEndpointsDoNotJoinSeparateTracksOrSegments() {
        val a = """<trkpt lat="0" lon="0"/>"""
        val b = """<trkpt lat="0" lon="0.01"/>"""
        val c = """<trkpt lat="0" lon="0.02"/>"""
        for (boundary in listOf("</trkseg><trkseg>", "</trkseg></trk><trk><trkseg>")) {
            val xml = "<gpx><trk><trkseg>$a$b$boundary$b$c</trkseg></trk></gpx>"
            val gpx = RouteFiles.parseGpx(xml.byteInputStream())
            assertEquals(listOf(2, 2), gpx.segments.map { it.size })
            assertEquals(gpx.segments.first().last(), gpx.segments.last().first())
            val failure = assertThrows(IllegalArgumentException::class.java) {
                gpx.toBoard(Strategy.MAIN)
            }
            assertEquals("多段 GPX 共 2 段，合计 2.22 km。无法无损合并，请按段分别导入。原规划已保留。", failure.message)
        }
    }

    @Test fun continuousGpxSurvivesDraftAndLibraryReopen() {
        val board = importGpx(CONTINUOUS).toBoard(Strategy.SHORT)
        assertTrue(board.isolated)
        assertEquals(Strategy.SHORT, board.plan.mode)
        val draft = DraftCodec.decode(DraftCodec.encode(board))
        val bundle = Portable.write(board)
        val reopened = assignLibraryIdentity(Portable.read(bundle.inputStream()), "gpx-local")
        for (restored in listOf(draft, reopened)) {
            val output = export(restored, false)
            assertEquals(expectedNavigation(CONTINUOUS), output.navigation)
            assertWater(output)
            val cue = restored.plan.cues.single()
            assertEquals("Water", cue.text)
            val map = MapStyles.buildCuesGeoJson(restored.plan.cues, MapCrs.WGS84)
            val marker = com.google.gson.JsonParser.parseString(map).asJsonObject.list("features").single().asJsonObject
            assertEquals("cue-water", marker.getAsJsonObject("properties").str("icon"))
            assertEquals(500.0, marker.getAsJsonObject("geometry").list("coordinates")[0].asDouble * METRES_PER_DEGREE, 0.05)
        }
    }

    @Test fun invalidOrAmbiguousWaypointsOnlySkipThoseHints() {
        val xml = """<gpx>
            <wpt lat="0" lon="0"><name>Loop</name></wpt>
            <wpt lat="0" lon="0.01"><name>Revisited</name></wpt>
            <wpt lat="1" lon="1"><name>Off track</name></wpt>
            <wpt lat="NaN" lon="0.02"><name>Invalid</name></wpt>
            <wpt lat="0" lon="0.02"><type>unsupported</type></wpt>
            <wpt lat="0" lon="0.02"><type>water</type><name>Water</name></wpt>
            <trk><trkseg>
                <trkpt lat="0" lon="0"/><trkpt lat="0" lon="0.01"/>
                <trkpt lat="0" lon="0.02"><ele>4</ele></trkpt>
                <trkpt lat="0" lon="0.01"/><trkpt lat="0" lon="0"/>
            </trkseg></trk>
        </gpx>"""
        val gpx = RouteFiles.parseGpx(xml.byteInputStream())
        assertEquals("已跳过 5 个无法定位或不支持的提示点。", gpx.notice)
        val board = gpx.toBoard(Strategy.MAIN)
        val cue = board.plan.cues.single()
        assertEquals(CueKind.WATER, cue.kind)
        assertEquals("Water", cue.text)
        assertEquals(5, board.route!!.nodes.size)
        val reimport = RouteFiles.parseGpx(RouteFiles.gpx(board.route, board.plan.title, board.plan.cues).inputStream())
        assertEquals("", reimport.notice)
        assertEquals("Water", reimport.cues.single().text)
        assertEquals(CueKind.WATER, reimport.cues.single().kind)
    }

    @Test fun readsAnImplicitTrackWithoutPullingPointsFromExtensions() {
        val xml = """<gpx>
            <extensions><trkpt lat="1" lon="1"/></extensions>
            <trkseg><trkpt lat="0" lon="0"/><trkpt lat="0" lon="0.01"/></trkseg>
        </gpx>"""
        val board = RouteFiles.parseGpx(xml.byteInputStream()).toBoard(Strategy.MAIN)
        assertEquals(listOf(Place(0.0, 0.0), Place(0.01, 0.0)), board.route!!.nodes)
    }

    @Test fun ignoresEmptySegmentsAndKeepsRoutePointFallbackWithoutJoiningRoutes() {
        val points = """<rtept lat="0" lon="0"/><rtept lat="0" lon="0.01"/>"""
        val route = "<rte>$points</rte>"
        val empty = "<trk><trkseg/></trk>"
        fun parse(xml: String) = RouteFiles.parseGpx("<gpx>$xml</gpx>".byteInputStream())
        assertEquals(2, parse(empty + route).toBoard(Strategy.MAIN).route!!.nodes.size)
        assertEquals(2, parse(route + route).segments.size)
        assertEquals(2, parse(empty + "<trk><trkseg>${points.replace("rtept", "trkpt")}</trkseg></trk>").segments.single().size)
        assertThrows(IllegalArgumentException::class.java) {
            parse("""<trk><trkseg><trkpt lat="91" lon="0"/><trkpt lat="0" lon="0"/></trkseg></trk>""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            parse("""<trk><trkseg><trkpt lat="0" lon="0"/></trkseg></trk>$route""")
        }
    }

    @Test fun continuousDesktopBookPreservesDistanceSectionsAndWater() {
        val board = Portable.read(desktopBook(CONTINUOUS).inputStream())
        assertEquals("Meridian Desktop/1.2", board.plan.portable?.createdBy)
        assertTrue(board.plan.directLegs.isEmpty())
        val output = export(board, false)
        assertEquals(expectedNavigation(CONTINUOUS), output.navigation)
        assertWater(output)
    }

    @Test fun portablePreservesTheTransmittedDirectFlagAndWaterWithoutGuessingTransferIntent() {
        val bytes = desktopBook(TRANSFER)
        val entries = PortableArchive.open(bytes.inputStream()).entries
        val leg = PortableArchive.json(entries.getValue("route.json")).list("legs")[1].asJsonObject
        val middle = PortableArchive.json(entries.getValue("tracks/${leg.str("selected")}.json"))
        val source = middle.list("parts").single().asJsonObject.str("source")
        val board = Portable.read(bytes.inputStream())
        println("desktop middle mode=${leg.str("mode")} source=$source positions=${middle.list("positions").size()}")
        assertEquals("direct", source)
        assertEquals(setOf(1), board.plan.directLegs)
        val cue = board.plan.cues.single()
        assertEquals(CueKind.WATER, cue.kind)
        assertEquals("Water", cue.text)
        assertEquals(500.0, cue.point.lon * METRES_PER_DEGREE, 0.05)
        assertWater(export(board, true))
    }

    @Test fun desktopTransferSourceSurvivesTheEntireBookExchangeOrIsExplicitlyRefused() {
        // The desktop verifies the v1 refusal and G03 freehand control before emitting the continuous book.
        val root = checkNotNull(System.getProperty("meridian.desktopRoot")) { "Run the Gradle JVM tests" }
        val book = folder.newFile("continuous.meridian")
        val stderr = folder.newFile("desktop.log")
        val process = ProcessBuilder("node", "node_modules/vite-node/vite-node.mjs", "--config", "vitest.config.ts",
            "--mode", "test", "android/tools/desktop-interop-fixtures.ts", "--jvm")
            .directory(File(root)).redirectOutput(book).redirectError(stderr).start()
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            fail("Desktop exchange timed out")
        }
        assertEquals("Desktop exchange failed.\n${stderr.readText()}", 0, process.exitValue())
        assertTrue("Missing continuous desktop book", book.length() > 0)
        val board = book.inputStream().use(Portable::read)
        assertTrue(board.plan.directLegs.isEmpty())
        val actual = export(board, false)
        assertEquals(expectedNavigation(CONTINUOUS), actual.navigation)
        assertWater(actual)
    }
}

// Exercise the same joinTracks operation called by PortableReader.combine.
@RunWith(Parameterized::class)
class InteropJoinTest(private val legs: Int, private val gapM: Int, private val expectedM: Double) {
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0} legs, {1} m gaps")
        fun cases(): List<Array<Any>> {
            val fixture = interopJson("g06-two-metre-joins")
            return fixture.list("cases").flatMap {
                val row = it.asJsonObject
                val count = row["legs"].asInt
                listOf(arrayOf<Any>(count, 0, row["continuousM"].asDouble),
                    arrayOf<Any>(count, fixture["gapM"].asInt, row["expectedM"].asDouble))
            }
        }
    }

    @Test fun g06JoinAndBothNavigationFormatsCountOnlyRiddenEdges() {
        val fixture = interopJson("g06-two-metre-joins")
        fun point(key: String, i: Int) = fixture.list(key)[i].asJsonArray.let { Place(it[0].asDouble, it[1].asDouble) }
        val parts = List(legs) { i ->
            val pin = point("waypoints", i)
            val start = if (gapM == 0) pin else point("legStartsWithGap", i)
            assertEquals(if (i == 0) 0.0 else gapM.toDouble(), pin.distance(start), 1e-6)
            Track(listOf(start, point("waypoints", i + 1)))
        }
        assertEquals(expectedM, parts.sumOf { it.meters }, 1e-6)
        val route = joinTracks(parts, Provider.LOCAL)
        val gpxM = readGpx(RouteFiles.gpx(route)).sections.sumOf { it.distanceM }
        val fit = readCourse(RouteFiles.fit(route, unix = UNIX))
        println("G06 legs=$legs gapM=$gapM expectedM=$expectedM joinedM=${route.meters} gpxM=$gpxM FIT=$fit")
        assertEquals("joined track, GPX, FIT last record and lap", List(4) { expectedM },
            listOf(tenth(route.meters), tenth(gpxM), fit.recordsM.last(), fit.lapsM.single()))
    }
}
