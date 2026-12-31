package io.github.dugege007.cuecontour.capture

import android.content.Context
import android.util.Size
import android.view.Surface
import androidx.camera.core.*
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.VideoCapture
import androidx.camera.view.PreviewView
import androidx.compose.runtime.*
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer
import io.github.dugege007.cuecontour.core.FrameClarity
import java.util.concurrent.Executors

/** 一个取景页只持有自己的 CameraX 用例。逐帧只统计时间，不保留预览缓冲。 */
internal class CameraFeed(context: Context) {
    // 只标识本次预览绑定，不携带设备信息，不跨采集来源复用。
    val stream = PreviewStream()
    private val main = ContextCompat.getMainExecutor(context)
    private val analyzer = Executors.newSingleThreadExecutor()
    private val future = ProcessCameraProvider.getInstance(context)
    private var provider: ProcessCameraProvider? = null
    private var observed: Camera? = null
    private var preview: Preview? = null
    private var analysis: ImageAnalysis? = null
    @Volatile private var closed = false
    private var rotation = Surface.ROTATION_0
    private var previousTime = 0L
    private var frames = 0
    var video by mutableStateOf<VideoCapture<Recorder>?>(null)
        private set
    var ready by mutableStateOf(false)
        private set
    var problem by mutableStateOf<String?>(null)
        private set
    var frameRate by mutableIntStateOf(0)
        private set
    private val cameraState = Observer<CameraState> { state ->
        if (closed) return@Observer
        if (state.error != null) {
            ready = false
            problem = "相机暂不可用，请关闭其他拍摄应用后重试"
        } else if (state.type == CameraState.Type.OPEN) {
            problem = null
        } else {
            ready = false
        }
    }

    fun rotate(nextRotation: Int) {
        if (rotation == nextRotation) return
        rotation = nextRotation
        preview?.targetRotation = rotation
        analysis?.targetRotation = rotation
        // 录像方向由片段开始时固定，转屏时不重新绑定。
    }

    fun bind(
        owner: LifecycleOwner,
        view: PreviewView,
        request: () -> CaptureRequest?,
        complete: (Long, FrozenFrame?, FrameClarity?) -> Unit,
    ) {
        future.addListener({
            if (closed) return@addListener
            try {
                val source = future.get()
                provider = source
                val selector = CameraSelector.DEFAULT_BACK_CAMERA
                if (!source.hasCamera(selector)) {
                    problem = "设备没有可用的后置相机，可改用照片"
                    return@addListener
                }
                val resolution = ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(ResolutionStrategy(
                        Size(1920, 1080), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER,
                    )).build()
                val live = Preview.Builder().setTargetRotation(rotation)
                    .setResolutionSelector(resolution).build()
                val still = ImageAnalysis.Builder().setTargetRotation(rotation)
                    .setResolutionSelector(resolution)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                preview = live
                analysis = still
                live.setSurfaceProvider(view.surfaceProvider)
                still.setAnalyzer(analyzer) { image ->
                    val (shot, frozen) = try {
                        if (closed) return@setAnalyzer
                        val now = image.imageInfo.timestamp
                        if (previousTime == 0L || now <= previousTime || now - previousTime > 3_000_000_000L) {
                            previousTime = now
                            frames = 0
                            main.execute { if (!closed) ready = true }
                        } else if (now - previousTime >= 1_000_000_000L) {
                            val rate = ((frames + 1) * 1_000_000_000L / (now - previousTime)).toInt()
                            main.execute { if (!closed) { ready = true; frameRate = rate } }
                            previousTime = now
                            frames = 0
                        } else frames++
                        val next = request() ?: return@setAnalyzer
                        next to runCatching { FrozenFrame.capture(image) }.getOrNull()
                    } finally {
                        image.close()
                    }
                    // 相机缓冲先归还，随后才衡量本次拍摄的副本，不占用主线程。
                    val clarity = if (!closed && shot.choose && frozen != null) {
                        runCatching { FrameClarity.measure(frozen.photo()) }.getOrNull()
                    } else null
                    main.execute { if (!closed) complete(shot.ticket, frozen, clarity) }
                }
                val camera = try {
                    val quality = QualitySelector.fromOrderedList(
                        listOf(Quality.FHD, Quality.HD, Quality.SD),
                        FallbackStrategy.lowerQualityOrHigherThan(Quality.SD),
                    )
                    val clip = VideoCapture.withOutput(Recorder.Builder().setQualitySelector(quality).build())
                    clip.targetRotation = rotation
                    source.bindToLifecycle(owner, selector, live, still, clip).also { video = clip }
                } catch (_: IllegalArgumentException) {
                    source.unbind(live, still)
                    source.bindToLifecycle(owner, selector, live, still)
                }
                observed = camera
                camera.cameraInfo.cameraState.observe(owner, cameraState)
            } catch (_: Exception) {
                problem = "相机初始化失败。请检查权限，或选择一张照片"
            }
        }, main)
    }

    fun close() {
        closed = true
        analysis?.clearAnalyzer()
        observed?.cameraInfo?.cameraState?.removeObserver(cameraState)
        val cases = listOfNotNull(preview, analysis, video)
        if (cases.isNotEmpty()) provider?.unbind(*cases.toTypedArray())
        analyzer.shutdown()
    }
}
