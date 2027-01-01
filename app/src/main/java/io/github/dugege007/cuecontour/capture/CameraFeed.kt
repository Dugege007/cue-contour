package io.github.dugege007.cuecontour.capture

import android.content.Context
import android.graphics.Bitmap
import android.hardware.camera2.CameraCharacteristics as C
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import org.json.JSONObject
import android.util.Size
import android.view.Surface
import androidx.camera.core.*
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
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

/** 相机、跟踪、定格与可选录像共用绑定。跟踪关闭时逐帧只统计时间。 */
internal class CameraFeed(
    context: Context, private val wantDepth: Boolean, private val bindRecorder: Boolean,
) {
    // 只标识本次预览绑定，不携带设备信息，不跨采集来源复用。
    val stream = PreviewStream()
    val tracking = TrackingFeed(context)
    private var evidence = CameraEvidence()
    @Volatile private var recording: ScanRecording? = null
    fun calibration() = paired?.let { JSONObject(it.toString()) }
        ?: CameraEvidence.calibration(observed?.cameraInfo)
            .put("backend","cameraX").put("depthFallback",unavailable)

    fun start(session: ScanRecording) {
        check(!closed && recording == null && ready && problem == null)
        if (session.journal.full) {
            evidence.journal = session.journal
            tracking.sensors.record(session.journal)
        }
        recording = session
    }

    fun end(session: ScanRecording) {
        if (recording !== session) return
        recording = null
        session.stop()
        evidence.journal = null
        tracking.sensors.record(null)
    }

    private val main = ContextCompat.getMainExecutor(context)
    private val analyzer = Executors.newSingleThreadExecutor()
    private val slot = AnalysisSlot()
    private val future = ProcessCameraProvider.getInstance(context)
    private var provider: ProcessCameraProvider? = null
    private var observed: Camera? = null
    private var preview: Preview? = null
    private var analysis: ImageAnalysis? = null
    @Volatile private var closed = false
    @Volatile private var rotation = Surface.ROTATION_0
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
            tracking.source(null)
            problem = "相机暂不可用，请关闭其他拍摄应用后重试"
        } else if (state.type == CameraState.Type.OPEN) {
            tracking.source(observed?.cameraInfo?.let(TrackingLens::read))
            problem = null
        } else {
            tracking.source(null)
            ready = false
        }
    }

    fun rotate(nextRotation: Int) {
        if (rotation == nextRotation) return
        rotation = nextRotation
        recording?.journal?.event("ROTATE",reason=nextRotation.toString())
        tracking.restart()
        preview?.targetRotation = rotation
        analysis?.targetRotation = rotation
        // 录像方向由片段开始时固定，转屏时不重新绑定。
    }

    private var depthOwner: LifecycleOwner? = null
    private var lifecycle: LifecycleEventObserver? = null
    @Volatile private var direct: DepthCamera? = null
    private var paired: JSONObject? = null
    private var unavailable: String? = null
    var depthLabel by mutableStateOf(if (wantDepth) "检查深度" else "")
        private set
    var directPreview by mutableStateOf<Bitmap?>(null)
        private set

    private fun releaseDirect() {
        val session = direct ?: return
        direct = null
        recording?.let(::end)
        session.close()
        evidence = CameraEvidence()
        ready = false
        paired = null
        directPreview = null
        tracking.source(null)
        depthLabel = "检查深度"
    }

    fun bind(
        owner: LifecycleOwner, view: PreviewView, request: () -> CaptureRequest?,
        complete: (Long, FrozenFrame?, FrameClarity?, TrackingPreview?) -> Unit,
    ) {
        if (!wantDepth) return standard(owner,view,request,complete)
        val listener = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) releaseDirect()
            if (closed || direct != null || unavailable != null || event != Lifecycle.Event.ON_START)
                return@LifecycleEventObserver
            lateinit var camera: DepthCamera
            camera = DepthCamera(view.context.applicationContext,evidence,
                configured = { c,yuv,depth ->
                    val info = CameraEvidence.calibration(null,c)
                        .put("backend","camera2").put("depthStatus","paired_session")
                        .put("colorSize",yuv.toString()).put("depthSize",depth.toString())
                    main.execute {
                        if (!closed && direct === camera) {
                            tracking.source(TrackingLens(c.get(C.SENSOR_ORIENTATION),
                                info.optString("clock") == "REALTIME",null,nominal=true))
                            paired = info
                            depthLabel = "深度同录"
                        }
                    }
                },
                preview = { image, orientation ->
                    val input = ColorInput.from(image,(orientation-rotation*90+360)%360)
                    process(input,request,complete,camera)
                },
                measurement = { if (!closed && direct === camera) recording?.journal?.depth(it) },
                fallback = { failure ->
                    main.execute {
                        if (!closed && direct === camera) {
                            recording?.journal?.event("DEPTH_LOST",reason=failure)
                            releaseDirect()
                            unavailable = failure
                            depthLabel = "无深度"
                            standard(owner,view,request,complete)
                        }
                    }
                },
            )
            direct = camera
            camera.start()
        }
        depthOwner = owner
        lifecycle = listener
        owner.lifecycle.addObserver(listener)
    }

    private fun process(
        image: ColorInput, request: () -> CaptureRequest?,
        complete: (Long, FrozenFrame?, FrameClarity?, TrackingPreview?) -> Unit,
        camera: DepthCamera? = null,
    ) {
        fun active() = !closed && direct === camera
        try {
            if (!active()) return
            val now = image.stamp
            if (previousTime == 0L || now <= previousTime || now - previousTime > 3_000_000_000L) {
                previousTime = now
                frames = 0
                main.execute { if (active()) ready = true }
            } else if (now - previousTime >= 1_000_000_000L) {
                val rate = ((frames + 1) * 1_000_000_000L / (now - previousTime)).toInt()
                main.execute { if (active()) { ready = true; frameRate = rate } }
                previousTime = now
                frames = 0
            } else frames++
            val arrivedNs = AnalysisTrace.now()
            val current = recording
            val analyze = slot.available
            val exposure = try { current?.receive(image,analyze) } catch (_: RuntimeException) {
                current?.stop()
                null
            }
            val trace = if (exposure?.journal?.full == true) AnalysisTrace() else null
            val accepted = analyze && slot.dispatch(background = exposure != null) {
                val shot = request()
                if (shot != null) current?.journal?.event("SHUTTER",exposure?.id)
                val copy = if (camera != null) TrackingPixels.copy(image,tracking.edge) else null
                val frame = copy?.let {
                    Bitmap.createBitmap(it.argb,it.info.widthPx,it.info.heightPx,Bitmap.Config.ARGB_8888)
                }
                if (frame != null) main.execute { if (active()) directPreview = frame }
                val work = runCatching { tracking.prepare(image,copy,frame,trace,arrivedNs) }
                    .onFailure { trace?.result = "PREPARE_FAILED" }.getOrNull()
                if (shot == null && work == null && exposure == null) return@dispatch null
                val frozen = if (shot != null) runCatching {
                    image.freeze(shot.withTracking)
                }.getOrNull() else null
                image.close()
                Runnable {
                    // 相机缓冲先归还，随后才衡量本次拍摄的副本，不占用主线程。
                    if (!active()) return@Runnable
                    val next = work?.let { runCatching(it).onFailure { trace?.result = "ANALYSIS_FAILED" }.getOrNull() }
                    val readyNs = android.os.SystemClock.elapsedRealtimeNanos()
                    val clarity = if (shot?.choose == true && frozen != null) {
                        runCatching { FrameClarity.measure(frozen.photo()) }.getOrNull()
                    } else null
                    main.execute {
                        if (active()) {
                            val shown = if (work != null) tracking.publish(next) else null
                            if (next != null && shown == null) trace?.result = "NOT_PUBLISHED"
                            exposure?.publish(shown,readyNs,trace)
                            if (shot != null) complete(shot.ticket,frozen,clarity,shown)
                        }
                    }
                }
            }
            if (!accepted && exposure != null && trace != null) {
                trace.result = "BUSY"
                exposure.publish(null,AnalysisTrace.now(),trace)
            }
        } finally {
            image.close()
        }
    }

    @androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
    private fun standard(
        owner: LifecycleOwner,
        view: PreviewView,
        request: () -> CaptureRequest?,
        complete: (Long, FrozenFrame?, FrameClarity?, TrackingPreview?) -> Unit,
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
                val analysisBuilder = ImageAnalysis.Builder().setTargetRotation(rotation)
                    .setResolutionSelector(resolution)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                Camera2Interop.Extender(analysisBuilder).setSessionCaptureCallback(evidence)
                val still = analysisBuilder.build()
                preview = live
                analysis = still
                live.setSurfaceProvider(view.surfaceProvider)
                still.setAnalyzer(analyzer) { image ->
                    val input = try { ColorInput.from(image) } catch (_: RuntimeException) {
                        image.close()
                        return@setAnalyzer
                    }
                    process(input,request,complete)
                }
                // AR 从分析帧直接编码。此时绑定闲置的 VideoCapture 会占用另一个编码器和相机输出。
                val camera = if (!bindRecorder) source.bindToLifecycle(owner,selector,live,still) else try {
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
        lifecycle?.let { depthOwner?.lifecycle?.removeObserver(it) }
        releaseDirect()
        recording?.let(::end)
        tracking.target(null)
        tracking.source(null)
        tracking.sensors.close()
        analysis?.clearAnalyzer()
        observed?.cameraInfo?.cameraState?.removeObserver(cameraState)
        val cases = listOfNotNull(preview, analysis, video)
        if (cases.isNotEmpty()) provider?.unbind(*cases.toTypedArray())
        slot.close()
        analyzer.shutdown()
    }
}
