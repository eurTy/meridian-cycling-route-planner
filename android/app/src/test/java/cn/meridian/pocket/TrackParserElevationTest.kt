package cn.meridian.pocket

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class TrackParserElevationTest {
    private fun sample(i: Int, z: Double?) = ParsedTrackPoint(28.0, 115.0 + i * .001, z, i * 1000L)

    @Test fun thresholdGapsAndTurningPointsFollowRouteStatistics() {
        val heights = listOf(null, 22.5, 34.75, 33.25, 34.75, 29.25, 30.75, null,
            100.0, 103.5, 102.0, 104.25, 99.0, 98.0, 99.5, 101.5)
        val points = heights.mapIndexed(::sample)
        val route = Track(points.map { Place(it.lon, it.lat, it.eleM) })
        val result = TrackParser.summarizePoints(points, "", "gpx")
        assertEquals(20.0, route.knownRiseM, 1e-8)
        assertEquals(route.knownRiseM, result.ascentM!!, 1e-8)
        assertEquals(route.meters, result.distanceM, .001)
        assertEquals(15, result.durationS)
        assertTrue(result.isRideHistory)
    }

    @Test fun invalidOrIsolatedSamplesAreNotFlatRoadsOrConnectingSlopes() {
        for (gap in listOf(null, Double.NaN, Double.POSITIVE_INFINITY, -8192.0, -32768.0, 9200.0)) {
            val separated = listOf(-140.0, gap, 0.0).mapIndexed(::sample)
            assertNull(TrackParser.summarizePoints(separated, "", "tcx").ascentM)
            val measured = listOf(-140.0, -136.0, gap, 0.0, 6.0).mapIndexed(::sample)
            assertEquals(10.0, TrackParser.summarizePoints(measured, "", "tcx").ascentM!!, 1e-8)
        }
        val flat = listOf(0.0, 1.5, 0.0).mapIndexed(::sample)
        assertEquals(0.0, TrackParser.summarizePoints(flat, "", "gpx").ascentM!!, 1e-8)
    }

    @Test fun gpxSegmentsAndTcxTracksBreakAscentAndDistance() {
        val gpx = """<gpx><trk>
            <trkseg><trkpt lat="28" lon="115"><ele>5</ele></trkpt>
            <trkpt lat="28" lon="115.001"><ele>9</ele></trkpt></trkseg>
            <trkseg><trkpt lat="30" lon="116"><ele>100</ele></trkpt>
            <trkpt lat="30" lon="116.001"/>
            <trkpt lat="30" lon="116.002"><ele>180</ele></trkpt>
            <trkpt lat="30" lon="116.003"><ele>190</ele></trkpt></trkseg></trk></gpx>"""
        val tcx = """<TrainingCenterDatabase><Activities><Activity><Lap><Track>
            <Trackpoint><Position><LatitudeDegrees>28</LatitudeDegrees><LongitudeDegrees>115</LongitudeDegrees></Position><AltitudeMeters>5</AltitudeMeters></Trackpoint>
            <Trackpoint><Position><LatitudeDegrees>28</LatitudeDegrees><LongitudeDegrees>115.001</LongitudeDegrees></Position><AltitudeMeters>9</AltitudeMeters></Trackpoint>
            </Track><Track>
            <Trackpoint><Position><LatitudeDegrees>30</LatitudeDegrees><LongitudeDegrees>116</LongitudeDegrees></Position><AltitudeMeters>100</AltitudeMeters></Trackpoint>
            <Trackpoint><Position><LatitudeDegrees>30</LatitudeDegrees><LongitudeDegrees>116.001</LongitudeDegrees></Position></Trackpoint>
            <Trackpoint><Position><LatitudeDegrees>30</LatitudeDegrees><LongitudeDegrees>116.002</LongitudeDegrees></Position><AltitudeMeters>180</AltitudeMeters></Trackpoint>
            <Trackpoint><Position><LatitudeDegrees>30</LatitudeDegrees><LongitudeDegrees>116.003</LongitudeDegrees></Position><AltitudeMeters>190</AltitudeMeters></Trackpoint>
            </Track></Lap></Activity></Activities></TrainingCenterDatabase>"""
        for ((xml, kind) in listOf(gpx to ExternalTrackFormat.GPX, tcx to ExternalTrackFormat.TCX)) {
            val result = TrackParser.parseXmlBytes(xml.toByteArray(), kind)
            assertEquals(6, result.pointCount)
            assertEquals(14.0, result.ascentM!!, 1e-8)
            assertTrue(result.distanceM in 380.0..400.0)
        }
    }

    @Test fun boundedProcessingKeepsPeaksAcrossWindowsAndIgnoresIsolatedSpike() {
        val count = 32769
        val points = object : AbstractList<ParsedTrackPoint>() {
            override val size = count
            override fun get(index: Int): ParsedTrackPoint {
                val rise = (16384 - abs(index - 16384)) * .125
                val noise = if (index == 10240) 65.0 else 0.0
                return sample(index, rise + noise)
            }
        }
        val result = TrackParser.summarizePoints(points, "", "fit")
        assertTrue(result.distanceM > 250000)
        assertEquals(2048.0, result.ascentM!!, 1e-8)
        assertEquals(count, result.pointCount)
        val preview = TrackParser.decodePolyline6(result.previewPolyline)
        assertTrue(preview.size <= MAX_PREVIEW_POINTS)
        assertEquals(points.first().lon, preview.first().lon, 1e-6)
        assertEquals(points.last().lon, preview.last().lon, 1e-6)
    }
}
