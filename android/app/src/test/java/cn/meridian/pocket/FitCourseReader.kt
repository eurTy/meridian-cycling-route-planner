package cn.meridian.pocket

import java.nio.ByteBuffer
import java.nio.ByteOrder

internal data class CoursePoint(val name: String, val type: Int, val distanceM: Double)
internal data class CourseSummary(val recordsM: List<Double>, val lapsM: List<Double>, val cues: List<CoursePoint>,
                                  val title:String,val serial:Long)

// The activity decoder skips course points, laps and records at (0, 0). Read those
// from the actual Course messages as well, including the first point of these fixtures.
internal fun readCourse(bytes: ByteArray): CourseSummary {
    val decoded = FitCodec.decode(bytes)
    val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    fun byte() = data.get().toInt() and 255
    val headerSize = byte()
    val end = headerSize + data.getInt(4)
    check(end + 2 == bytes.size) { "Incomplete FIT course" }
    data.position(headerSize)
    data class Definition(val global: Int, val fields: List<Pair<Int, Int>>)
    val definitions = mutableMapOf<Int, Definition>()
    val records = mutableListOf<Double>()
    val laps = mutableListOf<Double>()
    val cues = mutableListOf<CoursePoint>()
    var title=""
    var serial=0L
    while (data.position() < end) {
        val header = byte()
        check(header and 0xb0 == 0) { "Unexpected FIT message header $header" }
        val local = header and 15
        if (header and 0x40 != 0) {
            check(byte() == 0 && byte() == 0) { "Expected little-endian FIT definition" }
            val global = data.short.toInt() and 65535
            val fields = List(byte()) {
                val field = byte() to byte()
                byte() // base type
                field
            }
            definitions[local] = Definition(global, fields)
            continue
        }
        val definition = definitions.getValue(local)
        val fields = definition.fields.associate { (number, size) ->
            number to ByteArray(size).also { data.get(it) }
        }
        fun metres(field: Int): Double {
            val raw = ByteBuffer.wrap(fields.getValue(field)).order(ByteOrder.LITTLE_ENDIAN).int
            return Integer.toUnsignedLong(raw) / 100.0
        }
        when (definition.global) {
            0 -> serial=Integer.toUnsignedLong(ByteBuffer.wrap(fields.getValue(3)).order(ByteOrder.LITTLE_ENDIAN).int)
            31 -> title=fields.getValue(5).decodeToString().substringBefore('\u0000')
            19 -> laps.add(metres(9))
            20 -> records.add(metres(5))
            32 -> cues.add(CoursePoint(fields.getValue(6).decodeToString().substringBefore('\u0000'),
                fields.getValue(5).single().toInt() and 255, metres(4)))
        }
    }
    check(data.position() == end && records.size >= 2 && laps.isNotEmpty())
    check(decoded.records.last().distanceM == records.last()) { "FIT record decoders disagree" }
    return CourseSummary(records, laps, cues,title,serial)
}
