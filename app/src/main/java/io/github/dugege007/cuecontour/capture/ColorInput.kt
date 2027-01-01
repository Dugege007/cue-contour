package io.github.dugege007.cuecontour.capture

import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.media.Image
import androidx.camera.core.ImageProxy
import java.io.Closeable
import java.nio.ByteBuffer

/** 同一张 YUV 底图的借用窗口。只在相机回调线程读取，旋转、裁剪、曝光时刻属于该图。 */
internal class ColorInput private constructor(
    val stamp: Long, val cropRect: Rect, val clockwise: Int, val format: Int, val planes: List<Plane>,
    val transform: Matrix?, private val proxy: ImageProxy?, private val raw: Image?,
) : Closeable {
    class Plane(val buffer: ByteBuffer,val rowStride: Int,val pixelStride: Int)
    private var released = false

    fun freeze(tracking: Boolean): FrozenFrame = if (!tracking && proxy != null)
        FrozenFrame.capture(proxy) else TrackingPixels.capture(this)

    override fun close() {
        if (released) return
        released = true
        proxy?.close()
        raw?.close()
    }

    companion object {
        fun from(image: ImageProxy) = ColorInput(image.imageInfo.timestamp,image.cropRect,
            image.imageInfo.rotationDegrees,image.format,
            image.planes.map { Plane(it.buffer,it.rowStride,it.pixelStride) },
            image.imageInfo.sensorToBufferTransformMatrix,image,null)

        fun from(image: Image, clockwise: Int): ColorInput {
            require(image.format == ImageFormat.YUV_420_888 && image.planes.size == 3)
            // Camera2 的 cropRegion 不足以还原逐帧防抖和缩放，未知变换不上报单位矩阵。
            return ColorInput(image.timestamp,image.cropRect,clockwise,image.format,
                image.planes.map { Plane(it.buffer,it.rowStride,it.pixelStride) },null,null,image)
        }
    }
}
