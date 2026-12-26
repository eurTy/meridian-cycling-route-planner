package cn.meridian.pocket

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import kotlin.math.*

/** Source of a rider position fix. Raw GPS fixes are never written into `.meridian` files. */
enum class FixSource { GPS, NETWORK, MANUAL }

data class RiderFix(
    val lonWgs84: Double,
    val latWgs84: Double,
    val accuracyM: Float,
    val bearingDeg: Float? = null,
    val speedMps: Float? = null,
    val timestampMs: Long = System.currentTimeMillis(),
    val source: FixSource = FixSource.GPS
)

/**
 * Pure-Kotlin spike rejection and lightweight smoothing filter for cycling fixes.
 * Drops fixes worse than 80 m accuracy and implausible teleport jumps.
 */
class LocationFilter(
    private val maxAccuracyM: Float = 80f,
    private val maxSpeedMps: Double = 45.0,
    private val coordAlpha: Double = 0.65,
    private val bearingAlpha: Double = 0.55
) {
    private var last: RiderFix? = null

    fun reset() {
        last = null
    }

    fun accept(raw: RiderFix): RiderFix? {
        if (!raw.lonWgs84.isFinite() || !raw.latWgs84.isFinite()) return null
        if (raw.latWgs84 !in -90.0..90.0 || raw.lonWgs84 !in -180.0..180.0) return null
        if (raw.source == FixSource.MANUAL) {
            last = raw
            return raw
        }
        if (!raw.accuracyM.isFinite() || raw.accuracyM <= 0f || raw.accuracyM > maxAccuracyM) {
            return null
        }
        val prev = last
        if (prev == null || prev.source == FixSource.MANUAL) {
            last = raw
            return raw
        }
        val dtSec = ((raw.timestampMs - prev.timestampMs).coerceAtLeast(1L)) / 1000.0
        val distM = Place(prev.lonWgs84, prev.latWgs84).distance(Place(raw.lonWgs84, raw.latWgs84))
        val impliedSpeed = distM / dtSec
        val accuracyImproved = raw.accuracyM <= prev.accuracyM * 0.5f
        if (impliedSpeed > maxSpeedMps && !accuracyImproved) {
            return null
        }

        // Keep raw jump un-smoothed when accuracy dramatically improves or first large move after idle.
        val alpha = if (accuracyImproved || dtSec > 10.0) 1.0 else coordAlpha
        val lon = prev.lonWgs84 + (raw.lonWgs84 - prev.lonWgs84) * alpha
        val lat = prev.latWgs84 + (raw.latWgs84 - prev.latWgs84) * alpha

        val moving = (raw.speedMps ?: 0f) >= 1.2f
        val smoothBearing = when {
            !moving || raw.bearingDeg == null || !raw.bearingDeg.isFinite() -> prev.bearingDeg?.takeIf { moving }
            prev.bearingDeg == null || !prev.bearingDeg.isFinite() -> normalizeDeg(raw.bearingDeg)
            else -> smoothAngleDeg(prev.bearingDeg, raw.bearingDeg, bearingAlpha)
        }

        val out = raw.copy(
            lonWgs84 = lon,
            latWgs84 = lat,
            bearingDeg = smoothBearing
        )
        last = out
        return out
    }

    companion object {
        fun normalizeDeg(deg: Float): Float {
            var d = deg % 360f
            if (d < 0f) d += 360f
            return d
        }

        fun smoothAngleDeg(prev: Float, next: Float, alpha: Double): Float {
            val delta = (((next - prev + 540f) % 360f) - 180f).toDouble()
            return normalizeDeg((prev + delta * alpha).toFloat())
        }
    }
}

/**
 * Zero-GMS native Android `LocationManager` provider (`GPS_PROVIDER` primary,
 * `NETWORK_PROVIDER` warm-up & fallback). Automatically pauses on background
 * to avoid abnormal battery drain.
 */
class RideLocationProvider(
    private val context: Context,
    private val onFix: (RiderFix) -> Unit,
    private val onStatusChanged: (String?) -> Unit
) {
    private val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
    private val filter = LocationFilter()
    private var active = false
    private var paused = false
    private var lastGpsTimestampMs = 0L

    private val gpsListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            handleLocation(location, FixSource.GPS)
        }

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        override fun onProviderEnabled(provider: String) { onStatusChanged(null) }
        override fun onProviderDisabled(provider: String) {
            if (active && !paused) onStatusChanged("GPS 已关闭，可长按路线标记进度")
        }
    }

    private val networkListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            if (System.currentTimeMillis() - lastGpsTimestampMs < 8_000L) return
            handleLocation(location, FixSource.NETWORK)
        }

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    private fun handleLocation(loc: Location, source: FixSource) {
        val fix = RiderFix(
            lonWgs84 = loc.longitude,
            latWgs84 = loc.latitude,
            accuracyM = if (loc.hasAccuracy()) loc.accuracy else 999f,
            bearingDeg = if (loc.hasBearing()) loc.bearing else null,
            speedMps = if (loc.hasSpeed()) loc.speed else null,
            timestampMs = if (loc.time > 0L) loc.time else System.currentTimeMillis(),
            source = source
        )
        val filtered = filter.accept(fix) ?: return
        if (source == FixSource.GPS) lastGpsTimestampMs = filtered.timestampMs
        onStatusChanged(null)
        onFix(filtered)
    }

    @SuppressLint("MissingPermission")
    fun start() {
        if (!hasLocationPermission(context)) {
            onStatusChanged("未授予定位权限，可长按路线手动标记进度")
            return
        }
        val lm = manager ?: run {
            onStatusChanged("设备无定位服务")
            return
        }
        active = true
        paused = false
        registerProviders(lm)
    }

    @SuppressLint("MissingPermission")
    fun resume() {
        if (!active || !paused) return
        if (!hasLocationPermission(context)) {
            stop()
            return
        }
        val lm = manager ?: return
        paused = false
        registerProviders(lm)
    }

    fun pause() {
        if (!active || paused) return
        paused = true
        unregisterProviders()
    }

    fun stop() {
        active = false
        paused = false
        lastGpsTimestampMs = 0L
        filter.reset()
        unregisterProviders()
        onStatusChanged(null)
    }

    @SuppressLint("MissingPermission")
    private fun registerProviders(lm: LocationManager) {
        var anyEnabled = false
        runCatching {
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER,
                    1500L,
                    5f,
                    gpsListener,
                    Looper.getMainLooper()
                )
                lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let { loc ->
                    if (System.currentTimeMillis() - loc.time < 120_000L) {
                        handleLocation(loc, FixSource.GPS)
                    }
                }
                anyEnabled = true
            }
        }.onFailure { Log.w(TAG, "gps register failed: ${it.message}") }

        runCatching {
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(
                    LocationManager.NETWORK_PROVIDER,
                    2500L,
                    10f,
                    networkListener,
                    Looper.getMainLooper()
                )
                if (!anyEnabled) {
                    lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)?.let { loc ->
                        if (System.currentTimeMillis() - loc.time < 120_000L) {
                            handleLocation(loc, FixSource.NETWORK)
                        }
                    }
                }
                anyEnabled = true
            }
        }.onFailure { Log.w(TAG, "network register failed: ${it.message}") }

        if (!anyEnabled) {
            onStatusChanged("定位开关未开启，可长按路线标记进度")
        }
    }

    private fun unregisterProviders() {
        val lm = manager ?: return
        runCatching { lm.removeUpdates(gpsListener) }
        runCatching { lm.removeUpdates(networkListener) }
    }

    companion object {
        fun hasLocationPermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }
}
