package cn.meridian.pocket

import java.io.BufferedInputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant
import java.time.OffsetDateTime
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt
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
        val points = decoded.records.mapNotNull { r ->
            if (r.lat == null || r.lon == null) null
            else ParsedTrackPoint(r.lat, r.lon, r.altitudeM, r.timeMs)
        }
        val summary = summarizePoints(points, sha, "fit")
        val ses = decoded.session
        return summary.copy(
            startTimeMs = if (summary.startTimeMs > 0L) summary.startTimeMs else (ses?.startTimeMs ?: 0L),
            durationS = if (summary.durationS > 0) summary.durationS else (ses?.elapsedS?.toInt() ?: 0),
            distanceM = if (summary.distanceM > 0.0) summary.distanceM else (ses?.distanceM ?: 0.0),
            ascentM = summary.ascentM ?: ses?.ascentM
        )
    }

    fun parseXmlStream(
        input: InputStream,
        rawSha256: String,
        format: ExternalTrackFormat
    ): ParsedRideSummary {
        val points = ArrayList<ParsedTrackPoint>()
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
        return summarizePoints(points, rawSha256, fmtStr)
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
            return summarizePoints(pts, sha, if (format == ExternalTrackFormat.TCX) "tcx" else "gpx")
        }
        throw pullResult.exceptionOrNull()!!
    }

    private fun parseGpxPull(p: XmlPullParser, out: MutableList<ParsedTrackPoint>) {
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

    private fun parseTcxPull(p: XmlPullParser, out: MutableList<ParsedTrackPoint>) {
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
    private fun scanGpxStreaming(xml: String): List<ParsedTrackPoint> {
        val out = ArrayList<ParsedTrackPoint>()
        val ptRe = Regex("""<(?:[\w-]+:)?(?:trkpt|rtept)\b([^>]*)>(.*?)</(?:[\w-]+:)?(?:trkpt|rtept)>|<(?:[\w-]+:)?(?:trkpt|rtept)\b([^>]*)/?>""", RegexOption.DOT_MATCHES_ALL)
        val latRe = Regex("""\blat\s*=\s*["']([^"']+)["']""")
        val lonRe = Regex("""\blon\s*=\s*["']([^"']+)["']""")
        val eleRe = Regex("""<(?:[\w-]+:)?ele>([^<]+)</(?:[\w-]+:)?ele>""")
        val timeRe = Regex("""<(?:[\w-]+:)?time>([^<]+)</(?:[\w-]+:)?time>""")
        for (m in ptRe.findAll(xml)) {
            val attrs = m.groupValues[1].ifEmpty { m.groupValues[3] }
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

    private fun scanTcxStreaming(xml: String): List<ParsedTrackPoint> {
        val out = ArrayList<ParsedTrackPoint>()
        val ptRe = Regex("""<(?:[\w-]+:)?Trackpoint\b[^>]*>(.*?)</(?:[\w-]+:)?Trackpoint>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val latRe = Regex("""<(?:[\w-]+:)?LatitudeDegrees>([^<]+)</(?:[\w-]+:)?LatitudeDegrees>""", RegexOption.IGNORE_CASE)
        val lonRe = Regex("""<(?:[\w-]+:)?LongitudeDegrees>([^<]+)</(?:[\w-]+:)?LongitudeDegrees>""", RegexOption.IGNORE_CASE)
        val eleRe = Regex("""<(?:[\w-]+:)?AltitudeMeters>([^<]+)</(?:[\w-]+:)?AltitudeMeters>""", RegexOption.IGNORE_CASE)
        val timeRe = Regex("""<(?:[\w-]+:)?Time>([^<]+)</(?:[\w-]+:)?Time>""", RegexOption.IGNORE_CASE)
        for (m in ptRe.findAll(xml)) {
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
        var distM = 0.0
        for (i in 1 until points.size) {
            distM += haversineM(points[i - 1].lat, points[i - 1].lon, points[i].lat, points[i].lon)
        }

        val timed = points.mapNotNull { it.timeMs }
        val isMonotonicRide = timed.size >= 2 && isMostlyMonotonic(timed)
        val startTimeMs = if (isMonotonicRide) timed.first() else 0L
        val durationS = if (isMonotonicRide) ((timed.last() - timed.first()) / 1000L).coerceAtLeast(0L).toInt() else 0
        val ascentM = computeHysteresisAscent(points)
        val preview = encodePolyline6(decimatePoints(points, MAX_PREVIEW_POINTS))

        return ParsedRideSummary(
            rawSha256 = rawSha256,
            sourceFormat = sourceFormat,
            startTimeMs = startTimeMs,
            durationS = durationS,
            distanceM = distM,
            ascentM = ascentM,
            previewPolyline = preview,
            pointCount = points.size,
            isRideHistory = isMonotonicRide
        )
    }

    private fun isMostlyMonotonic(times: List<Long>): Boolean {
        if (times.size < 2 || times.last() <= times.first()) return false
        var backward = 0
        for (i in 1 until times.size) {
            if (times[i] < times[i - 1]) backward++
        }
        return backward == 0
    }

    private fun computeHysteresisAscent(points: List<ParsedTrackPoint>): Double? {
        val eles = points.mapNotNull { it.eleM }
        if (eles.size < 2) return null
        var gain = 0.0
        var low = eles[0]
        var high = eles[0]
        for (i in 1 until eles.size) {
            val e = eles[i]
            if (e > high) {
                high = e
            } else if (high - e >= 1.5) {
                if (high - low >= 1.5) gain += high - low
                low = e
                high = e
            }
            if (e < low) low = e
        }
        if (high - low >= 1.5) gain += high - low
        return gain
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

    private fun haversineM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            sin(dLon / 2) * sin(dLon / 2)
        return 2 * r * atan2(sqrt(a), sqrt((1 - a).coerceAtLeast(0.0)))
    }
}
