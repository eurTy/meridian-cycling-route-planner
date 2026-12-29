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

    private fun importGpx(name: String): Board? {
        val bytes = desktopGpx(name)
        val source = readGpx(bytes)
        assertEquals(0, source.pointTimes)
        assertEquals(listOf(500.0), source.waterM.map(::tenth))
        assertEquals(expectedNavigation(name).gpx, source.sections.map { Section(tenth(it.startM), tenth(it.distanceM)) })
        assertEquals(RideImportOutcome.RouteInstead(ExternalTrackFormat.GPX), ingest(bytes))
        assertTrue(store.listAll().isEmpty())
        return transferOperation(name == TRANSFER) {
            val parsed = RouteFiles.parseGpx(bytes.inputStream())
            assembleImportedGpx(parsed, Board(Plan(emptyList())))
        }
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
        val board = requireNotNull(importGpx(CONTINUOUS))
        assertEquals(expectedNavigation(CONTINUOUS), export(board, false).navigation)
    }

    @Test fun continuousGpxRetainsWaterEvenWithoutATransfer() {
        val board = requireNotNull(importGpx(CONTINUOUS))
        assertWater(export(board, false))
    }

    @Test fun segmentedGpxRetainsTheBreakThroughAssemblyAndNavigation() {
        val board = importGpx(TRANSFER) ?: return
        assertEquals(expectedNavigation(TRANSFER), export(board, true).navigation)
    }

    @Test fun segmentedGpxRetainsWaterAtFiveHundredMetres() {
        val board = importGpx(TRANSFER) ?: return
        assertWater(export(board, true))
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
