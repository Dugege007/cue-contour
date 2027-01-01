package io.github.dugege007.cuecontour.capture

import android.content.Context
import android.graphics.Bitmap
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.*
import io.github.dugege007.cuecontour.core.*
import kotlinx.coroutines.*

internal class TrackedShot(
    val corners: List<ImagePoint>, val alignment: TableAlignment, val balls: LiveBallFrame?,
    val numbers: NumberSnapshot? = null,
)

/** 只有确认同源、同帧、同裁剪的结果才能随本次快门进入球位核对。 */
internal class TrackingPreview(
    val epoch: Any, val deadlineNs: Long, val crop: FrameCrop,
    val state: AlignmentState, val alignment: TableAlignment?, val bitmap: Bitmap?,
    balls: LiveBallFrame? = null, numbers: NumberSnapshot? = null,
) {
    internal var exposure: Exposure? = null
    internal var series: Any = epoch
    val balls = balls?.takeIf {
        if (alignment != null) it.info == alignment.camera.info
        else it.continuity?.local == true && it.visible.isNotEmpty() && bitmap != null &&
            it.info.widthPx == bitmap.width && it.info.heightPx == bitmap.height &&
            state in setOf(AlignmentState.FIND_TABLE,AlignmentState.STABILIZING)
    }
    val numbers = numbers?.takeIf { it.timeNs == this.balls?.info?.timestampNs }
    val label = this.numbers?.let { NumberInk.choose(this.balls,it) }
    val local get() = balls?.continuity?.local == true
    val showing get() = alignment != null || local
    fun visible(now: Long) = now in deadlineNs-LIFETIME_NS..deadlineNs
    val canFreeze get() = !local && alignment?.bedCorners?.size == 4 && balls?.moved != true

    fun freeze(frame: FrozenFrame): TrackedShot? {
        val lock = alignment ?: return null
        val info = lock.camera.info
        if (frame.origin != Origin.STILL || frame.crop != crop || frame.info.timestampNs != info.timestampNs ||
            frame.info.widthPx != crop.uprightWidth || frame.info.heightPx != crop.uprightHeight || !canFreeze) return null
        val corners = lock.bedCorners.map {
            ImagePoint(it.xPx*frame.info.widthPx/info.widthPx,it.yPx*frame.info.heightPx/info.heightPx)
        }
        return TrackedShot(corners,lock,balls,numbers)
    }

    companion object { const val LIFETIME_NS = 250_000_000L }
}

/** 沿用唯一的 CameraX 分析器。会话替换、暂停或旋转后，即使后台计算稍后才完成也不能再画。 */
internal class TrackingFeed(context: Context) {
    val sensors = MotionSource(context)
    private val settings = ScanTrials(context)
    private val main = Handler(Looper.getMainLooper())
    private var table: TableSpec? = null
    private var lens: TrackingLens? = null
    @Volatile private var run: Session? = null
    val edge get() = run?.budget?.edge ?: 800
    var preview by mutableStateOf<TrackingPreview?>(null)
        private set
    private val expire = Runnable { withdraw("expired") }

    private fun withdraw(reason: String) {
        preview?.exposure?.let { it.journal.event("CLEAR",it.id,reason) }
        preview = null
    }

    fun target(value: TableSpec?) {
        table = value
        restart()
    }

    fun source(value: TrackingLens?) {
        lens = value
        restart()
    }

    fun restart() {
        main.removeCallbacks(expire)
        withdraw("reset")
        val old = run
        run = null
        if (old != null) {
            sensors.track(null)
            old.close()
        }
        val spec = table ?: return
        val optics = lens ?: return
        val session = Session(spec,optics,settings)
        if (optics.realtime && optics.orientation != null) sensors.track(session)
        run = session
    }

    /** 分析线程持有的都是自有像素。此函数返回后先归还相机缓冲，再执行返回的计算。 */
    fun prepare(image: ColorInput, cached: TrackingPixels? = null, visible: Bitmap? = null,
                trace: AnalysisTrace? = null, arrivedNs: Long = AnalysisTrace.now()): (() -> TrackingPreview?)? {
        val session = run ?: return null
        val received = arrivedNs
        val time = image.stamp
        // 有的设备声明 REALTIME，但曝光戳在回调之后。此时只用接收时刻管撤画，停用惯性配对。
        if (time > received) session.clockConsistent = false
        val start = if (session.clockConsistent) time else received
        val deadline = start+TrackingPreview.LIFETIME_NS
        val copy = if (start in 0..received && AnalysisTrace.now() <= deadline) {
            try { cached ?: TrackingPixels.copy(image,session.budget.edge) } catch (_: RuntimeException) { null }
        } else null
        val k = copy?.let { image.transform?.let { m -> session.lens.map(m,copy.crop,copy.info) } }
        val patches = if (copy != null) runCatching { session.windows(image,copy) }.getOrDefault(emptyMap())
            else emptyMap()
        trace?.longEdge = copy?.info?.let { maxOf(it.widthPx,it.heightPx) }
        trace?.preparedNs = AnalysisTrace.now()
        return calculate@{
            trace?.workNs = AnalysisTrace.now()
            fun skip(reason: String): TrackingPreview? {
                if (reason == "PREPARE_LATE" || reason == "ANALYSIS_LATE")
                    session.budget.finished(AnalysisTrace.now()-received,false)
                trace?.result = reason
                return null
            }
            if (run !== session) return@calculate skip("REPLACED")
            if (copy == null) return@calculate skip(when {
                received > deadline -> "INPUT_LATE"
                AnalysisTrace.now() > deadline -> "PREPARE_LATE"
                else -> "COPY_FAILED"
            })
            if (SystemClock.elapsedRealtimeNanos() > deadline) return@calculate skip("PREPARE_LATE")
            val (reading,balls,numbers) = session.analyze(copy,k,patches,trace)
            if (run !== session) return@calculate skip("REPLACED")
            if (SystemClock.elapsedRealtimeNanos() > deadline) return@calculate skip("ANALYSIS_LATE")
            if (session.rejectsAlignment() && balls?.continuity?.local != true) return@calculate skip("REJECTED")
            val bitmap = if (reading.alignment == null && balls?.continuity?.local != true) null else
                visible ?: Bitmap.createBitmap(copy.argb,copy.info.widthPx,copy.info.heightPx,Bitmap.Config.ARGB_8888)
            // 局部观测能证明球缘，不能证明本帧三边解。整桌重检回来后再恢复库线与快门。
            val view = if (balls?.continuity?.local == true)
                TrackingPreview(session,deadline,copy.crop,AlignmentState.FIND_TABLE,null,bitmap,balls,numbers)
            else TrackingPreview(session,deadline,copy.crop,reading.state,reading.alignment,bitmap,balls,numbers)
            view.also {
                session.budget.finished(AnalysisTrace.now()-received,it.showing)
                it.series = session.series
                trace?.result = if (it.local) "LOCAL" else "READY"
            }
        }
    }

    /** 主线程发布。没有新帧时也要按单调时钟撤画，不能依赖下一次相机回调。 */
    fun publish(next: TrackingPreview?): TrackingPreview? {
        if (next != null && next.epoch !== run) return null
        main.removeCallbacks(expire)
        val now = SystemClock.elapsedRealtimeNanos()
        withdraw("replaced")
        preview = next?.takeIf { it.visible(now) }
        val current = preview ?: return null
        main.postDelayed(expire,((current.deadlineNs-now)/1_000_000L).coerceAtLeast(1))
        return current
    }

    private class Session(val table: TableSpec, val lens: TrackingLens, settings: ScanTrials) : SensorEventListener {
        val budget = TrackingBudget()
        var clockConsistent = lens.realtime
        private val motion = CameraMotion()
        private val worker = CoroutineScope(SupervisorJob()+Dispatchers.Default)
        private val options = settings.numbers()
        private var numbers = NumberSampler(options,worker)
        private val follow = settings.enabled(ScanTrial.LOCAL)
        private val refine = settings.enabled(ScanTrial.DISTANCES)
        private var balls = ScanContinuity(table,applyRelations=refine)
        private var baseline = LiveBallTracker(table)
        var series = Any()
            private set
        private var tracker = LiveTableTracker(table)
        private var crop: FrameCrop? = null
        private var analysisWidth = 0
        private var analysisHeight = 0
        private fun samePixels(frame: TrackingPixels) = frame.crop == crop &&
            frame.info.widthPx == analysisWidth && frame.info.heightPx == analysisHeight
        fun close() = worker.cancel()
        fun rejectsAlignment() = follow && !balls.alignmentAccepted
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        override fun onSensorChanged(event: SensorEvent) {
            val (x,y,z) = event.values
            if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return
            val vector = Vec3(x.toDouble(),y.toDouble(),z.toDouble())
            when (event.sensor.type) {
                Sensor.TYPE_GYROSCOPE -> motion.gyroscope(event.timestamp,vector)
                Sensor.TYPE_GRAVITY -> motion.gravity(event.timestamp,vector)
            }
        }

        fun windows(image: ColorInput, frame: TrackingPixels) =
            if (samePixels(frame)) numbers.prepare(image,frame) else emptyMap()

        fun analyze(
            frame: TrackingPixels, k: CameraIntrinsics?, patches: Map<Long,TrackingPixels>,
            trace: AnalysisTrace?,
        ): Triple<AlignmentResult,LiveBallFrame?,NumberSnapshot?> {
            if (!samePixels(frame)) {
                tracker = LiveTableTracker(table)
                balls = ScanContinuity(table,applyRelations=refine)
                baseline = LiveBallTracker(table)
                numbers = NumberSampler(options,worker)
                series = Any()
                crop = frame.crop
                analysisWidth = frame.info.widthPx
                analysisHeight = frame.info.heightPx
            }
            val rotation = lens.degrees(frame.crop)
            val result = tracker.observe(frame.photo,k,motion.takeIf { clockConsistent && rotation != null },
                rotation ?: 0,lens.nominal)
            trace?.tableNs = AnalysisTrace.now()
            trace?.measured = result.state.name
            // 本帧只做局部复核，整桌重检由独立任务处理。没有待处理图像队列。
            val submit: (() -> Unit) -> Unit = { read -> worker.launch { read() } }
            val updated = if (follow) balls.update(frame.photo,result,
                motion.takeIf { clockConsistent && rotation != null },rotation ?: 0,submit)
            else baseline.update(frame.photo,result.alignment,submit)
            trace?.followNs = AnalysisTrace.now()
            val snapshot = runCatching { numbers.observe(frame,updated,result.state,patches) }.getOrNull()
            return Triple(result,updated,snapshot)
        }
    }
}
