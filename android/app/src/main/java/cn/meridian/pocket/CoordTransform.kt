package cn.meridian.pocket

import kotlin.math.*

/**
 * Coordinate reference systems supported by Meridian map rendering.
 * All internal route, plan, database, and exported data (.meridian/.fit/.gpx)
 * MUST remain strictly WGS-84. GCJ-02 is used ONLY at the map display and
 * pointer-unprojection boundary when Amap road tiles are active.
 */
enum class MapCrs { WGS84, GCJ02 }

/**
 * Pure Kotlin WGS-84 <-> GCJ-02 coordinate transformation aligned with desktop
 * `src/shared/coords.ts` (`gcoord`). Uses the Krasovsky 1940 ellipsoid and a
 * 5-iteration fixed-point inverse yielding < 0.005 m round-trip error.
 */
object CoordTransform {
    private const val A = 6378245.0
    private const val EE = 0.00669342162296594323

    fun isInChinaBounds(lon: Double, lat: Double): Boolean =
        lon in 72.004..137.8347 && lat in 0.8293..55.8271

    private fun transformLat(x: Double, y: Double): Double {
        var ret = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * sqrt(abs(x))
        ret += (20.0 * sin(6.0 * x * PI) + 20.0 * sin(2.0 * x * PI)) * 2.0 / 3.0
        ret += (20.0 * sin(y * PI) + 40.0 * sin(y / 3.0 * PI)) * 2.0 / 3.0
        ret += (160.0 * sin(y / 12.0 * PI) + 320.0 * sin(y * PI / 30.0)) * 2.0 / 3.0
        return ret
    }

    private fun transformLon(x: Double, y: Double): Double {
        var ret = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * sqrt(abs(x))
        ret += (20.0 * sin(6.0 * x * PI) + 20.0 * sin(2.0 * x * PI)) * 2.0 / 3.0
        ret += (20.0 * sin(x * PI) + 40.0 * sin(x / 3.0 * PI)) * 2.0 / 3.0
        ret += (150.0 * sin(x / 12.0 * PI) + 300.0 * sin(x / 30.0 * PI)) * 2.0 / 3.0
        return ret
    }

    private fun delta(lon: Double, lat: Double): Pair<Double, Double> {
        val dLat = transformLat(lon - 105.0, lat - 35.0)
        val dLon = transformLon(lon - 105.0, lat - 35.0)
        val radLat = lat / 180.0 * PI
        var magic = sin(radLat)
        magic = 1.0 - EE * magic * magic
        val sqrtMagic = sqrt(magic)
        val latDelta = (dLat * 180.0) / ((A * (1.0 - EE)) / (magic * sqrtMagic) * PI)
        val lonDelta = (dLon * 180.0) / (A / sqrtMagic * cos(radLat) * PI)
        return lonDelta to latDelta
    }

    fun wgs84ToGcj02(lon: Double, lat: Double): Pair<Double, Double> {
        if (!isInChinaBounds(lon, lat)) return lon to lat
        val (dLon, dLat) = delta(lon, lat)
        return (lon + dLon) to (lat + dLat)
    }

    fun gcj02ToWgs84(lon: Double, lat: Double): Pair<Double, Double> {
        if (!isInChinaBounds(lon, lat)) return lon to lat
        var curLon = lon
        var curLat = lat
        repeat(5) {
            val (dLon, dLat) = delta(curLon, curLat)
            curLon = lon - dLon
            curLat = lat - dLat
        }
        return curLon to curLat
    }

    fun convert(lon: Double, lat: Double, from: MapCrs, to: MapCrs): Pair<Double, Double> {
        if (from == to) return lon to lat
        return when (to) {
            MapCrs.GCJ02 -> wgs84ToGcj02(lon, lat)
            MapCrs.WGS84 -> gcj02ToWgs84(lon, lat)
        }
    }

    fun transformPlacesForDisplay(points: List<Place>, crs: MapCrs): List<Place> {
        if (crs == MapCrs.WGS84 || points.isEmpty()) return points
        return points.map { it.toDisplay(crs) }
    }
}

fun Place.toDisplay(crs: MapCrs): Place {
    if (crs == MapCrs.WGS84) return this
    val (gLon, gLat) = CoordTransform.wgs84ToGcj02(lon, lat)
    return copy(lon = gLon, lat = gLat)
}

fun Place.fromDisplay(crs: MapCrs): Place {
    if (crs == MapCrs.WGS84) return this
    val (wLon, wLat) = CoordTransform.gcj02ToWgs84(lon, lat)
    return copy(lon = wLon, lat = wLat)
}
