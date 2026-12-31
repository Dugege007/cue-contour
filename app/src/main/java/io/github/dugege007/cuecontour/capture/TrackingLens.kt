package io.github.dugege007.cuecontour.capture

import android.graphics.Matrix
import android.hardware.camera2.CameraCharacteristics
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraInfo
import io.github.dugege007.cuecontour.core.*
import kotlin.math.*

/** 仅保留内参、背摄方向与时钟能力。不保存厂商、镜头编号或设备标识。 */
internal class TrackingLens(
    val orientation: Int?, val realtime: Boolean, private val calibration: FloatArray?,
    val nominal: Boolean = false,
) {
    fun degrees(crop: FrameCrop) = orientation?.let { (crop.clockwise-it+360)%360 }

    /** 传感器标定 → 分析缓冲 → 裁剪、转正 → 缩放。几何未知时由完整四边尝试反求焦距。 */
    fun map(transform: Matrix, crop: FrameCrop, info: FrameInfo): CameraIntrinsics? {
        val intrinsic = calibration ?: return null
        val axes = floatArrayOf(intrinsic[0],0f,0f,intrinsic[1])
        val center = floatArrayOf(intrinsic[2],intrinsic[3])
        transform.mapVectors(axes)
        transform.mapPoints(center)
        if (axes.any { !it.isFinite() } || center.any { !it.isFinite() } ||
            axes[0] <= 0f || axes[3] <= 0f || abs(axes[1])+abs(axes[2]) > 1f) return null
        val p = crop.rotate(ImagePoint(center[0].toDouble(),center[1].toDouble()))
        val sx = info.widthPx.toDouble()/crop.uprightWidth
        val sy = info.heightPx.toDouble()/crop.uprightHeight
        val fx = sx*axes[if (crop.clockwise%180 == 0) 0 else 3]
        val fy = sy*axes[if (crop.clockwise%180 == 0) 3 else 0]
        val size = max(info.widthPx,info.heightPx)
        if (fx/size !in .25..3.5 || fx/fy !in .95..1.05 ||
            p.xPx/crop.uprightWidth !in .25..0.75 || p.yPx/crop.uprightHeight !in .25..0.75) return null
        return CameraIntrinsics(info,fx,fy,p.xPx*sx,p.yPx*sy)
    }

    companion object {
        @androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
        fun read(info: CameraInfo): TrackingLens {
            return try {
                val source = Camera2CameraInfo.from(info)
                fun <T> get(key: CameraCharacteristics.Key<T>) = source.getCameraCharacteristic(key)
                val angle = get(CameraCharacteristics.SENSOR_ORIENTATION)?.takeIf { it in listOf(0,90,180,270) }
                val realtime = get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE) ==
                    CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
                val measured = get(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION)
                val active = get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
                val before = get(CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE)
                val single = get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.singleOrNull()
                val sensor = get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
                val pixels = get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
                val precise = measured != null && measured.size >= 5 && abs(measured[4]) < 1f &&
                    active != null && before != null
                val intrinsic = when {
                    precise -> floatArrayOf(
                            measured[0],measured[1],measured[2]+before.left-active.left,
                            measured[3]+before.top-active.top,
                        )
                    single != null && sensor != null && pixels != null && active != null -> floatArrayOf(
                        single*pixels.width/sensor.width,single*pixels.height/sensor.height,
                        active.width()*.5f,active.height()*.5f,
                    )
                    else -> null
                }
                TrackingLens(angle,realtime,intrinsic,nominal = !precise)
            } catch (_: RuntimeException) {
                TrackingLens(null,false,null)
            }
        }
    }
}
