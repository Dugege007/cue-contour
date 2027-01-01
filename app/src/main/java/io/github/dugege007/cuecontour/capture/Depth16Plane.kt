package io.github.dugege007.cuecontour.capture

import android.graphics.ImageFormat
import android.media.Image
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Camera2 DEPTH16 原码。仅记录传感器给出的距离与置信编码，没有经过彩色配准。 */
internal class Depth16Plane private constructor(
    val stamp: Long, val width: Int, val height: Int, val stride: Int, val pixelStride: Int,
    val bytes: ByteArray, val valid: Int, val high: Int,
) {
    companion object {
        fun copy(image: Image): Depth16Plane {
            require(image.format == ImageFormat.DEPTH16 && image.planes.size == 1)
            val plane = image.planes[0]
            return copy(image.timestamp,image.width,image.height,plane.rowStride,plane.pixelStride,plane.buffer)
        }

        fun copy(time: Long,w: Int,h: Int,stride: Int,step: Int,source: ByteBuffer): Depth16Plane {
            require(time >= 0 && w in 1..1280 && h in 1..960 && step == 2 && stride >= 2*w)
            require((h-1L)*stride+w*2 <= source.remaining())
            val from = source.slice().order(ByteOrder.LITTLE_ENDIAN)
            val raw = ByteArray(w*h*2)
            var valid = 0
            var high = 0
            for (y in 0 until h) {
                from.position(y*stride)
                from.get(raw,y*w*2,w*2)
            }
            for (i in raw.indices step 2) {
                val v = (raw[i].toInt() and 255) or ((raw[i+1].toInt() and 255) shl 8)
                val mm = v and 8191
                val confidence = v ushr 13
                if (mm > 0 && confidence != 1) {
                    valid++
                    if (confidence == 0) high++
                }
            }
            return Depth16Plane(time,w,h,stride,step,raw,valid,high)
        }
    }
}
