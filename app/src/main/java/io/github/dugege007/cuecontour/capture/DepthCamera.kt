package io.github.dugege007.cuecontour.capture

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics as C
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest as R
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Size
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean

/** 仅开发者主动开启的独占后摄会话。一份请求同时写 YUV 与 DEPTH16，失败后释放再交回 CameraX。 */
internal class DepthCamera(
    private val context: Context, private val evidence: CameraEvidence,
    private val configured: (C,Size,Size) -> Unit,
    private val preview: (Image,Int) -> Unit,
    private val measurement: (Image) -> Unit,
    private val fallback: (String) -> Unit,
) : Closeable {
    private class Streams(val id: String,val camera: C,val color: Size,val depth: Size)
    private val thread = HandlerThread("depth-capture").apply { start() }
    private val queue = Handler(thread.looper)
    // 图像回调允许丢弃旧像素。相机参数要保留每个曝光，不能在同一线程排在图像分析之后。
    private val results = HandlerThread("camera-parameters").apply { start() }
    private val parameters = Handler(results.looper)
    private val stopped = AtomicBoolean()
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var color: ImageReader? = null
    private var depth: ImageReader? = null
    private var rgb = false
    private var measured = false
    private var started = false

    companion object {
        fun canPair(facing: Int?,orientation: Int?,flags: IntArray?,exclusive: Boolean?) =
            facing == C.LENS_FACING_BACK && orientation in listOf(0,90,180,270) &&
                flags?.contains(C.REQUEST_AVAILABLE_CAPABILITIES_DEPTH_OUTPUT) == true && exclusive == false
    }

    private fun choose(manager: CameraManager): Streams? {
        for (id in manager.cameraIdList) {
            val c = manager.getCameraCharacteristics(id)
            if (!canPair(c.get(C.LENS_FACING),c.get(C.SENSOR_ORIENTATION),
                c.get(C.REQUEST_AVAILABLE_CAPABILITIES),c.get(C.DEPTH_DEPTH_IS_EXCLUSIVE))) continue
            val formats = c.get(C.SCALER_STREAM_CONFIGURATION_MAP) ?: continue
            val d = formats.getOutputSizes(ImageFormat.DEPTH16)?.filter {
                it.width in 1..1280 && it.height in 1..960
            }?.minByOrNull { kotlin.math.abs(it.width*it.height-320*240) } ?: continue
            val yuv = formats.getOutputSizes(ImageFormat.YUV_420_888)?.filter {
                it.width in 640..1280 && it.height in 360..960 && it.width%2 == 0 && it.height%2 == 0
            }?.minByOrNull { kotlin.math.abs(it.width-1280)+kotlin.math.abs(it.height-720) } ?: continue
            return Streams(id,c,yuv,d)
        }
        return null
    }

    fun start() {
        queue.post {
            if (stopped.get()) return@post
            try {
                val manager = requireNotNull(context.getSystemService(CameraManager::class.java))
                val pair = choose(manager)
                if (pair == null) {
                    fail("unsupported")
                    return@post
                }
                fun output(size: Size,format: Int) =
                    ImageReader.newInstance(size.width,size.height,format,3)
                color = output(pair.color,ImageFormat.YUV_420_888)
                depth = output(pair.depth,ImageFormat.DEPTH16)
                color?.setOnImageAvailableListener({ reader -> consume(reader,pair,true) },queue)
                depth?.setOnImageAvailableListener({ reader -> consume(reader,pair,false) },queue)
                if (context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                    fail("camera_permission")
                    return@post
                }
                manager.openCamera(pair.id,object : CameraDevice.StateCallback() {
                    override fun onOpened(device: CameraDevice) {
                        if (stopped.get() || !queue.post {
                            if (stopped.get()) device.close() else {
                                camera = device
                                connect(device)
                            }
                        }) device.close()
                    }
                    override fun onDisconnected(device: CameraDevice) {
                        device.close()
                        queue.post { fail("disconnected") }
                    }
                    override fun onError(device: CameraDevice, error: Int) {
                        device.close()
                        queue.post { fail("camera_error") }
                    }
                },Handler(Looper.getMainLooper()))
                queue.postDelayed({ if (!started) fail("missing_stream") },5000)
            } catch (_: Exception) { fail("open_failed") }
        }
    }

    @Suppress("DEPRECATION") // API 26–27 也使用相同的一次性会话请求。
    private fun connect(device: CameraDevice) {
        try {
            val targets = listOf(requireNotNull(color).surface,requireNotNull(depth).surface)
            device.createCaptureSession(targets,object : CameraCaptureSession.StateCallback() {
                override fun onConfigureFailed(session: CameraCaptureSession) { fail("combination_rejected") }
                override fun onConfigured(s: CameraCaptureSession) {
                    if (stopped.get()) { s.close(); return }
                    session = s
                    try {
                        val request = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
                        targets.forEach(request::addTarget)
                        request.set(R.CONTROL_VIDEO_STABILIZATION_MODE,R.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
                        s.setRepeatingRequest(request.build(),evidence,parameters)
                    } catch (_: Exception) { fail("request_rejected") }
                }
            },queue)
        } catch (_: Exception) { fail("session_failed") }
    }

    private fun consume(reader: ImageReader,pair: Streams,visible: Boolean) {
        if (stopped.get()) return
        try {
            val image = reader.acquireLatestImage() ?: return
            try {
                if (visible) rgb = true else measured = true
                if (rgb && measured && !started) {
                    configured(pair.camera,pair.color,pair.depth)
                    started = true
                }
                if (started) {
                    if (visible) preview(image,requireNotNull(pair.camera.get(C.SENSOR_ORIENTATION)))
                    else measurement(image)
                }
            } finally { image.close() }
        } catch (_: Exception) { fail("frame_failed") }
    }

    private fun fail(code: String) {
        if (!stopped.compareAndSet(false,true)) return
        release()
        fallback(code)
    }

    private fun release() {
        runCatching { session?.close() }
        runCatching { camera?.close() }
        runCatching { color?.close() }
        runCatching { depth?.close() }
        results.quitSafely()
        thread.quitSafely()
    }

    override fun close() {
        if (stopped.compareAndSet(false,true)) queue.post { release() }
    }
}
