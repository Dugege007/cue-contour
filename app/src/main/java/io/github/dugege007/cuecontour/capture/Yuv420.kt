package io.github.dugege007.cuecontour.capture

import android.graphics.ImageFormat
import android.media.Image
import androidx.camera.core.ImageProxy
import io.github.dugege007.cuecontour.core.FrameCrop
import java.nio.ByteBuffer

/** 编码队列持有独立平面，保留未旋转、未标注的裁剪全分辨率。相机缓冲禁止跨线程。 */
internal class Yuv420(val width: Int, val height: Int) {
    init {
        require(width in 2..8192 && height in 2..8192 && width%2 == 0 && height%2 == 0)
    }

    val y = ByteArray(width*height)
    val u = ByteArray(width*height/4)
    val v = ByteArray(width*height/4)
    val bytes get() = y.size+u.size+v.size
    private val scratch = ByteArray(width*2)

    fun copyFrom(image: ImageProxy, crop: FrameCrop) {
        require(image.format == ImageFormat.YUV_420_888 && crop.width == width && crop.height == height)
        for ((i,p) in image.planes.withIndex()) read(i,p.buffer,p.rowStride,p.pixelStride,crop.left,crop.top)
    }

    fun copyFrom(image: Image) {
        val rect = image.cropRect
        require(image.format == ImageFormat.YUV_420_888 && rect.width() == width && rect.height() == height)
        for ((i,p) in image.planes.withIndex()) read(i,p.buffer,p.rowStride,p.pixelStride,rect.left,rect.top)
    }

    internal fun read(i: Int, plane: ByteBuffer, row: Int, stride: Int, left: Int, top: Int) {
        val data = when (i) { 0 -> y; 1 -> u; else -> v }
        val div = if (i == 0) 1 else 2
        val w = width/div
        val h = height/div
        require(stride == 1 || stride == 2)
        val src = plane.slice()
        val start = top/div*row+left/div*stride
        if (stride == 1 && row == w) {
            src.position(start)
            src.get(data)
            return
        }
        for (r in 0 until h) {
            src.position(start+r*row)
            if (stride == 1) src.get(data,r*w,w) else {
                src.get(scratch,0,w*2-1)
                for (x in 0 until w) data[r*w+x] = scratch[x*2]
            }
        }
    }

    fun copyTo(target: Image) {
        require(target.format == ImageFormat.YUV_420_888 && target.width == width && target.height == height)
        val planes = target.planes
        for (i in 0..2) {
            val data = when (i) { 0 -> y; 1 -> u; else -> v }
            val w = if (i == 0) width else width/2
            val p = planes[i]
            val dst = p.buffer.slice()
            val row = p.rowStride
            val step = p.pixelStride
            if (step == 1 && w == row) {
                dst.put(data)
            } else for (r in 0 until data.size/w) {
                if (step == 1) {
                    dst.position(r*row)
                    dst.put(data,r*w,w)
                } else {
                    // UV 的直接缓冲可能共享底层内存，不写相邻通道和行尾补齐字节。
                    for (x in 0 until w) dst.put(r*row+x*step,data[r*w+x])
                }
            }
        }
    }
}
