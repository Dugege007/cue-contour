package io.github.dugege007.cuecontour.capture

import android.content.Context
import android.graphics.Bitmap
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.camera.core.ImageProxy
import androidx.compose.runtime.*
import io.github.dugege007.cuecontour.core.*
import kotlinx.coroutines.*

internal class TrackedShot(
    val corners: List<ImagePoint>, val alignment: TableAlignment, val balls: LiveBallFrame?,
)

/** 只有确认同源、同帧、同裁剪的结果才能随本次快门进入球位核对。 */
internal class TrackingPreview(
    val epoch: Any, val deadlineNs: Long, val crop: FrameCrop,
    val state: AlignmentState, val alignment: TableAlignment?, val bitmap: Bitmap?,
    balls: LiveBallFrame? = null,
) {
    val balls = balls?.takeIf { it.info == alignment?.camera?.info }
    fun visible(now: Long) = now in deadlineNs-LIFETIME_NS..deadlineNs
    val canFreeze get() = alignment?.bedCorners?.size == 4 && balls?.moved != true

    fun freeze(frame: FrozenFrame): TrackedShot? {
        val lock = alignment ?: return null
        val info = lock.camera.info
        if (frame.origin != Origin.STILL || frame.crop != crop || frame.info.timestampNs != info.timestampNs ||
            frame.info.widthPx != crop.uprightWidth || frame.info.heightPx != crop.uprightHeight || !canFreeze) return null
        val corners = lock.bedCorners.map {
            ImagePoint(it.xPx*frame.info.widthPx/info.widthPx,it.yPx*frame.info.heightPx/info.heightPx)
        }
        return TrackedShot(corners,lock,balls)
    }

    companion object { const val LIFETIME_NS = 250_000_000L }
}

/** 沿用唯一的 CameraX 分析器。会话替换、暂停或旋转后，即使后台计算稍后才完成也不能再画。 */
internal class TrackingFeed(context: Context) {
    private val manager = context.getSystemService(SensorManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var table: TableSpec? = null
    private var lens: TrackingLens? = null
    @Volatile private var run: Session? = null
    var preview by mutableStateOf<TrackingPreview?>(null)
        private set
    private val expire = Runnable { preview = null }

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
        preview = null
        val old = run
        run = null
        if (old != null) {
            manager?.unregisterListener(old)
            old.close()
        }
        val spec = table ?: return
        val optics = lens ?: return
        val session = Session(spec,optics)
        if (optics.realtime && optics.orientation != null && manager != null) {
            for (type in listOf(Sensor.TYPE_GYROSCOPE,Sensor.TYPE_GRAVITY)) {
                val sensor = manager.getDefaultSensor(type) ?: continue
                // 缺传感器、拒绝注册或丢样时仍可使用视觉观测。
                try {
                    manager.registerListener(session,sensor,SensorManager.SENSOR_DELAY_GAME)
                } catch (_: SecurityException) {
                    manager.unregisterListener(session)
                    break
                }
            }
        }
        run = session
    }

    /** 分析线程持有的都是自有像素。此函数返回后先归还相机缓冲，再执行返回的计算。 */
    fun prepare(image: ImageProxy): (() -> TrackingPreview?)? {
        val session = run ?: return null
        val received = SystemClock.elapsedRealtimeNanos()
        val time = image.imageInfo.timestamp
        val start = if (session.lens.realtime) time else received
        val deadline = start+TrackingPreview.LIFETIME_NS
        val copy = if (start in 0..received && received <= deadline) {
            try { TrackingPixels.copy(image) } catch (_: RuntimeException) { null }
        } else null
        val k = copy?.let { session.lens.map(image.imageInfo.sensorToBufferTransformMatrix,it.crop,it.info) }
        return calculate@{
            if (run !== session || copy == null || SystemClock.elapsedRealtimeNanos() > deadline) return@calculate null
            val (reading,balls) = session.analyze(copy,k)
            if (run !== session || SystemClock.elapsedRealtimeNanos() > deadline) return@calculate null
            val bitmap = if (reading.alignment == null) null else
                Bitmap.createBitmap(copy.argb,copy.info.widthPx,copy.info.heightPx,Bitmap.Config.ARGB_8888)
            TrackingPreview(session,deadline,copy.crop,reading.state,reading.alignment,bitmap,balls)
        }
    }

    /** 主线程发布。没有新帧时也要按单调时钟撤画，不能依赖下一次相机回调。 */
    fun publish(next: TrackingPreview?): TrackingPreview? {
        if (next != null && next.epoch !== run) return null
        main.removeCallbacks(expire)
        val now = SystemClock.elapsedRealtimeNanos()
        preview = next?.takeIf { it.visible(now) }
        val current = preview ?: return null
        main.postDelayed(expire,((current.deadlineNs-now)/1_000_000L).coerceAtLeast(1))
        return current
    }

    private class Session(val table: TableSpec, val lens: TrackingLens) : SensorEventListener {
        private val motion = CameraMotion()
        private val worker = CoroutineScope(SupervisorJob()+Dispatchers.Default)
        private val balls = LiveBallTracker(table)
        private var tracker = LiveTableTracker(table)
        private var crop: FrameCrop? = null
        fun close() = worker.cancel()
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

        fun analyze(frame: TrackingPixels, k: CameraIntrinsics?): Pair<AlignmentResult,LiveBallFrame?> {
            if (frame.crop != crop) {
                tracker = LiveTableTracker(table)
                crop = frame.crop
            }
            val rotation = lens.degrees(frame.crop)
            val result = tracker.observe(frame.photo,k,motion.takeIf { lens.realtime && rotation != null },
                rotation ?: 0,lens.nominal)
            // 本帧只做局部复核，整桌重检由独立任务处理。没有待处理图像队列。
            val updated = balls.update(frame.photo,result.alignment) { read -> worker.launch { read() } }
            return result to updated
        }
    }
}
