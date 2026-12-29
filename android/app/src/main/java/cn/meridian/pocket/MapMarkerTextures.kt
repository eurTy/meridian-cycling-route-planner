package cn.meridian.pocket

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PointF
import org.maplibre.android.geometry.LatLngQuad
import org.maplibre.android.style.layers.PropertyFactory.rasterFadeDuration
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.sources.ImageSource
import kotlin.math.ceil
import kotlin.math.floor

internal fun needsMarkerTextures(driver: String?) =
    driver?.contains("SwiftShader", ignoreCase = true) == true

internal fun NativeMap.detectMarkerRenderer() {
    view.queueEvent {
        val driver = android.opengl.GLES20.glGetString(android.opengl.GLES20.GL_RENDERER)
        if (needsMarkerTextures(driver)) view.post {
            if (!disposed) renderer.enableTextureMarkers()
        }
    }
}

internal class MapMarkerTextures(private val native: NativeMap) {
    private data class Stamp(val x: Float, val y: Float, val bitmap: Bitmap)
    private val items = mutableMapOf<String, List<Pair<Place, Bitmap>>>()
    private val active = mutableMapOf<String, List<ImageSource>>()
    val count get() = active.values.sumOf { it.size }

    fun clear() {
        items.clear()
        active.clear()
    }

    fun set(group: String, markers: List<Pair<Place, Bitmap>>) {
        if (markers == items[group]) return
        items[group] = markers
        refresh(group)
    }

    fun refresh() = items.keys.forEach(::refresh)

    private fun refresh(group: String) {
        val style = native.style ?: return
        val projection = native.map?.projection ?: return
        val width = native.view.width.toFloat()
        val height = native.view.height.toFloat()
        if (width <= 0 || height <= 0) return
        val stamps = items.getValue(group).mapNotNull { (point, bitmap) ->
            val p = native.wgs84ToScreen(point) ?: return@mapNotNull null
            if (p.x !in -width/4..width*1.25f || p.y !in -height/4..height*1.25f) return@mapNotNull null
            Stamp(p.x, p.y, bitmap)
        }
        val batches = if (stamps.size <= 12) stamps.map { listOf(it) }
            else stamps.groupBy { floor(it.x/512) to floor(it.y/512) }.values.toList()
        val previous = active[group].orEmpty()
        fun corner(x: Float, y: Float) = projection.fromScreenLocation(PointF(x,y))
        active[group] = batches.mapIndexed { index, batch ->
            val x = batch.minOf { it.x - it.bitmap.width/2f }
            val y = batch.minOf { it.y - it.bitmap.height/2f }
            val image = if (batch.size == 1) batch.first().bitmap else {
                val w = ceil(batch.maxOf { it.x + it.bitmap.width/2f } - x).toInt()
                val h = ceil(batch.maxOf { it.y + it.bitmap.height/2f } - y).toInt()
                Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888).also { bitmap ->
                    val canvas = Canvas(bitmap)
                    for (s in batch) canvas.drawBitmap(s.bitmap,s.x-x-s.bitmap.width/2f,s.y-y-s.bitmap.height/2f,null)
                }
            }
            val right = x + image.width
            val bottom = y + image.height
            val quad = LatLngQuad(corner(x,y),corner(right,y),corner(right,bottom),corner(x,bottom))
            val id = "marker-$group-$index"
            val src = previous.getOrNull(index)
            if (src == null) {
                ImageSource(id,quad,image).also {
                    style.addSource(it)
                    style.addLayerBelow(RasterLayer(id,id).withProperties(rasterFadeDuration(0f)), "$group-layer")
                }
            } else {
                src.setCoordinates(quad)
                src.setImage(image)
                src
            }
        }
        for (index in batches.size until previous.size) {
            val id = "marker-$group-$index"
            style.removeLayer(id)
            style.removeSource(id)
        }
    }
}
