package io.github.dugege007.cuecontour.capture

import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics as C
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest as Request
import android.hardware.camera2.CaptureResult as R
import android.hardware.camera2.TotalCaptureResult
import android.os.Build
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraInfo
import org.json.JSONArray
import org.json.JSONObject

private fun Rect.pixels() = JSONArray(listOf(left,top,right,bottom))

/** 只保留本次配置的可公开测量，系统镜头 ID 映射成片段局部序号。 */
internal class CameraEvidence : CameraCaptureSession.CaptureCallback() {
    @Volatile var journal: CaptureJournal? = null
    override fun onCaptureCompleted(session: CameraCaptureSession, request: Request, result: TotalCaptureResult) {
        val target = journal ?: return
        val stamp = result.get(R.SENSOR_TIMESTAMP) ?: return
        val physical = if (Build.VERSION.SDK_INT >= 29) result.get(R.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID) else null
        val info = JSONObject().put("frame",result.frameNumber).put("timestampNs",stamp)
            .put("exposureNs",result.get(R.SENSOR_EXPOSURE_TIME))
            .put("skewNs",result.get(R.SENSOR_ROLLING_SHUTTER_SKEW))
            .put("iso",result.get(R.SENSOR_SENSITIVITY))
            .put("focusDiopters",result.get(R.LENS_FOCUS_DISTANCE)?.takeIf { it.isFinite() })
            .put("focalMm",result.get(R.LENS_FOCAL_LENGTH)?.takeIf { it.isFinite() })
            .put("crop",result.get(R.SCALER_CROP_REGION)?.pixels())
            .put("eis",result.get(R.CONTROL_VIDEO_STABILIZATION_MODE))
            .put("ois",result.get(R.LENS_OPTICAL_STABILIZATION_MODE))
        if (Build.VERSION.SDK_INT >= 30) info.put("zoom",result.get(R.CONTROL_ZOOM_RATIO)?.takeIf { it.isFinite() })
        if (Build.VERSION.SDK_INT >= 28) info.put("distortionMode",result.get(R.DISTORTION_CORRECTION_MODE))
        target.camera(stamp,physical,info)
    }

    companion object {
        @androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
        fun calibration(camera: CameraInfo?,native: C? = null): JSONObject {
            val data = JSONObject().put("lens","rear-1").put("depthStatus","unverified")
                .put("clock","UNKNOWN").put("mirrored",false)
            if (camera == null && native == null) return data
            runCatching {
                val source = camera?.let { Camera2CameraInfo.from(it) }
                fun <T> get(key: C.Key<T>) = native?.get(key) ?: source?.getCameraCharacteristic(key)
                fun vector(key: C.Key<FloatArray>) = get(key)?.takeIf { a -> a.all { it.isFinite() } }
                    ?.let { JSONArray(it) }
                data.put("orientation",get(C.SENSOR_ORIENTATION)).put("active",get(C.SENSOR_INFO_ACTIVE_ARRAY_SIZE)?.pixels())
                    .put("preCorrection",get(C.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE)?.pixels())
                    .put("intrinsics",vector(C.LENS_INTRINSIC_CALIBRATION))
                    .put("focalLengthsMm",vector(C.LENS_INFO_AVAILABLE_FOCAL_LENGTHS))
                    .put("poseTranslationM",vector(C.LENS_POSE_TRANSLATION))
                    .put("poseRotation",vector(C.LENS_POSE_ROTATION))
                    .put("clock",if (get(C.SENSOR_INFO_TIMESTAMP_SOURCE) == C.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME)
                        "REALTIME" else "UNKNOWN")
                if (Build.VERSION.SDK_INT >= 28) {
                    data.put("poseReference",get(C.LENS_POSE_REFERENCE)).put("distortion",vector(C.LENS_DISTORTION))
                }
                val depth = get(C.REQUEST_AVAILABLE_CAPABILITIES)?.contains(C.REQUEST_AVAILABLE_CAPABILITIES_DEPTH_OUTPUT)
                val formats = get(C.SCALER_STREAM_CONFIGURATION_MAP)
                val sizes = if (depth == true) formats?.getOutputSizes(ImageFormat.DEPTH16) else null
                data.put("depth16",JSONArray(sizes.orEmpty().map { it.toString() }))
                    .put("exclusive",get(C.DEPTH_DEPTH_IS_EXCLUSIVE))
                    .put("depthStatus",when {
                        sizes.isNullOrEmpty() -> "not_advertised"
                        get(C.DEPTH_DEPTH_IS_EXCLUSIVE) != false -> "exclusive_or_unknown"
                        else -> "declared_not_verified"
                    })
            }
            return data
        }

        fun rearDepth(context: Context): String = runCatching {
            val manager = requireNotNull(context.getSystemService(CameraManager::class.java))
            val cameras = manager.cameraIdList.map { manager.getCameraCharacteristics(it) }
                .filter { it.get(C.LENS_FACING) == C.LENS_FACING_BACK }
            when {
                cameras.isEmpty() -> "未找到后摄"
                else -> cameras.mapIndexed { index,c ->
                    val sizes = if (c.get(C.REQUEST_AVAILABLE_CAPABILITIES)?.contains(
                            C.REQUEST_AVAILABLE_CAPABILITIES_DEPTH_OUTPUT) == true)
                        c.get(C.SCALER_STREAM_CONFIGURATION_MAP)?.getOutputSizes(ImageFormat.DEPTH16) else null
                    val state = when {
                        sizes.isNullOrEmpty() -> "未报告深度"
                        c.get(C.DEPTH_DEPTH_IS_EXCLUSIVE) != false -> "深度互斥或并发未知"
                        else -> "声明深度 ${sizes.first()}，同录待实测"
                    }
                    "后摄 ${index+1} · $state"
                }.joinToString("\n")
            }
        }.getOrDefault("后摄能力暂不可用")
    }
}
