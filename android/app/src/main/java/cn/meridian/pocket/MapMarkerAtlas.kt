package cn.meridian.pocket

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import org.maplibre.android.maps.Style
import kotlin.math.*

internal class MapMarkerAtlas(private val vm:Planner,private val density:Float) {
    private val registeredPinIcons=mutableMapOf<String,Bitmap>()
    fun reset()=registeredPinIcons.clear()
    fun image(name: String): Bitmap = registeredPinIcons.getValue(name)
    fun restore(style: Style, iconName: String) {
        registeredPinIcons[iconName]?.let { style.addImage(iconName, it) }
    }
    fun register(style: Style, iconName: String) {
        if (iconName in registeredPinIcons) return
        val sz: Int
        val bmp: Bitmap
        when {
            iconName == "pin-bend" -> {
                sz = (22 * density).roundToInt().coerceAtLeast(24)
                bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
                val cv = Canvas(bmp)
                val r = sz / 2f
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                p.color = if (vm.dark) 0xfff3f4f6.toInt() else 0xff0f172a.toInt()
                cv.drawCircle(r, r, r * 0.90f, p)
                p.color = if (vm.dark) 0xff16181c.toInt() else 0xffffffff.toInt()
                cv.drawCircle(r, r, r * 0.72f, p)
                p.color = 0xff059669.toInt()
                cv.drawCircle(r, r, r * 0.46f, p)
            }
            iconName == "pin-cursor" -> {
                sz = (20 * density).roundToInt().coerceAtLeast(20)
                bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
                val cv = Canvas(bmp)
                val r = sz / 2f
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                p.color = 0xffffffff.toInt()
                cv.drawCircle(r, r, r * 0.90f, p)
                p.color = 0xff059669.toInt()
                cv.drawCircle(r, r, r * 0.60f, p)
            }
            iconName.startsWith("cue-") -> {
                val kind = CueKind.fromWireId(iconName.removePrefix("cue-"))
                sz = (24 * density).roundToInt().coerceAtLeast(26)
                bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
                val cv = Canvas(bmp)
                val r = sz / 2f
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                p.color = 0xffffffff.toInt()
                cv.drawCircle(r, r, r * 0.92f, p)
                p.color = android.graphics.Color.parseColor(kind.colorHex)
                cv.drawCircle(r, r, r * 0.76f, p)
                p.color = 0xffffffff.toInt()
                p.textAlign = Paint.Align.CENTER
                p.typeface = Typeface.DEFAULT_BOLD
                p.textSize = sz * 0.42f
                val baseY = r - (p.descent() + p.ascent()) / 2f
                cv.drawText(kind.label.take(1), r, baseY, p)
            }
            else -> {
                sz = (28 * density).roundToInt().coerceAtLeast(32)
                bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
                val cv = Canvas(bmp)
                val r = sz / 2f
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                p.color = 0xffffffff.toInt()
                cv.drawCircle(r, r, r * 0.92f, p)
                val (fillColor, label) = when {
                    iconName == "pin-start" -> 0xff059669.toInt() to "起"
                    iconName == "pin-end" -> 0xffc23750.toInt() to "终"
                    else -> 0xff27619c.toInt() to iconName.removePrefix("pin-via-")
                }
                p.color = fillColor
                cv.drawCircle(r, r, r * 0.78f, p)
                p.color = 0xffffffff.toInt()
                p.textAlign = Paint.Align.CENTER
                p.typeface = Typeface.DEFAULT_BOLD
                p.textSize = sz * (if (label.length >= 2) 0.36f else 0.44f)
                val baseY = r - (p.descent() + p.ascent()) / 2f
                cv.drawText(label, r, baseY, p)
            }
        }
        style.addImage(iconName, bmp)
        registeredPinIcons[iconName]=bmp
    }

    fun cueBubbles(cues:List<CuePoint>,line:Track?,dark:Boolean):List<Bitmap> {
        val textPaint=Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize=12f*density
            typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
            color=if(dark)0xffe5fffc.toInt() else 0xff14362e.toInt()
        }
        val surface=Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color=if(dark)0xf420322f.toInt() else 0xf4ffffff.toInt()
        }
        val stroke=Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color=0x80158a71.toInt()
            style=Paint.Style.STROKE
            strokeWidth=density
        }
        return cues.mapIndexed { i, cue ->
            val km=line?.let { match(it.nodes,listOf(cue.point)).firstOrNull()?.along }
                ?.let { "  %.1f km".format(java.util.Locale.US,it/1000.0) }.orEmpty()
            val label=cue.text.ifBlank { cue.kind.label }.take(8)
            val text="${i+1}  $label$km"
            val width=ceil(textPaint.measureText(text)+18*density).toInt()
            val height=ceil(26*density).toInt()
            Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888).also { bitmap ->
                val canvas=Canvas(bitmap)
                val bounds=RectF(density,density,width-density,height-density)
                canvas.drawRoundRect(bounds,height/2f,height/2f,surface)
                canvas.drawRoundRect(bounds,height/2f,height/2f,stroke)
                val baseline=(height-textPaint.ascent()-textPaint.descent())/2
                canvas.drawText(text,9*density,baseline,textPaint)
            }
        }
    }

    fun pinLabel(text:String,dark:Boolean):Bitmap {
        val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize=12*density
            typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
        }
        val width=ceil(paint.measureText(text)+8*density).toInt()
        val height=ceil(paint.descent()-paint.ascent()+6*density).toInt()
        return Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888).also { bitmap ->
            val canvas=Canvas(bitmap)
            val y=(height-paint.ascent()-paint.descent())/2
            paint.style=Paint.Style.STROKE
            paint.strokeWidth=3*density
            paint.strokeJoin=Paint.Join.ROUND
            paint.color=if(dark)0xff15221e.toInt() else 0xfffcfcf9.toInt()
            canvas.drawText(text,4*density,y,paint)
            paint.style=Paint.Style.FILL
            paint.color=if(dark)0xffe2f3eb.toInt() else 0xff31453e.toInt()
            canvas.drawText(text,4*density,y,paint)
        }
    }
}
