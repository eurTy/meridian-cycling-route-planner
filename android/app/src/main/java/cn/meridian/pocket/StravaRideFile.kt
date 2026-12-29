package cn.meridian.pocket

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.File
import java.time.Instant
import javax.xml.parsers.SAXParserFactory

internal class StravaRideFile(val format: String, val bytes: ByteArray)
private fun invalidRide(): Nothing = throw StravaProblem("仅支持含真实时间的骑行记录")

internal fun originalRide(row: MeridianDb.RideRow): StravaRideFile {
    val source = File(row.rawPath)
    if (!source.isFile || source.length() !in 1..MAX_RIDE_FILE_BYTES)
        throw StravaProblem("骑行原文件已不在本机，请使用保留原文件的设备同步")
    val bytes = source.readBytes()
    if (TrackParser.sha256Hex(bytes) != row.rawSha256) throw StravaProblem("骑行原文件已更改")
    return when (row.sourceFormat) {
        "fit" -> {
            val decoded = FitCodec.decode(bytes)
            // FIT file_id type 4 = activity. Sport 2 = cycling, 21 = e-biking.
            if (decoded.fileType != 4 || decoded.session == null || decoded.sport !in listOf(2, 21)) invalidRide()
            val times = decoded.records.mapNotNull { it.timeMs }
            if (times.isEmpty() || times.first() >= times.last() || times.zipWithNext().any { it.second < it.first }) invalidRide()
            StravaRideFile("fit", bytes)
        }
        "tcx", "gpx" -> StravaRideFile("gpx", timedGpx(bytes, row.sourceFormat == "tcx"))
        else -> invalidRide()
    }
}

// Keep original timestamps and track boundaries, never derive times from the map preview.
internal fun timedGpx(bytes: ByteArray, tcx: Boolean): ByteArray {
    val out = StringBuilder("""<?xml version="1.0" encoding="UTF-8"?><gpx version="1.1" creator="Meridian" xmlns="http://www.topografix.com/GPX/1/1"><trk><type>cycling</type>""")
    val track = if (tcx) "Activity" else "trk"
    val segment = if (tcx) "Track" else "trkseg"
    val point = if (tcx) "Trackpoint" else "trkpt"
    var first = 0L
    var last = 0L
    val handler = object : DefaultHandler() {
        private var active = false
        private var part = false
        private var inPoint = false
        private var lat: Double? = null
        private var lon: Double? = null
        private var ele: Double? = null
        private var time: Long? = null
        private val text = StringBuilder()
        override fun resolveEntity(publicId: String?, systemId: String?): InputSource = invalidRide()
        override fun characters(chars: CharArray, start: Int, length: Int) { text.append(chars, start, length) }
        override fun startElement(uri: String, name: String, qName: String, attrs: Attributes) {
            text.setLength(0)
            when (name) {
                track -> {
                    if (tcx && !attrs.getValue("Sport").equals("Biking", true)) invalidRide()
                    active = true
                }
                segment -> if (active) { part = true; out.append("<trkseg>") }
                point -> if (part) {
                    inPoint = true
                    lat = attrs.getValue("lat")?.toDoubleOrNull()
                    lon = attrs.getValue("lon")?.toDoubleOrNull()
                    ele = null
                    time = null
                }
            }
        }
        override fun endElement(uri: String, name: String, qName: String) {
            val value = text.toString().trim()
            when (name) {
                track -> active = false
                segment -> if (part) { part = false; out.append("</trkseg>") }
                "type" -> if (!tcx && active && !part && value.isNotEmpty() &&
                    !value.matches(Regex("1|ride|cycling|biking|bike|bicycle|mountainbike|roadbike|virtualride|ebikeride|骑行", RegexOption.IGNORE_CASE))) invalidRide()
                "LatitudeDegrees" -> lat = value.toDoubleOrNull()
                "LongitudeDegrees" -> lon = value.toDoubleOrNull()
                "ele", "AltitudeMeters" -> ele = value.toDoubleOrNull()
                "time", "Time" -> if (inPoint) time = TrackParser.parseIsoTimeMs(value)
                point -> if (inPoint) {
                    inPoint = false
                    val t = time ?: return
                    val y = lat ?: return
                    val x = lon ?: return
                    if (y !in -90.0..90.0 || x !in -180.0..180.0) return
                    if (t <= 0 || t < last) invalidRide()
                    if (first == 0L) first = t
                    last = t
                    out.append("<trkpt lat=\"$y\" lon=\"$x\">")
                    ele?.takeIf { it.isFinite() }?.let { out.append("<ele>$it</ele>") }
                    out.append("<time>").append(Instant.ofEpochMilli(t)).append("</time></trkpt>")
                }
            }
        }
    }
    val parser = SAXParserFactory.newInstance().apply { isNamespaceAware = true }.newSAXParser()
    try { parser.parse(bytes.inputStream(), handler) } catch (_: Exception) { invalidRide() }
    if (last <= first) invalidRide()
    return out.append("</trk></gpx>").toString().toByteArray()
}
