package io.github.dugege007.cuecontour.capture

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.SystemClock
import androidx.camera.core.ImageProxy
import androidx.exifinterface.media.ExifInterface
import io.github.dugege007.cuecontour.core.FrameCrop
import io.github.dugege007.cuecontour.core.FrameInfo
import io.github.dugege007.cuecontour.core.StripeCalibration
import io.github.dugege007.cuecontour.core.TablePhoto

internal enum class Origin(val label: String) {
    PRACTICE("合成练习"), STILL("相机定格"), IMPORT("导入照片"),
}

internal class FrozenFrame private constructor(
    pixels: Lazy<Bitmap>, val info: FrameInfo, val origin: Origin,
    val crop: FrameCrop?, val selection: CaptureRequest.Selection?,
    private val captured: StripeCalibration,
) {
    val bitmap by pixels

    constructor(
        bitmap: Bitmap, info: FrameInfo, origin: Origin,
        crop: FrameCrop? = null, selection: CaptureRequest.Selection? = null,
        captured: StripeCalibration = StripeStore.active,
    ) : this(lazyOf(bitmap),info,origin,crop,selection,captured) {
        require(info.widthPx == bitmap.width && info.heightPx == bitmap.height)
        require(origin != Origin.PRACTICE)
    }

    fun photo(stripes: StripeCalibration = captured): TablePhoto {
        val data = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(data, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return TablePhoto(info, data, stripes)
    }

    companion object {
        /** 仅供相机快门。先用曝光、方向和裁剪核对定位，解码只在预检读取首图时发生一次。 */
        fun tracked(stamp: Long, crop: FrameCrop, decode: () -> Bitmap): FrozenFrame {
            val info = FrameInfo(stamp,crop.uprightWidth,crop.uprightHeight)
            val pixels = lazy {
                decode().also { require(it.width == info.widthPx && it.height == info.heightPx) }
            }
            return FrozenFrame(pixels,info,Origin.STILL,crop,null,StripeStore.active)
        }

        /** 随包配置只读，导入参数可撤回。 */
        internal val calibration: StripeCalibration? by lazy {
            try {
                FrozenFrame::class.java.getResourceAsStream("/cuecontour/stripe_calibration.txt")
                    ?.use { StripeStore.read(it) }
            } catch (_: java.io.IOException) { null }
        }

        /** ImageProxy 的生命周期只在分析线程内。拷贝成功或失败均由调用方负责 close。 */
        fun capture(image: ImageProxy): FrozenFrame {
            val raw = image.toBitmap()
            val rect = image.cropRect
            val crop = FrameCrop(rect.left, rect.top, rect.width(), rect.height(), image.imageInfo.rotationDegrees)
            val matrix = Matrix().apply { setRotate(crop.clockwise.toFloat()) }
            val bitmap = Bitmap.createBitmap(raw, crop.left, crop.top, crop.width, crop.height, matrix, true)
            val info = FrameInfo(image.imageInfo.timestamp, crop.uprightWidth, crop.uprightHeight)
            return FrozenFrame(bitmap, info, Origin.STILL, crop)
        }

        /** 只读取用户单独选中的图片。不保留 URI、文件名、定位或 EXIF。 */
        fun read(resolver: ContentResolver, uri: Uri): FrozenFrame {
            require(uri.scheme == ContentResolver.SCHEME_CONTENT) { "请选择设备中的图片" }
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            require(minOf(options.outWidth, options.outHeight) >= 96) { "图片过小或无法读取" }
            val edge = maxOf(options.outWidth, options.outHeight)
            while (edge / options.inSampleSize.coerceAtLeast(1) > 2560) {
                options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
            }
            options.inJustDecodeBounds = false
            options.inPreferredConfig = Bitmap.Config.ARGB_8888
            val exif = runCatching {
                resolver.openInputStream(uri)?.use { ExifInterface(it) }
            }.getOrNull()
            val raw = requireNotNull(resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) })
            val matrix = Matrix().apply {
                if (exif?.isFlipped == true) postScale(-1f, 1f)
                postRotate(exif?.rotationDegrees?.toFloat() ?: 0f)
            }
            val upright = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
            val info = FrameInfo(SystemClock.elapsedRealtimeNanos(), upright.width, upright.height)
            return FrozenFrame(upright, info, Origin.IMPORT)
        }
    }
}
