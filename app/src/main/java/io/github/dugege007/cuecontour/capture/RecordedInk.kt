package io.github.dugege007.cuecontour.capture

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withSave
import io.github.dugege007.cuecontour.core.FrameCrop
import io.github.dugege007.cuecontour.core.VideoTransform
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable

/** 按当时的分析坐标、画笔与转屏状态重绘到独立蒙版，只混合有标记的像素。 */
internal class RecordedInk(private val width: Int, private val height: Int) : Closeable {
    private val layer = createBitmap(width,height,Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(layer)
    private val row = IntArray(width*2)
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private fun JSONArray.px(i: Int) = getInt(i).also { require(it in -32768..131072) }/16f

    fun paint(frame: Yuv420, record: JSONObject, stroke: Float) {
        require(frame.width == width && frame.height == height && record.getInt("style") == 1)
        require(stroke.isFinite() && stroke > 0 && stroke < 100)
        val crop = FrameCrop(0,0,width,height,record.getInt("rotation"))
        val geometry = VideoTransform(crop,record.getInt("width"),record.getInt("height"))
        layer.eraseColor(Color.TRANSPARENT)
        canvas.withSave {
            when (crop.clockwise) {
                90 -> translate(0f,height.toFloat())
                180 -> translate(width.toFloat(),height.toFloat())
                270 -> translate(width.toFloat(),0f)
            }
            rotate(-crop.clockwise.toFloat())
            scale(crop.uprightWidth.toFloat()/geometry.width,crop.uprightHeight.toFloat()/geometry.height)
            path.reset()
            val rails = record.getJSONArray("rails16")
            for (i in 0 until rails.length()) {
                val line = rails.getJSONArray(i)
                require(line.length() >= 4 && line.length()%2 == 0)
                path.moveTo(line.px(0),line.px(1))
                for (j in 2 until line.length() step 2) path.lineTo(line.px(j),line.px(j+1))
            }
            pen.color = 0x8c000000.toInt()
            pen.strokeWidth = stroke*2
            drawPath(path,pen)
            pen.color = 0xff77f7f0.toInt()
            pen.strokeWidth = stroke
            drawPath(path,pen)
            val rack = record.getJSONArray("rack16")
            for (i in 0 until rack.length() step 2) {
                duo(stroke,0xedffffff.toInt()) { drawCircle(rack.px(i),rack.px(i+1),stroke*1.36f,pen) }
            }
            val circles = record.getJSONArray("circles16")
            for (i in 0 until circles.length()) {
                val mark = circles.getJSONArray(i)
                val x = mark.px(0)
                val y = mark.px(1)
                val r = mark.px(2)+stroke
                val repeat = mark.getInt(3) == 1
                for (j in 0..1) duo(stroke,if (repeat) 0xffffd675.toInt() else 0xdbffffff.toInt()) {
                    drawArc(x-r,y-r,x+r,y+r,20f+180*j,if (repeat) 100f else 55f,false,pen)
                }
            }
            record.optJSONObject("label")?.let { NumberInk.read(it).draw(this) }
        }
        blend(frame)
    }

    private inline fun duo(stroke: Float, ink: Int, draw: () -> Unit) {
        pen.color = 0x9e000000.toInt()
        pen.strokeWidth = stroke*1.35f
        draw()
        pen.color = ink
        pen.strokeWidth = stroke*.67f
        draw()
    }

    private fun blend(frame: Yuv420) {
        fun mix(src: Byte, sum: Int, alpha: Int, max: Int) =
            ((sum+(src.toInt() and 255)*(max-alpha)+max/2)/max).coerceIn(0,255).toByte()
        for (y in 0 until height step 2) {
            layer.getPixels(row,0,width,0,y,width,2)
            for (x in 0 until width step 2) {
                if ((row[x] or row[x+1] or row[x+width] or row[x+width+1]) == 0) continue
                var alpha = 0
                var cb = 0
                var cr = 0
                for (i in 0..3) {
                    val offset = x+i%2+width*(i/2)
                    val pixel = row[offset]
                    val a = Color.alpha(pixel)
                    if (a == 0) continue
                    val r = Color.red(pixel)
                    val g = Color.green(pixel)
                    val b = Color.blue(pixel)
                    val value = 16+((66*r+129*g+25*b+128) shr 8)
                    val dest = y*width+offset
                    frame.y[dest] = mix(frame.y[dest],value*a,a,255)
                    cb += a*(128+((-38*r-74*g+112*b+128) shr 8))
                    cr += a*(128+((112*r-94*g-18*b+128) shr 8))
                    alpha += a
                }
                val k = (y/2)*(width/2)+x/2
                frame.u[k] = mix(frame.u[k],cb,alpha,1020)
                frame.v[k] = mix(frame.v[k],cr,alpha,1020)
            }
        }
    }

    override fun close() { layer.recycle() }
}
