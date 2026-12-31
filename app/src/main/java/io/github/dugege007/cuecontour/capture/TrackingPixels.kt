package io.github.dugege007.cuecontour.capture

import android.graphics.ImageFormat
import androidx.camera.core.ImageProxy
import io.github.dugege007.cuecontour.core.*
import java.nio.ByteBuffer
import kotlin.math.*

/** 与定格共用分析缓冲。缩小和顺时针转正只做一次，显示的像素就是定位所用的同一帧。 */
internal class TrackingPixels(val info: FrameInfo, val crop: FrameCrop, val argb: IntArray) {
    val photo = TablePhoto(info,argb)

    class Plane(buffer: ByteBuffer, val row: Int, val stride: Int) {
        private val bytes = buffer.slice()
        private val scratch = ByteArray(row)
        private var loaded = -1
        fun read(y: Int): ByteArray {
            if (y != loaded) {
                val start = y*row
                bytes.position(start)
                bytes.get(scratch,0,min(row,bytes.remaining()))
                loaded = y
            }
            return scratch
        }
    }

    companion object {
        fun copy(image: ImageProxy): TrackingPixels {
            require(image.format == ImageFormat.YUV_420_888 && image.planes.size == 3)
            val rect = image.cropRect
            val crop = FrameCrop(rect.left,rect.top,rect.width(),rect.height(),image.imageInfo.rotationDegrees)
            val planes = image.planes.map { Plane(it.buffer,it.rowStride,it.pixelStride) }
            return convert(image.imageInfo.timestamp,crop,planes[0],planes[1],planes[2])
        }

        fun convert(time: Long, crop: FrameCrop, y: Plane, u: Plane, v: Plane): TrackingPixels {
            val scale = min(1.0,800.0/max(crop.width,crop.height))
            val w = max(1,(crop.width*scale).roundToInt())
            val h = max(1,(crop.height*scale).roundToInt())
            val pixels = IntArray(w*h)
            val cols = IntArray(w) { crop.left+((it+.5)*crop.width/w).toInt() }
            val stride = when (crop.clockwise) { 90 -> h; 180 -> -1; 270 -> -h; else -> 1 }
            for (j in 0 until h) {
                val r = crop.top+((j+.5)*crop.height/h).toInt()
                val luma = y.read(r)
                val cb = u.read(r/2)
                val cr = v.read(r/2)
                var index = when (crop.clockwise) {
                    90 -> h-1-j
                    180 -> w*(h-j)-1
                    270 -> h*(w-1)+j
                    else -> w*j
                }
                for (x in cols) {
                    val yy = 298*((luma[x*y.stride].toInt() and 255)-16)+128
                    val blue = (cb[x/2*u.stride].toInt() and 255)-128
                    val red = (cr[x/2*v.stride].toInt() and 255)-128
                    val rr = ((yy+409*red) shr 8).coerceIn(0,255)
                    val gg = ((yy-100*blue-208*red) shr 8).coerceIn(0,255)
                    val bb = ((yy+516*blue) shr 8).coerceIn(0,255)
                    pixels[index] = -0x1000000 or (rr shl 16) or (gg shl 8) or bb
                    index += stride
                }
            }
            val info = if (crop.clockwise%180 == 0) FrameInfo(time,w,h) else FrameInfo(time,h,w)
            return TrackingPixels(info,crop,pixels)
        }
    }
}
