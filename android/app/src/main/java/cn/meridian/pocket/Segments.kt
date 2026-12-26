package cn.meridian.pocket

import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.zip.CRC32
import kotlin.math.abs
import kotlin.math.floor

private fun segmentName(x: Int, y: Int): String {
    val west = Math.floorMod(x + 36, 72) * 5 - 180
    val south = y.coerceIn(-18, 17) * 5
    return (if (west < 0) "W" else "E") + abs(west) + (if (south < 0) "_S" else "_N") + abs(south) + ".rd5"
}

private val rd5Name = Regex("""([EW])([0-9]{1,3})_([NS])([0-9]{1,2})\.rd5""")

internal fun validTileName(name: String): Boolean {
    val (ew, lon, ns, lat) = rd5Name.matchEntire(name)?.destructured ?: return false
    val west = lon.toInt() * if (ew == "W") -1 else 1
    val south = lat.toInt() * if (ns == "S") -1 else 1
    return name == segmentName(west / 5, south / 5)
}

fun viewportTiles(west: Double, south: Double, east: Double, north: Double): List<String> {
    require(west.isFinite() && east.isFinite() && south.isFinite() && north.isFinite() && south <= north)
    val a = floor(west / 5).toInt()
    val b = floor((if (east < west) east + 360 else east) / 5).toInt().coerceAtMost(a + 71)
    val from = floor(south / 5).toInt().coerceIn(-18, 17)
    val to = floor(north / 5).toInt().coerceIn(-18, 17)
    return buildList { for (y in from..to) for (x in a..b) add(segmentName(x, y)) }
}

private fun wrapLon(lon: Double): Double =
    if (lon in -180.0..<180.0) lon else ((lon + 180.0) % 360.0 + 360.0) % 360.0 - 180.0

private fun tileNameForCoord(lon: Double, lat: Double): String {
    val west = floor(wrapLon(lon) / 5.0).toInt()
    val south = floor(lat.coerceIn(-90.0, 89.999999) / 5.0).toInt().coerceIn(-18, 17)
    return segmentName(west, south)
}

private fun addBoundaryCrossings(crossings: MutableList<Double>, start: Double, end: Double) {
    if (start == end) return
    val lo = minOf(start, end)
    val hi = maxOf(start, end)
    var edge = (floor(lo / 5.0) + 1.0) * 5.0
    while (edge < hi) {
        crossings.add((edge - start) / (end - start))
        edge += 5.0
    }
}

private fun addBufferedTiles(out: MutableSet<String>, lon: Double, lat: Double, bufferKm: Double) {
    out.add(tileNameForCoord(lon, lat))
    if (bufferKm <= 0.0) return
    val dLat = bufferKm / 111.0
    val cosLat = kotlin.math.cos(Math.toRadians(lat.coerceIn(-85.0, 85.0))).coerceAtLeast(0.1)
    val dLon = bufferKm / (111.0 * cosLat)
    out.add(tileNameForCoord(lon - dLon, lat))
    out.add(tileNameForCoord(lon + dLon, lat))
    out.add(tileNameForCoord(lon, (lat - dLat).coerceIn(-89.9, 89.9)))
    out.add(tileNameForCoord(lon, (lat + dLat).coerceIn(-89.9, 89.9)))
}

/**
 * Segment-crossing 5°×5° RD5 selector ported from desktop `brouterTileNames`, with optional buffer (default 2 km).
 * Significantly reduces tile count on diagonal cross-province routes compared to a bounding box.
 */
fun requiredTiles(points: List<Place>, bufferKm: Double = 2.0): List<String> {
    if (points.isEmpty()) return emptyList()
    val tiles = LinkedHashSet<String>()
    for (p in points) {
        require(p.lon in -180.0..180.0 && p.lat in -90.0..90.0) { "路点坐标无效" }
        addBufferedTiles(tiles, p.lon, p.lat, bufferKm)
    }
    for (i in 1 until points.size) {
        val a = points[i - 1]
        val b = points[i]
        val deltaLon = wrapLon(b.lon - a.lon)
        val deltaLat = b.lat - a.lat
        val crossings = mutableListOf(0.0, 1.0)
        addBoundaryCrossings(crossings, a.lon, a.lon + deltaLon)
        addBoundaryCrossings(crossings, a.lat, b.lat)
        crossings.sort()
        for (k in 1 until crossings.size) {
            val t0 = crossings[k - 1]
            val t1 = crossings[k]
            if (t1 - t0 <= 1e-12) continue
            val mid = (t0 + t1) / 2.0
            val mLon = wrapLon(a.lon + mid * deltaLon)
            val mLat = a.lat + mid * deltaLat
            addBufferedTiles(tiles, mLon, mLat, bufferKm)
            if (k < crossings.lastIndex) {
                val cLon = wrapLon(a.lon + t1 * deltaLon)
                val cLat = a.lat + t1 * deltaLat
                addBufferedTiles(tiles, cLon, cLat, bufferKm)
            }
        }
    }
    return tiles.toList()
}

internal const val MAX_RD5_BYTES = 1024L * 1024 * 1024
private const val HEADER_SIZE = 25 * 8
private const val FOOTER_SIZE = 12 + 25 * 4
private const val LOOKUP_MAJOR = 11

private fun crc(bytes: ByteArray) = CRC32().apply { update(bytes) }.value.toInt().inv()

/** BRouter's 25 top-level offsets are big-endian 48-bit file positions. */
internal fun verifyRd5(file: File, downloaded: Boolean = false, guard: () -> Unit = {}) {
    val size = file.length()
    require(size in (HEADER_SIZE + 1L)..MAX_RD5_BYTES) { "路网文件大小异常" }
    val header = ByteArray(HEADER_SIZE)
    val ends = LongArray(25)
    val checksums = IntArray(25)
    var divisor = 80
    var hasFooter = false
    guard()
    RandomAccessFile(file, "r").use { f ->
        f.readFully(header)
        val index = ByteBuffer.wrap(header)
        require(index.getShort(0).toInt() == LOOKUP_MAJOR) { "路网标签版本不兼容，请下载当前官方版本" }
        var start = HEADER_SIZE.toLong()
        for (i in ends.indices) {
            val end = index.long and 0xffffffffffffL
            require(end in start..size) { "RD5 分区索引损坏" }
            ends[i] = end
            start = end
        }
        val trailer = size - start
        hasFooter = trailer != 0L
        if (hasFooter) {
            require(trailer == FOOTER_SIZE.toLong() || trailer == FOOTER_SIZE + 1L) { "RD5 校验尾不完整" }
            f.seek(start + 8)
            divisor = when (f.readInt() xor crc(header)) {
                0 -> 80
                2 -> 32
                else -> throw IOException("RD5 分区索引校验失败")
            }
            for (i in checksums.indices) checksums[i] = f.readInt()
        } else {
            require(!downloaded) { "下载的 RD5 缺少校验尾" }
        }
    }
    val index = ByteArray(4 * divisor * divisor)
    val block = ByteArray(65536)
    val crc = CRC32()
    var hasData = false
    DataInputStream(file.inputStream().buffered(128 * 1024)).use { input ->
        input.readFully(header)
        var start = HEADER_SIZE.toLong()
        for (i in ends.indices) {
            val length = (ends[i] - start).toInt()
            start = ends[i]
            if (length == 0) continue
            guard()
            require(length >= index.size) { "RD5 单元索引不完整" }
            input.readFully(index)
            if (hasFooter) require(crc(index) == checksums[i]) { "RD5 单元索引校验失败" }
            val offsets = ByteBuffer.wrap(index)
            var cursor = index.size
            while (offsets.hasRemaining()) {
                val end = offsets.int
                if (end == cursor) continue
                require(end in (cursor + 5)..length) { "RD5 单元长度异常" }
                crc.reset()
                var left = end - cursor - 4
                while (left > 0) {
                    guard()
                    val n = minOf(left, block.size)
                    input.readFully(block, 0, n)
                    crc.update(block, 0, n)
                    left -= n
                }
                // BRouter 1.7.10 reads MicroCache2 only. Legacy untagged payloads cannot be routed.
                val sum = crc.value.toInt().inv()
                val stored = input.readInt()
                require(stored != sum) { "此路网使用旧版编码，请更新 RD5" }
                require(stored == (sum xor 2)) { "RD5 道路单元校验失败" }
                cursor = end
                hasData = true
            }
            require(cursor == length) { "RD5 分区长度不匹配" }
        }
    }
    require(hasData) { "此瓦片没有道路数据" }
}
