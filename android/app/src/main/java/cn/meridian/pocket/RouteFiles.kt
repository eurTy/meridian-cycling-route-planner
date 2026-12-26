package cn.meridian.pocket

import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.*

data class ImportedGpx(val title: String, val nodes: List<Place>)

object RouteFiles {
    const val MAX_FIT_COURSE_POINTS = 100

    fun safeExportFileName(
        ext: String,
        at: java.time.LocalDateTime = java.time.LocalDateTime.now()
    ): String {
        val cleanExt = ext.trim().trimStart('.').lowercase().ifBlank { "fit" }
        return String.format(
            java.util.Locale.US,
            "Meridian_%04d%02d%02d_%02d%02d.%s",
            at.year, at.monthValue, at.dayOfMonth, at.hour, at.minute, cleanExt
        )
    }

    fun fileName(title:String,track:Track,ext:String,date:java.time.LocalDate=java.time.LocalDate.now()):String {
        val safe=title.map{if(it.code<32||it in "/\\:*?\"<>|")'_' else it}.joinToString("").trim(' ','.').take(48).ifBlank {"Meridian"}
        return String.format(java.util.Locale.US,"%s-%.1fkm-%02d%02d.%s",safe,track.meters/1000,date.monthValue,date.dayOfMonth,ext)
    }
    private fun xmlEscape(raw: String): String =
        raw.filter { it.code >= 32 }.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    fun gpx(route: Track, title: String = "我的骑行路线", cuePoints: List<CuePoint> = emptyList()): ByteArray = buildString {
        append("""<?xml version="1.0" encoding="UTF-8"?>""")
        append("""<gpx creator="Meridian Android 0.4" version="1.1" xmlns="http://www.topografix.com/GPX/1/1">""")
        for (cp in cuePoints) {
            append("""<wpt lat="${cp.point.lat}" lon="${cp.point.lon}"><name>${xmlEscape(formatCueDisplayText(cp.kind, cp.text))}</name></wpt>""")
            append('\n')
        }
        val name = xmlEscape(title)
        append("<trk><name>$name</name><trkseg>")
        for (p in route.nodes) {
            append("""<trkpt lat="${p.lat}" lon="${p.lon}">""")
            p.height?.let { append("<ele>$it</ele>") }
            append("</trkpt>\n")
        }
        append("</trkseg></trk></gpx>")
    }.toByteArray(StandardCharsets.UTF_8)

    fun parseGpx(input: InputStream): ImportedGpx {
        val maxBytes = 16 * 1024 * 1024
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16384)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            require(out.size() + n <= maxBytes) { "GPX 文件超过 16 MiB 上限" }
            out.write(buf, 0, n)
        }
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isExpandEntityReferences = false
            runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
        }
        val doc = try {
            factory.newDocumentBuilder().parse(ByteArrayInputStream(out.toByteArray()))
        } catch (_: Exception) {
            throw IllegalArgumentException("GPX 文件格式无效")
        }
        fun firstText(parent: Element?, tag: String): String? {
            if (parent == null) return null
            val list = parent.getElementsByTagNameNS("*", tag)
            if (list.length == 0) return null
            return list.item(0)?.textContent?.trim()?.takeIf { it.isNotEmpty() }
        }
        val trks = doc.getElementsByTagNameNS("*", "trk")
        val metadata = doc.getElementsByTagNameNS("*", "metadata")
        val title = (firstText(if (trks.length > 0) trks.item(0) as? Element else null, "name")
            ?: firstText(if (metadata.length > 0) metadata.item(0) as? Element else null, "name")
            ?: "导入的 GPX 轨迹").take(48)
        val rawPts = doc.getElementsByTagNameNS("*", "trkpt").let {
            if (it.length > 0) it else doc.getElementsByTagNameNS("*", "rtept")
        }
        require(rawPts.length >= 2) { "GPX 未包含有效轨迹点" }
        val nodes = mutableListOf<Place>()
        for (i in 0 until rawPts.length) {
            val el = rawPts.item(i) as? Element ?: continue
            val lat = el.getAttribute("lat").toDoubleOrNull()
            val lon = el.getAttribute("lon").toDoubleOrNull()
            require(lat != null && lon != null && lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0) {
                "GPX 坐标超出范围"
            }
            val ele = firstText(el, "ele")?.toDoubleOrNull()?.takeIf { it.isFinite() && it in -1000.0..12000.0 }
            val next = Place(lon, lat, ele)
            val prev = nodes.lastOrNull()
            if (prev == null || prev.lon != next.lon || prev.lat != next.lat) {
                nodes.add(next)
                require(nodes.size <= 150000) { "GPX 轨迹点超过 150,000 上限" }
            }
        }
        require(nodes.size >= 2) { "GPX 有效轨迹点不足" }
        return ImportedGpx(title, nodes)
    }

    private class Buffer : ByteArrayOutputStream() {
        fun le(n: Number, count: Int) {
            val v = n.toLong()
            repeat(count) { write((v ushr (it * 8)).toInt() and 0xff) }
        }
        fun definition(local: Int, global: Int, vararg fields: Int) {
            write(0x40 or local)
            le(0,2)
            le(global,2)
            write(fields.size/3)
            fields.forEach { write(it) }
        }
        fun crc() {
            var state=0
            for (i in 0 until size()) {
                state = state xor (buf[i].toInt() and 255)
                repeat(8) { state = if(state and 1 == 1) (state ushr 1) xor 0xa001 else state ushr 1 }
            }
            le(state,2)
        }
    }

    // FIT Course timestamps encode a virtual 5 m/s rider, never a recorded activity.
    fun fit(
        route: Track,
        unix: Long=System.currentTimeMillis()/1000,
        title:String="Meridian",
        points:List<Pin> = emptyList(),
        cuePoints:List<CuePoint> = emptyList()
    ): ByteArray {
        fun label(name:String):ByteArray{
            var s=name.filter{it.code>=32}.take(31)
            while(s.toByteArray().size>31)s=s.dropLast(1)
            return s.toByteArray().copyOf(32)
        }
        val t = unix-631065600L
        val data = Buffer()
        val enum = 0
        val u16 = 0x84; val u32 = 0x86; val i32 = 0x85
        fun semi(d: Double) = (d * (2147483648.0 / 180.0)).roundToLong()
        fun ts(i: Int) = t+(route.along[i]/5.0).roundToLong()
        with(data) {
            definition(0,0, 0,1,enum, 1,2,u16, 2,2,u16, 3,4,0x8c, 4,4,u32)
            write(0); write(6); le(255,2); le(1,2); le(1,4); le(t,4)
            definition(1,31, 4,1,enum, 5,32,7)
            write(1); write(2); write(label(title))
            definition(2,19, 253,4,u32, 2,4,u32, 3,4,i32, 4,4,i32, 5,4,i32, 6,4,i32,
                7,4,u32, 8,4,u32, 9,4,u32, 21,2,u16, 22,2,u16, 25,1,enum)
            val end=ts(route.nodes.lastIndex)
            write(2); le(end,4); le(t,4)
            for(p in listOf(route.nodes.first(),route.nodes.last())) {
                le(semi(p.lat),4); le(semi(p.lon),4)
            }
            repeat(2) { le((end-t)*1000,4) }
            le((route.meters*100).roundToLong(),4)
            le(if(route.complete) route.ascent.coerceAtMost(65534) else 65535,2)
            le(if(route.complete) route.descent.coerceAtMost(65534) else 65535,2); write(2)
            definition(3,21, 253,4,u32, 0,1,enum, 1,1,enum)
            write(3); le(t,4); write(0); write(0)
            definition(4,20, 253,4,u32, 0,4,i32, 1,4,i32, 2,2,u16, 5,4,u32)
            definition(5,32, 254,2,u16, 1,4,u32, 2,4,i32, 3,4,i32, 4,4,u32, 5,1,enum, 6,32,7)
            val pinCues=match(route.nodes,points.map{it.point}).mapIndexed { n,h->
                val i=when(n){0->0;points.lastIndex->route.nodes.lastIndex;else->if(h.fraction>.5)h.end else h.end-1}
                val cue=points[n].label.ifBlank{when(n){0->"起点";points.lastIndex->"终点";else->"途经点 $n"}}
                i to (0 to cue)
            }
            val userCues=cuePoints.map { cp->
                val idx=route.nodes.indices.minBy { route.nodes[it].distance(cp.point) }
                val text=formatCueDisplayText(cp.kind, cp.text)
                idx to (cp.kind.fitTypeByte to text)
            }
            val rawCues = (pinCues + userCues).sortedBy { it.first }
            val cappedCues = if (rawCues.size <= MAX_FIT_COURSE_POINTS) {
                rawCues
            } else {
                val first = rawCues.first()
                val last = rawCues.last()
                val middle = rawCues.subList(1, rawCues.lastIndex)
                val keepMiddle = MAX_FIT_COURSE_POINTS - 2
                val sampled = (0 until keepMiddle).map { slot ->
                    val pos = if (keepMiddle == 1) 0 else ((slot.toLong() * (middle.size - 1)) / (keepMiddle - 1)).toInt()
                    middle[pos]
                }
                buildList(MAX_FIT_COURSE_POINTS) {
                    add(first)
                    addAll(sampled)
                    add(last)
                }
            }
            val cues = cappedCues.groupBy({ it.first }, { it.second })
            var count=0
            route.nodes.forEachIndexed { i,p ->
                write(4); le(ts(i),4); le(semi(p.lat),4); le(semi(p.lon),4)
                le(p.height?.let { ((it+500)*5).roundToInt().takeIf { raw -> raw in 0..65534 } } ?: 65535,2)
                le((route.along[i]*100).roundToLong(),4)
                for((typeByte, name) in cues[i].orEmpty()){
                    write(5); le(count++,2); le(ts(i),4);le(semi(p.lat),4);le(semi(p.lon),4)
                    le((route.along[i]*100).roundToLong(),4); write(typeByte); write(label(name))
                }
            }
            write(3); le(end,4); write(0); write(4)
        }
        return Buffer().apply {
            write(14); write(0x10); le(2100,2); le(data.size(),4); write(".FIT".toByteArray())
            crc(); data.writeTo(this); crc()
        }.toByteArray()
    }
}
