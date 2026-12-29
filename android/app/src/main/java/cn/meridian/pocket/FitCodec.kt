package cn.meridian.pocket

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * Pure Kotlin lightweight FIT binary decoder (zero `android.*` dependencies).
 * Decodes only `record` (mesg 20) and `session` (mesg 18) messages while cleanly skipping
 * unknown fields, developer_data fields, and compressed-timestamp headers.
 */
object FitCodec {
    const val FIT_EPOCH_UNIX_OFFSET_S: Long = 631_065_600L // 1989-12-31T00:00:00Z
    const val SEMICIRCLE_TO_DEG: Double = 180.0 / 2_147_483_648.0

    private const val MESG_SESSION = 18
    private const val MESG_RECORD = 20

    private const val INVALID_SINT32 = 0x7FFF_FFFF
    private const val INVALID_UINT32 = 0xFFFF_FFFFL
    private const val INVALID_UINT16 = 0xFFFF

    private data class FieldDef(val num: Int, val size: Int, val baseType: Int)
    private data class MesgDef(
        val globalMesgNum: Int,
        val bigEndian: Boolean,
        val fields: List<FieldDef>,
        val devFieldBytes: Int
    )

    data class FitRecord(
        val lat: Double?,
        val lon: Double?,
        val altitudeM: Double?,
        val timeMs: Long?,
        val distanceM: Double?
    )

    data class FitSession(
        val startTimeMs: Long?,
        val elapsedS: Double?,
        val distanceM: Double?,
        val ascentM: Double?
    )

    data class FitDecodeResult(
        val records: List<FitRecord>,
        val session: FitSession?,
        val fileType: Int? = null,
        val sport: Int? = null
    )

    fun isFitBytes(bytes: ByteArray): Boolean {
        if (bytes.size < 14) return false
        val headerSize = bytes[0].toInt() and 0xFF
        if (headerSize < 12 || headerSize > bytes.size) return false
        return bytes[8] == '.'.code.toByte() &&
            bytes[9] == 'F'.code.toByte() &&
            bytes[10] == 'I'.code.toByte() &&
            bytes[11] == 'T'.code.toByte()
    }

    fun decode(bytes: ByteArray): FitDecodeResult {
        require(isFitBytes(bytes)) { "文件不是有效的骑行记录" }
        val headerSize = bytes[0].toInt() and 0xFF
        val dataSize = ByteBuffer.wrap(bytes, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFF_FFFFL
        val endPos = (headerSize.toLong() + dataSize).coerceAtMost(bytes.size.toLong()).toInt()
        require(endPos > headerSize) { "骑行记录内容为空" }

        val defs = HashMap<Int, MesgDef>()
        val records = ArrayList<FitRecord>()
        var session: FitSession? = null
        var fileType: Int? = null
        var sport: Int? = null
        var lastTimestampS: Long? = null

        var pos = headerSize
        while (pos < endPos) {
            val hdr = bytes[pos++].toInt() and 0xFF
            val isCompressedTs = (hdr and 0x80) != 0

            if (isCompressedTs) {
                val localMesg = (hdr shr 5) and 0x03
                val timeOffset = (hdr and 0x1F).toLong()
                val def = defs[localMesg] ?: break
                val baseTs = lastTimestampS
                if (baseTs != null) {
                    val low5 = baseTs and 0x1FL
                    val nextTs = if (timeOffset >= low5) {
                        (baseTs and 0x1FL.inv()) or timeOffset
                    } else {
                        ((baseTs and 0x1FL.inv()) + 32L) or timeOffset
                    }
                    lastTimestampS = nextTs
                }
                val (parsedRec, parsedSes, nextPos) = readDataMessage(bytes, pos, endPos, def, lastTimestampS)
                pos = nextPos
                if (parsedRec != null) {
                    if (parsedRec.timeMs != null) {
                        lastTimestampS = parsedRec.timeMs / 1000L - FIT_EPOCH_UNIX_OFFSET_S
                    }
                    if (parsedRec.lat != null && parsedRec.lon != null) records.add(parsedRec)
                }
                if (parsedSes != null) session = parsedSes
                continue
            }

            val isDefinition = (hdr and 0x40) != 0
            val hasDevFields = (hdr and 0x20) != 0
            val localMesg = hdr and 0x0F

            if (isDefinition) {
                if (pos + 5 > endPos) break
                pos++ // reserved byte
                val architecture = bytes[pos++].toInt() and 0xFF
                val bigEndian = architecture == 1
                val globalMesgNum = readU16(bytes, pos, bigEndian)
                pos += 2
                val numFields = bytes[pos++].toInt() and 0xFF
                if (pos + numFields * 3 > endPos) break
                val fields = ArrayList<FieldDef>(numFields)
                for (i in 0 until numFields) {
                    val fNum = bytes[pos++].toInt() and 0xFF
                    val fSize = bytes[pos++].toInt() and 0xFF
                    val fType = bytes[pos++].toInt() and 0xFF
                    fields.add(FieldDef(fNum, fSize, fType))
                }
                var devBytes = 0
                if (hasDevFields) {
                    if (pos >= endPos) break
                    val numDevFields = bytes[pos++].toInt() and 0xFF
                    if (pos + numDevFields * 3 > endPos) break
                    for (i in 0 until numDevFields) {
                        pos++ // field number
                        val dSize = bytes[pos++].toInt() and 0xFF
                        pos++ // developer data index
                        devBytes += dSize
                    }
                }
                defs[localMesg] = MesgDef(globalMesgNum, bigEndian, fields, devBytes)
            } else {
                val def = defs[localMesg] ?: break
                if (def.globalMesgNum == 0 || def.globalMesgNum == MESG_SESSION) {
                    var at = pos
                    for (f in def.fields) {
                        if (f.size == 1 && at < endPos) {
                            val value = bytes[at].toInt() and 255
                            if (def.globalMesgNum == 0 && f.num == 0) fileType = value
                            if (def.globalMesgNum == MESG_SESSION && f.num == 5) sport = value
                        }
                        at += f.size
                    }
                }
                val (parsedRec, parsedSes, nextPos) = readDataMessage(bytes, pos, endPos, def, lastTimestampS)
                pos = nextPos
                if (parsedRec != null) {
                    if (parsedRec.timeMs != null) {
                        lastTimestampS = parsedRec.timeMs / 1000L - FIT_EPOCH_UNIX_OFFSET_S
                    }
                    if (parsedRec.lat != null && parsedRec.lon != null) records.add(parsedRec)
                }
                if (parsedSes != null) session = parsedSes
            }
        }

        return FitDecodeResult(records, session, fileType, sport)
    }

    private fun readDataMessage(
        bytes: ByteArray,
        startPos: Int,
        endPos: Int,
        def: MesgDef,
        inheritedTsS: Long?
    ): Triple<FitRecord?, FitSession?, Int> {
        var pos = startPos
        val needed = def.fields.sumOf { it.size } + def.devFieldBytes
        if (pos + needed > endPos) return Triple(null, null, endPos)

        if (def.globalMesgNum != MESG_RECORD && def.globalMesgNum != MESG_SESSION) {
            return Triple(null, null, pos + needed)
        }

        val be = def.bigEndian
        if (def.globalMesgNum == MESG_RECORD) {
            var lat: Double? = null
            var lon: Double? = null
            var alt: Double? = null
            var enhAlt: Double? = null
            var dist: Double? = null
            var tsS: Long? = inheritedTsS

            for (f in def.fields) {
                when (f.num) {
                    253 -> if (f.size == 4) {
                        val raw = readU32(bytes, pos, be)
                        if (raw != INVALID_UINT32 && raw > 0L) tsS = raw
                    }
                    0 -> if (f.size == 4) {
                        val raw = readS32(bytes, pos, be)
                        if (raw != INVALID_SINT32) {
                            val deg = raw * SEMICIRCLE_TO_DEG
                            if (deg in -90.0..90.0) lat = deg
                        }
                    }
                    1 -> if (f.size == 4) {
                        val raw = readS32(bytes, pos, be)
                        if (raw != INVALID_SINT32) {
                            val deg = raw * SEMICIRCLE_TO_DEG
                            if (deg in -180.0..180.0) lon = deg
                        }
                    }
                    2 -> if (f.size == 2) {
                        val raw = readU16(bytes, pos, be)
                        if (raw != INVALID_UINT16) alt = raw / 5.0 - 500.0
                    }
                    78 -> if (f.size == 4) {
                        val raw = readU32(bytes, pos, be)
                        if (raw != INVALID_UINT32) enhAlt = raw / 5.0 - 500.0
                    }
                    5 -> if (f.size == 4) {
                        val raw = readU32(bytes, pos, be)
                        if (raw != INVALID_UINT32) dist = raw / 100.0
                    }
                }
                pos += f.size
            }
            pos += def.devFieldBytes
            val finalLat = if (lat != null && lon != null && !(abs(lat) < 1e-6 && abs(lon) < 1e-6)) lat else null
            val finalLon = if (finalLat != null) lon else null
            val timeMs = tsS?.let { (it + FIT_EPOCH_UNIX_OFFSET_S) * 1000L }
            return Triple(FitRecord(finalLat, finalLon, enhAlt ?: alt, timeMs, dist), null, pos)
        } else {
            var startTimeS: Long? = null
            var elapsedS: Double? = null
            var timerS: Double? = null
            var distM: Double? = null
            var ascentM: Double? = null

            for (f in def.fields) {
                when (f.num) {
                    2 -> if (f.size == 4) {
                        val raw = readU32(bytes, pos, be)
                        if (raw != INVALID_UINT32 && raw > 0L) startTimeS = raw
                    }
                    7 -> if (f.size == 4) {
                        val raw = readU32(bytes, pos, be)
                        if (raw != INVALID_UINT32) elapsedS = raw / 1000.0
                    }
                    8 -> if (f.size == 4) {
                        val raw = readU32(bytes, pos, be)
                        if (raw != INVALID_UINT32) timerS = raw / 1000.0
                    }
                    9 -> if (f.size == 4) {
                        val raw = readU32(bytes, pos, be)
                        if (raw != INVALID_UINT32) distM = raw / 100.0
                    }
                    22 -> if (f.size == 2) {
                        val raw = readU16(bytes, pos, be)
                        if (raw != INVALID_UINT16) ascentM = raw.toDouble()
                    }
                }
                pos += f.size
            }
            pos += def.devFieldBytes
            val startMs = startTimeS?.let { (it + FIT_EPOCH_UNIX_OFFSET_S) * 1000L }
            return Triple(null, FitSession(startMs, elapsedS ?: timerS, distM, ascentM), pos)
        }
    }

    private fun readU16(bytes: ByteArray, offset: Int, bigEndian: Boolean): Int {
        val b0 = bytes[offset].toInt() and 0xFF
        val b1 = bytes[offset + 1].toInt() and 0xFF
        return if (bigEndian) (b0 shl 8) or b1 else (b1 shl 8) or b0
    }

    private fun readS32(bytes: ByteArray, offset: Int, bigEndian: Boolean): Int {
        val b0 = bytes[offset].toInt() and 0xFF
        val b1 = bytes[offset + 1].toInt() and 0xFF
        val b2 = bytes[offset + 2].toInt() and 0xFF
        val b3 = bytes[offset + 3].toInt() and 0xFF
        return if (bigEndian) (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
        else (b3 shl 24) or (b2 shl 16) or (b1 shl 8) or b0
    }

    private fun readU32(bytes: ByteArray, offset: Int, bigEndian: Boolean): Long =
        readS32(bytes, offset, bigEndian).toLong() and 0xFFFF_FFFFL
}
