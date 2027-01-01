package io.github.dugege007.cuecontour.capture

import android.graphics.ImageFormat
import android.graphics.Bitmap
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
        fun snapshot(): Plane {
            val input = bytes.duplicate().apply { position(0) }
            val owned = ByteArray(input.remaining())
            input.get(owned)
            return Plane(ByteBuffer.wrap(owned),row,stride)
        }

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
        // 8 位视频范围转换的中间结果落在 [-277,534]，偏移后查表，避免逐通道分支。
        private const val BIAS = 384
        private val gray = IntArray(256) { 298*(it-16)+128+(BIAS shl 8) }
        private val blue = IntArray(1024) { (it-BIAS).coerceIn(0,255) }
        private val green = IntArray(1024) { blue[it] shl 8 }
        private val red = IntArray(1024) { -0x1000000 or (blue[it] shl 16) }

        private fun <T> read(
            image: ImageProxy, block: (Long, FrameCrop, Plane, Plane, Plane) -> T,
        ): T {
            require(image.format == ImageFormat.YUV_420_888 && image.planes.size == 3)
            val rect = image.cropRect
            val crop = FrameCrop(rect.left,rect.top,rect.width(),rect.height(),image.imageInfo.rotationDegrees)
            val planes = image.planes.map { Plane(it.buffer,it.rowStride,it.pixelStride) }
            return block(image.imageInfo.timestamp,crop,planes[0],planes[1],planes[2])
        }

        fun copy(image: ImageProxy): TrackingPixels = read(image) { time,crop,y,u,v ->
            convert(time,crop,y,u,v)
        }

        /** 仅复制本次曝光的少数小窗，read 返回后不再持有原平面。 */
        fun windows(image: ImageProxy, regions: List<FrameCrop>): List<TrackingPixels> =
            read(image) { time,crop,y,u,v ->
                require(regions.size <= 5)
                regions.map {
                    require(it.clockwise == crop.clockwise && it.left >= crop.left && it.top >= crop.top &&
                        it.width <= 224 && it.height <= 224 &&
                        it.left+it.width <= crop.left+crop.width && it.top+it.height <= crop.top+crop.height)
                    convert(time,it,y,u,v,original=true)
                }
            }

        fun capture(image: ImageProxy): FrozenFrame = read(image,::capture)

        /** 快门只复制一帧，自有像素与相机生命周期分开。通过同帧核对后才在后台解码原尺寸。 */
        fun capture(time: Long, crop: FrameCrop, y: Plane, u: Plane, v: Plane): FrozenFrame {
            val a = y.snapshot()
            val b = u.snapshot()
            val c = v.snapshot()
            return FrozenFrame.tracked(time,crop) {
                val full = convert(time,crop,a,b,c,original=true)
                Bitmap.createBitmap(full.argb,full.info.widthPx,full.info.heightPx,Bitmap.Config.ARGB_8888)
            }
        }

        fun convert(
            time: Long, crop: FrameCrop, y: Plane, u: Plane, v: Plane, original: Boolean = false,
        ): TrackingPixels {
            val scale = if (original) 1.0 else min(1.0,800.0/max(crop.width,crop.height))
            val w = max(1,(crop.width*scale).roundToInt())
            val h = max(1,(crop.height*scale).roundToInt())
            val pixels = IntArray(w*h)
            val cols = IntArray(w) { crop.left+((it+.5)*crop.width/w).toInt() }
            val lumas = IntArray(w) { cols[it]*y.stride }
            val chromaU = IntArray(w) { cols[it]/2*u.stride }
            val chromaV = IntArray(w) { cols[it]/2*v.stride }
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
                for (x in 0 until w) {
                    val yy = gray[luma[lumas[x]].toInt() and 255]
                    val b = (cb[chromaU[x]].toInt() and 255)-128
                    val a = (cr[chromaV[x]].toInt() and 255)-128
                    pixels[index] = red[(yy+409*a) shr 8] or green[(yy-100*b-208*a) shr 8] or blue[(yy+516*b) shr 8]
                    index += stride
                }
            }
            val info = if (crop.clockwise%180 == 0) FrameInfo(time,w,h) else FrameInfo(time,h,w)
            return TrackingPixels(info,crop,pixels)
        }
    }
}
