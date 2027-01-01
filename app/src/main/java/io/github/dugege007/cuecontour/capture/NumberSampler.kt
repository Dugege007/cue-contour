package io.github.dugege007.cuecontour.capture

import androidx.camera.core.ImageProxy
import io.github.dugege007.cuecontour.core.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.*

/** 只有上一帧用来预留窗口。实际球心、颜色、笔画与身份必须来自这次曝光。 */
internal class NumberSampler(private val settings: NumberOptions, private val worker: CoroutineScope) {
    private val book = NumberBook(settings)
    private val attempted = mutableMapOf<Long,Long>()
    private var previous: LiveBallFrame? = null
    private var nextNs = 0L
    private class Pending(val generation: Long) {
        @Volatile var completed: List<NumberEvidence>? = null
    }
    private var pending: Pending? = null
    private val light = TableLight()

    fun prepare(image: ImageProxy, frame: TrackingPixels): Map<Long,TrackingPixels> {
        if (!settings.active || pending != null || frame.info.timestampNs < nextNs) return emptyMap()
        val last = previous ?: return emptyMap()
        if (last.moved || frame.info.timestampNs-last.info.timestampNs !in 1..250_000_000L ||
            frame.info.widthPx != last.info.widthPx || frame.info.heightPx != last.info.heightPx) return emptyMap()
        val windows = last.visible.filter { it.track != null }.sortedWith(
            compareBy<LiveBall> { attempted[it.track!!.key] ?: 0L }.thenByDescending { it.radiusPx })
            .mapNotNull { dot -> window(frame,dot)?.let { dot.track!!.key to it } }.take(5)
        if (windows.isEmpty()) return emptyMap()
        val data = TrackingPixels.windows(image,windows.map { it.second })
        return windows.mapIndexed { i,(key,_) -> key to data[i] }.toMap()
    }

    fun observe(
        photo: TrackingPixels, frame: LiveBallFrame?, state: AlignmentState,
        areas: Map<Long,TrackingPixels>,
    ): NumberSnapshot? {
        if (!settings.active) return null
        val time = photo.info.timestampNs
        val prior = previous
        previous = frame
        if (frame?.moved == true || frame != null && frame.info != photo.info ||
            state == AlignmentState.MULTIPLE || state == AlignmentState.TOO_FAST ||
            state == AlignmentState.INCONSISTENT ||
            prior != null && time-prior.info.timestampNs !in 1..250_000_000L) {
            book.reset()
            previous = null
            attempted.clear()
            return null
        }
        val rows = frame?.visible.orEmpty().mapNotNull { dot -> dot.track?.let { it.key to dot } }.toMap()
        val submitted = pending
        val packet = submitted?.completed
        if (packet != null) pending = null
        val tint = if (rows.isEmpty()) null else light.measure(photo.photo)
        val now = book.update(time,rows.mapValues { it.value.evidence.ball.kind },
            packet.orEmpty(),tint,submitted?.generation ?: book.version)
        if (rows.isEmpty() || frame == null) return null
        attempted.keys.retainAll(rows.keys)
        if (pending == null && time >= nextNs && areas.isNotEmpty()) {
            val chosen = areas.filterKeys { rows.containsKey(it) && prior?.visible?.any { d -> d.track?.key == it } == true }
            if (chosen.isNotEmpty()) {
                val task = Pending(book.version)
                pending = task
                nextNs = time+170_000_000L
                chosen.keys.forEach { attempted[it] = time }
                worker.launch {
                    task.completed = try {
                        chosen.mapNotNull { (key,patch) ->
                            sample(photo,rows.getValue(key),patch,settings)
                        }
                    } catch (_: RuntimeException) {
                        // 读号失败不影响当前球缘和无号扫描。
                        emptyList()
                    }
                }
            }
        }
        return now
    }

    companion object {
        private fun full(frame: TrackingPixels, dot: LiveBall): ImagePoint = ImagePoint(
            dot.image.xPx*frame.crop.uprightWidth/frame.info.widthPx,
            dot.image.yPx*frame.crop.uprightHeight/frame.info.heightPx)

        fun window(frame: TrackingPixels, dot: LiveBall): FrameCrop? {
            val root = frame.crop
            val p = root.raw(full(frame,dot))
            val r = dot.radiusPx*root.uprightWidth/frame.info.widthPx
            if (r !in 6.0..102.0) return null
            val half = ceil(r*2.45+10).toInt().coerceAtMost(112)
            val left = max(root.left,p.xPx.toInt()-half)
            val top = max(root.top,p.yPx.toInt()-half)
            val right = min(root.left+root.width,p.xPx.toInt()+half)
            val bottom = min(root.top+root.height,p.yPx.toInt()+half)
            if (min(right-left,bottom-top) < 2*r) return null
            return FrameCrop(left,top,right-left,bottom-top,root.clockwise)
        }

        fun sample(frame: TrackingPixels, dot: LiveBall, patch: TrackingPixels, options: NumberOptions): NumberEvidence? {
            val track = dot.track ?: return null
            if (patch.info.timestampNs != frame.info.timestampNs || track.observedNs != frame.info.timestampNs ||
                patch.crop.clockwise != frame.crop.clockwise || track.quality < .43 ||
                patch.info.widthPx != patch.crop.uprightWidth || patch.info.heightPx != patch.crop.uprightHeight) return null
            val p = patch.crop.rotate(frame.crop.raw(full(frame,dot)))
            val r = dot.radiusPx*frame.crop.uprightWidth/frame.info.widthPx
            if (p.xPx < r || p.yPx < r || p.xPx+r > patch.info.widthPx || p.yPx+r > patch.info.heightPx) return null
            val surface = if (options.colors) BallSurface.measure(patch.photo,p,r) else null
            val glyph = if (options.digits && dot.evidence.ball.kind != BallKind.CUE)
                BallDigits.read(patch.photo,p,r) else null
            return NumberEvidence(track.key,frame.info.timestampNs,r,track.direction,surface,glyph,track.quality)
        }
    }
}

/** 只用多点的低饱和中性亮部检测大的灯光变化。证据稀少时不更新、不校正图像。 */
private class TableLight {
    private var redBlue: Double? = null
    private var segment = 0
    private var count = 0

    fun measure(photo: TablePhoto): Int {
        val samples = mutableListOf<Int>()
        val step = max(4,max(photo.info.widthPx,photo.info.heightPx)/64)
        for (j in step until photo.info.heightPx-step step step) for (i in step until photo.info.widthPx-step step step) {
            val pixel = photo.pixel(i,j)
            val a = pixel shr 16 and 255
            val b = pixel shr 8 and 255
            val c = pixel and 255
            val high = maxOf(a,b,c)
            val low = minOf(a,b,c)
            if (low >= 144 && high < 246 && high-low <= 60) samples += a-c
        }
        if (samples.size >= 16) {
            val next = samples.sorted()[samples.size/2].toDouble()
            val old = redBlue
            if (old == null) redBlue = next
            else if (abs(next-old) > 25.0) {
                if (++count >= 2) { segment++; redBlue = next; count = 0 }
            } else { count = 0; redBlue = .93*old+.07*next }
        }
        return segment
    }
}
