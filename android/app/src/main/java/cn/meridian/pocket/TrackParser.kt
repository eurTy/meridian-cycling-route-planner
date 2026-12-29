package cn.meridian.pocket

import java.io.BufferedInputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant
import java.time.OffsetDateTime
import kotlin.math.abs
import kotlin.math.roundToLong
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory

const val MAX_RIDE_FILE_BYTES: Long = 50L * 1024L * 1024L
const val MAX_PREVIEW_POINTS: Int = 2000

enum class ExternalTrackFormat { FIT, GPX, TCX, MERIDIAN, UNKNOWN }

data class ParsedTrackPoint(
    val lat: Double,
    val lon: Double,
    val eleM: Double?,
    val timeMs: Long?
)

data class ParsedRideSummary(
    val rawSha256: String,
    val sourceFormat: String,
    val startTimeMs: Long,
    val durationS: Int,
    val distanceM: Double,
    val ascentM: Double?,
    val previewPolyline: String,
    val pointCount: Int,
    val isRideHistory: Boolean
)

data class RideFingerprint(
    val rawSha256: String,
    val startTimeMs: Long,
    val durationS: Int,
    val distanceM: Double
)

/**
 * Pure Kotlin streaming GPX/TCX/FIT analyzer, polyline6 encoder, and two-layer dedup matcher.
 * Never builds an XML DOM tree; enforces 50 MB size ceiling.
 */
object TrackParser {
    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun detectExternalFileFormat(headerBytes: ByteArray, fileName: String = ""): ExternalTrackFormat {
        if (FitCodec.isFitBytes(headerBytes)) return ExternalTrackFormat.FIT
        if (headerBytes.size >= 4 &&
            headerBytes[0] == 'P'.code.toByte() &&
            headerBytes[1] == 'K'.code.toByte() &&
            headerBytes[2] == 3.toByte() &&
            headerBytes[3] == 4.toByte()
        ) {
            return ExternalTrackFormat.MERIDIAN
        }
        val headText = String(headerBytes, 0, headerBytes.size.coerceAtMost(2048), StandardCharsets.UTF_8).lowercase()
        if (headText.contains("<gpx")) return ExternalTrackFormat.GPX
        if (headText.contains("<trainingcenterdatabase")) return ExternalTrackFormat.TCX

        val ext = fileName.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "fit" -> ExternalTrackFormat.FIT
            "gpx" -> ExternalTrackFormat.GPX
            "tcx" -> ExternalTrackFormat.TCX
            "meridian" -> ExternalTrackFormat.MERIDIAN
            else -> ExternalTrackFormat.UNKNOWN
        }
    }

    fun parseFit(bytes: ByteArray): ParsedRideSummary {
        require(bytes.size.toLong() <= MAX_RIDE_FILE_BYTES) { "文件超过 50 MB 上限" }
        val sha = sha256Hex(bytes)
        val decoded = FitCodec.decode(bytes)
        val accumulator = RideAccumulator()
        for (r in decoded.records) {
            if (r.lat == null || r.lon == null) continue
            accumulator.add(ParsedTrackPoint(r.lat, r.lon, r.altitudeM, r.timeMs))
        }
        val summary = accumulator.finish(sha, "fit")
        val ses = decoded.session
        return summary.copy(
            startTimeMs = if (summary.startTimeMs > 0L) summary.startTimeMs else (ses?.startTimeMs ?: 0L),
            durationS = if (summary.durationS > 0) summary.durationS else (ses?.elapsedS?.toInt() ?: 0),
            distanceM = if (summary.distanceM > 0.0) summary.distanceM else (ses?.distanceM ?: 0.0),
            ascentM = summary.ascentM ?: ses?.ascentM?.takeIf { !accumulator.hasSamples }
        )
    }

    fun parseXmlStream(
        input: InputStream,
        rawSha256: String,
        format: ExternalTrackFormat
    ): ParsedRideSummary {
        val points = RideAccumulator()
        val parserOk = runCatching {
            val factory = XmlPullParserFactory.newInstance()
            factory.isNamespaceAware = false
            val parser = factory.newPullParser()
            parser.setInput(BufferedInputStream(input, 16 * 1024), "UTF-8")
            if (format == ExternalTrackFormat.GPX) {
                parseGpxPull(parser, points)
            } else {
                parseTcxPull(parser, points)
            }
        }
        if (parserOk.isFailure) {
            throw IllegalArgumentException("无法解析骑行记录文件", parserOk.exceptionOrNull())
        }
        val fmtStr = if (format == ExternalTrackFormat.TCX) "tcx" else "gpx"
        return points.finish(rawSha256, fmtStr)
    }

    fun parseXmlBytes(bytes: ByteArray, format: ExternalTrackFormat): ParsedRideSummary {
        require(bytes.size.toLong() <= MAX_RIDE_FILE_BYTES) { "文件超过 50 MB 上限" }
        val sha = sha256Hex(bytes)
        // Prefer XmlPullParser; fall back to streaming tag scanner only if Android stub JAR is on JVM test classpath.
        val pullResult = runCatching { parseXmlStream(bytes.inputStream(), sha, format) }
        if (pullResult.isSuccess) return pullResult.getOrThrow()
        val cause = pullResult.exceptionOrNull()?.cause ?: pullResult.exceptionOrNull()
        val msg = cause?.message.orEmpty()
        if (msg.contains("not mocked", ignoreCase = true) || cause is NoClassDefFoundError) {
            val text = String(bytes, StandardCharsets.UTF_8)
            val pts = if (format == ExternalTrackFormat.GPX) scanGpxStreaming(text) else scanTcxStreaming(text)
            return pts.finish(sha, if (format == ExternalTrackFormat.TCX) "tcx" else "gpx")
        }
        throw pullResult.exceptionOrNull()!!
    }

    private fun parseGpxPull(p: XmlPullParser, out: RideAccumulator) {
        var inPt = false
        var lat = Double.NaN
        var lon = Double.NaN
        var ele: Double? = null
        var timeMs: Long? = null
        var curTag = ""
        val buf = StringBuilder()

        var event = p.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val name = p.name.substringAfter(':').lowercase()
                    if (name == "trkseg" || name == "trk" || name == "rte") out.startSegment()
                    if (name == "trkpt" || name == "rtept") {
                        inPt = true
                        lat = p.getAttributeValue(null, "lat")?.toDoubleOrNull() ?: Double.NaN
                        lon = p.getAttributeValue(null, "lon")?.toDoubleOrNull() ?: Double.NaN
                        ele = null
                        timeMs = null
                    } else if (inPt && (name == "ele" || name == "time")) {
                        curTag = name
                        buf.setLength(0)
                    }
                }
                XmlPullParser.TEXT -> if (curTag.isNotEmpty()) buf.append(p.text)
                XmlPullParser.END_TAG -> {
                    val name = p.name.substringAfter(':').lowercase()
                    if (name == curTag) {
                        val txt = buf.toString().trim()
                        if (name == "ele") ele = txt.toDoubleOrNull()
                        else if (name == "time") timeMs = parseIsoTimeMs(txt)
                        curTag = ""
                    } else if (inPt && (name == "trkpt" || name == "rtept")) {
                        if (lat in -90.0..90.0 && lon in -180.0..180.0) {
                            out.add(ParsedTrackPoint(lat, lon, ele, timeMs))
                        }
                        inPt = false
                    }
                }
            }
            event = p.next()
        }
    }

    private fun parseTcxPull(p: XmlPullParser, out: RideAccumulator) {
        var inPt = false
        var lat = Double.NaN
        var lon = Double.NaN
        var ele: Double? = null
        var timeMs: Long? = null
        var curTag = ""
        val buf = StringBuilder()

        var event = p.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val name = p.name.substringAfter(':').lowercase()
                    if (name == "track") out.startSegment()
                    if (name == "trackpoint") {
                        inPt = true
                        lat = Double.NaN
                        lon = Double.NaN
                        ele = null
                        timeMs = null
                    } else if (inPt && name in setOf("latitudedegrees", "longitudedegrees", "altitudemeters", "time")) {
                        curTag = name
                        buf.setLength(0)
                    }
                }
                XmlPullParser.TEXT -> if (curTag.isNotEmpty()) buf.append(p.text)
                XmlPullParser.END_TAG -> {
                    val name = p.name.substringAfter(':').lowercase()
                    if (name == curTag) {
                        val txt = buf.toString().trim()
                        when (name) {
                            "latitudedegrees" -> lat = txt.toDoubleOrNull() ?: Double.NaN
                            "longitudedegrees" -> lon = txt.toDoubleOrNull() ?: Double.NaN
                            "altitudemeters" -> ele = txt.toDoubleOrNull()
                            "time" -> timeMs = parseIsoTimeMs(txt)
                        }
                        curTag = ""
                    } else if (inPt && name == "trackpoint") {
                        if (lat in -90.0..90.0 && lon in -180.0..180.0) {
                            out.add(ParsedTrackPoint(lat, lon, ele, timeMs))
                        }
                        inPt = false
                    }
                }
            }
            event = p.next()
        }
    }

    /** Minimal linear scanner used strictly on local JVM unit tests where Android's XmlPullParserFactory is stubbed. */
    private fun scanGpxStreaming(xml: String): RideAccumulator {
        val out = RideAccumulator()
        val ptRe = Regex("""<(?:[\w-]+:)?(?:trkseg|trk|rte)\b[^>]*>|<(?:[\w-]+:)?(?:trkpt|rtept)\b([^>]*?)(?:/\s*>|>(.*?)</(?:[\w-]+:)?(?:trkpt|rtept)>)""", RegexOption.DOT_MATCHES_ALL)
        val latRe = Regex("""\blat\s*=\s*["']([^"']+)["']""")
        val lonRe = Regex("""\blon\s*=\s*["']([^"']+)["']""")
        val eleRe = Regex("""<(?:[\w-]+:)?ele>([^<]+)</(?:[\w-]+:)?ele>""")
        val timeRe = Regex("""<(?:[\w-]+:)?time>([^<]+)</(?:[\w-]+:)?time>""")
        for (m in ptRe.findAll(xml)) {
            if (m.groups[1] == null) { out.startSegment(); continue }
            val attrs = m.groupValues[1]
            val body = m.groupValues[2]
            val lat = latRe.find(attrs)?.groupValues?.get(1)?.toDoubleOrNull() ?: continue
            val lon = lonRe.find(attrs)?.groupValues?.get(1)?.toDoubleOrNull() ?: continue
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0) continue
            val ele = eleRe.find(body)?.groupValues?.get(1)?.trim()?.toDoubleOrNull()
            val timeMs = timeRe.find(body)?.groupValues?.get(1)?.trim()?.let(::parseIsoTimeMs)
            out.add(ParsedTrackPoint(lat, lon, ele, timeMs))
        }
        return out
    }

    private fun scanTcxStreaming(xml: String): RideAccumulator {
        val out = RideAccumulator()
        val ptRe = Regex("""<(?:[\w-]+:)?Track\b[^>]*>|<(?:[\w-]+:)?Trackpoint\b[^>]*>(.*?)</(?:[\w-]+:)?Trackpoint>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val latRe = Regex("""<(?:[\w-]+:)?LatitudeDegrees>([^<]+)</(?:[\w-]+:)?LatitudeDegrees>""", RegexOption.IGNORE_CASE)
        val lonRe = Regex("""<(?:[\w-]+:)?LongitudeDegrees>([^<]+)</(?:[\w-]+:)?LongitudeDegrees>""", RegexOption.IGNORE_CASE)
        val eleRe = Regex("""<(?:[\w-]+:)?AltitudeMeters>([^<]+)</(?:[\w-]+:)?AltitudeMeters>""", RegexOption.IGNORE_CASE)
        val timeRe = Regex("""<(?:[\w-]+:)?Time>([^<]+)</(?:[\w-]+:)?Time>""", RegexOption.IGNORE_CASE)
        for (m in ptRe.findAll(xml)) {
            if (m.groups[1] == null) { out.startSegment(); continue }
            val body = m.groupValues[1]
            val lat = latRe.find(body)?.groupValues?.get(1)?.trim()?.toDoubleOrNull() ?: continue
            val lon = lonRe.find(body)?.groupValues?.get(1)?.trim()?.toDoubleOrNull() ?: continue
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0) continue
            val ele = eleRe.find(body)?.groupValues?.get(1)?.trim()?.toDoubleOrNull()
            val timeMs = timeRe.find(body)?.groupValues?.get(1)?.trim()?.let(::parseIsoTimeMs)
            out.add(ParsedTrackPoint(lat, lon, ele, timeMs))
        }
        return out
    }

    internal fun parseIsoTimeMs(text: String): Long? = runCatching {
        Instant.parse(text).toEpochMilli()
    }.recoverCatching {
        OffsetDateTime.parse(text).toInstant().toEpochMilli()
    }.getOrNull()

    fun summarizePoints(points: List<ParsedTrackPoint>, rawSha256: String, sourceFormat: String): ParsedRideSummary {
        val accumulator = RideAccumulator()
        for (point in points) accumulator.add(point)
        return accumulator.finish(rawSha256, sourceFormat)
    }

    private class RideAccumulator {
        private val preview = ArrayList<ParsedTrackPoint>()
        private var stride = 1
        private var count = 0
        private var last: ParsedTrackPoint? = null
        private var previous: Place? = null
        private var distance = 0.0
        private var firstTime: Long? = null
        private var lastTime: Long? = null
        private var monotone = true
        var hasSamples = false
            private set
        private var measured = false
        private val places = ArrayList<Place>()
        private val along = DoubleArray(CHUNK + 2 * CONTEXT)
        private var cursor = 0
        private var gain = 0.0
        private var low = Double.NaN
        private var high = Double.NaN
        private var rising = false

        fun add(p: ParsedTrackPoint) {
            val before = previous
            val z = p.eleM?.takeIf { it in -450.0..9000.0 }
            val here = Place(p.lon, p.lat, z)
            val step = before?.distance(here) ?: 0.0
            distance += step
            previous = here
            if (z == null) finishRun() else {
                hasSamples = true
                along[places.size] = distance
                places.add(here)
                if (places.size == along.size) {
                    consume(places.size - CONTEXT)
                    places.subList(0, CHUNK).clear()
                    along.copyInto(along, 0, CHUNK, along.size)
                    cursor -= CHUNK
                }
            }
            p.timeMs?.let { time ->
                if (firstTime == null) firstTime = time
                if (time < (lastTime ?: time)) monotone = false
                lastTime = time
            }
            if (count % stride == 0) {
                preview.add(p)
                if (preview.size == MAX_PREVIEW_POINTS * 2) {
                    for (i in 1 until MAX_PREVIEW_POINTS) preview[i] = preview[i * 2]
                    preview.subList(MAX_PREVIEW_POINTS, preview.size).clear()
                    stride *= 2
                }
            }
            last = p
            count++
        }

        fun startSegment() {
            finishRun()
            previous = null
        }

        private fun consume(until: Int) {
            val cleaned = if (places.size < 3) places
                else ElevationAnalysis(places, along, emptySet(), emptyList()).points
            while (cursor < until) {
                val i = cursor++
                val z = cleaned[i].height
                if (z == null) {
                    peak()
                    continue
                }
                if (low.isNaN()) {
                    low = z
                    high = z
                    continue
                }
                if (along[i] > along[i - 1]) measured = true
                if (rising) {
                    if (z > high) high = z
                    else if (high - z > BAND) {
                        gain += high - low
                        low = z
                        rising = false
                    }
                } else {
                    if (z < low) low = z
                    if (z - low > BAND) {
                        rising = true
                        high = z
                    }
                }
            }
        }

        private fun peak() {
            if (rising) gain += high - low
            rising = false
            low = Double.NaN
        }

        private fun finishRun() {
            if (places.isEmpty()) return
            consume(places.size)
            peak()
            cursor = 0
            places.clear()
        }

        fun finish(sha: String, format: String): ParsedRideSummary {
            finishRun()
            if (last != null && (count - 1) % stride != 0) preview.add(last!!)
            val start = firstTime ?: 0L
            val end = lastTime ?: start
            val history = monotone && end > start
            return ParsedRideSummary(sha, format, if (history) start else 0L,
                if (history) ((end - start) / 1000L).toInt() else 0, distance, gain.takeIf { measured },
                encodePolyline6(decimatePoints(preview, MAX_PREVIEW_POINTS)), count, history)
        }

        private companion object {
            const val BAND = 1.5
            const val CHUNK = 8192
            const val CONTEXT = 2048
        }
    }

    /** Two-layer dedup: exact raw SHA-256, OR startTime±5s + duration±5s + distance±1%. */
    fun matchesExistingRide(candidate: RideFingerprint, existing: RideFingerprint): Boolean {
        if (candidate.rawSha256.equals(existing.rawSha256, ignoreCase = true)) return true
        if (candidate.startTimeMs <= 0L || existing.startTimeMs <= 0L) return false
        val startDiffMs = abs(candidate.startTimeMs - existing.startTimeMs)
        val durDiffS = abs(candidate.durationS - existing.durationS)
        val maxDist = maxOf(candidate.distanceM, existing.distanceM, 1.0)
        val distDiffRatio = abs(candidate.distanceM - existing.distanceM) / maxDist
        return startDiffMs <= 5_000L && durDiffS <= 5 && distDiffRatio <= 0.01
    }

    fun decimatePoints(points: List<ParsedTrackPoint>, maxPoints: Int): List<ParsedTrackPoint> {
        if (points.size <= maxPoints || maxPoints < 2) return points
        return (0 until maxPoints).map { i ->
            val idx = ((i.toLong() * points.lastIndex) / (maxPoints - 1)).toInt()
            points[idx]
        }
    }

    fun encodePolyline6(points: List<ParsedTrackPoint>): String {
        val out = StringBuilder()
        var prevLat = 0L
        var prevLon = 0L
        for (p in points) {
            val lat = (p.lat * 1_000_000.0).roundToLong()
            val lon = (p.lon * 1_000_000.0).roundToLong()
            encodeValue(lat - prevLat, out)
            encodeValue(lon - prevLon, out)
            prevLat = lat
            prevLon = lon
        }
        return out.toString()
    }

    fun decodePolyline6(encoded: String): List<Place> {
        val out = ArrayList<Place>()
        var index = 0
        var lat = 0L
        var lon = 0L
        val len = encoded.length
        while (index < len) {
            val dLat = decodeValue(encoded, index) ?: break
            index = dLat.second
            val dLon = decodeValue(encoded, index) ?: break
            index = dLon.second
            lat += dLat.first
            lon += dLon.first
            out.add(Place(lon / 1_000_000.0, lat / 1_000_000.0))
        }
        return out
    }

    private fun encodeValue(value: Long, out: StringBuilder) {
        var v = if (value < 0L) (value shl 1).inv() else value shl 1
        while (v >= 0x20L) {
            out.append(((0x20L or (v and 0x1FL)) + 63L).toInt().toChar())
            v = v shr 5
        }
        out.append((v + 63L).toInt().toChar())
    }

    private fun decodeValue(encoded: String, start: Int): Pair<Long, Int>? {
        var idx = start
        var result = 0L
        var shift = 0
        while (idx < encoded.length) {
            val b = encoded[idx++].code - 63
            result = result or ((b.toLong() and 0x1FL) shl shift)
            shift += 5
            if (b < 0x20) {
                val delta = if ((result and 1L) != 0L) (result shr 1).inv() else result shr 1
                return delta to idx
            }
        }
        return null
    }
}
