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

internal fun offlineAreaLabel(name: String): String {
    if (name == "prewarm") return "正在准备离线数据"
    val (ew, lon, ns, lat) = rd5Name.matchEntire(name)?.destructured ?: return publicNotice(name)
    fun range(value: String, direction: String): String {
        val n = value.toInt()
        val start = if (direction == "W" || direction == "S") n - 5 else n
        return "$start–${start + 5}°$direction"
    }
    return range(lon, ew) + " · " + range(lat, ns)
}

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

private class TileSelection(private val bufferKm: Double) {
    private val seen = LongArray((72 * 36 + 63) / 64)
    private val latitudeBuffer = bufferKm / 111.0
    private val maxLongitudeBuffer = bufferKm / (111.0 * kotlin.math.cos(Math.toRadians(85.0)))
    val names = ArrayList<String>()

    private fun add(x: Int, y: Int) {
        val cell = (y + 18) * 72 + x + 36
        val index = cell ushr 6
        val mask = 1L shl (cell and 63)
        if (seen[index] and mask != 0L) return
        seen[index] = seen[index] or mask
        names.add(segmentName(x, y))
    }

    private fun x(lon: Double) = floor(wrapLon(lon) / 5.0).toInt()
    private fun y(lat: Double) = floor(lat / 5.0).toInt().coerceIn(-18, 17)

    fun include(lon: Double, lat: Double) {
        val col = x(lon)
        val row = y(lat)
        add(col, row)
        if (latitudeBuffer <= 0.0) return
        if (lon - maxLongitudeBuffer <= col * 5.0 || lon + maxLongitudeBuffer >= (col + 1) * 5.0) {
            val dLon = bufferKm / (111.0 * kotlin.math.cos(Math.toRadians(lat.coerceIn(-85.0, 85.0))))
            add(x(lon - dLon), row)
            add(x(lon + dLon), row)
        }
        if (lat - latitudeBuffer <= row * 5.0) add(col, y((lat - latitudeBuffer).coerceIn(-89.9, 89.9)))
        if (lat + latitudeBuffer >= (row + 1) * 5.0) add(col, y((lat + latitudeBuffer).coerceIn(-89.9, 89.9)))
    }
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

fun requiredTiles(points: List<Place>, bufferKm: Double = 2.0): List<String> {
    if (points.isEmpty()) return emptyList()
    val tiles = TileSelection(bufferKm)
    val crossings = ArrayList<Double>()
    for (p in points) {
        require(p.lon in -180.0..180.0 && p.lat in -90.0..90.0) { "路点坐标无效" }
        tiles.include(p.lon, p.lat)
    }
    for (i in 1 until points.size) {
        val a = points[i - 1]
        val b = points[i]
        val deltaLon = wrapLon(b.lon - a.lon)
        val deltaLat = b.lat - a.lat
        if (floor(a.lon / 5.0) == floor((a.lon + deltaLon) / 5.0) &&
            floor(a.lat / 5.0) == floor(b.lat / 5.0)) {
            tiles.include(wrapLon(a.lon + .5 * deltaLon), a.lat + .5 * deltaLat)
            continue
        }
        crossings.clear()
        crossings.add(0.0)
        crossings.add(1.0)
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
            tiles.include(mLon, mLat)
            if (k < crossings.lastIndex) {
                val cLon = wrapLon(a.lon + t1 * deltaLon)
                val cLat = a.lat + t1 * deltaLat
                tiles.include(cLon, cLat)
            }
        }
    }
    return tiles.names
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
            require(end in start..size) { "路网数据分区索引损坏" }
            ends[i] = end
            start = end
        }
        val trailer = size - start
        hasFooter = trailer != 0L
        if (hasFooter) {
            require(trailer == FOOTER_SIZE.toLong() || trailer == FOOTER_SIZE + 1L) { "路网数据校验尾不完整" }
            f.seek(start + 8)
            divisor = when (f.readInt() xor crc(header)) {
                0 -> 80
                2 -> 32
                else -> throw IOException("路网数据分区索引校验失败")
            }
            for (i in checksums.indices) checksums[i] = f.readInt()
        } else {
            require(!downloaded) { "下载的路网数据不完整" }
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
            require(length >= index.size) { "路网数据单元索引不完整" }
            input.readFully(index)
            if (hasFooter) require(crc(index) == checksums[i]) { "路网数据单元索引校验失败" }
            val offsets = ByteBuffer.wrap(index)
            var cursor = index.size
            while (offsets.hasRemaining()) {
                val end = offsets.int
                if (end == cursor) continue
                require(end in (cursor + 5)..length) { "路网数据单元长度异常" }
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
                require(stored != sum) { "此路网使用旧版编码，请更新离线数据" }
                require(stored == (sum xor 2)) { "路网数据校验失败" }
                cursor = end
                hasData = true
            }
            require(cursor == length) { "路网数据分区长度不匹配" }
        }
    }
    require(hasData) { "这一区域没有道路数据" }
}
