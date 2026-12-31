package io.github.dugege007.cuecontour.capture

import android.os.SystemClock
import io.github.dugege007.cuecontour.core.FrameClarity
import io.github.dugege007.cuecontour.core.FrameCrop
import io.github.dugege007.cuecontour.core.FrameInfo

/** 每次按下快门独立取样，不缓存之前的预览。分析线程只申请一帧，主线程接收后再允许下一帧。 */
internal class CaptureRequest(
    val stream: PreviewStream?, val ticket: Long, val choose: Boolean,
    private val startNs: Long = SystemClock.elapsedRealtimeNanos(),
    val withTracking: Boolean = false,
) {
    private var closing = false
    private var pending = false
    private var examined = 0
    private var eligible = 0
    private var firstFrameNs = 0L
    private var prior: FrameInfo? = null
    private var crop: FrameCrop? = null
    private var best: FrozenFrame? = null
    private var score = .0
    private var failure: String? = null

    @Synchronized
    fun claim(nowNs: Long = SystemClock.elapsedRealtimeNanos()): Boolean {
        if (pending || closing || choose && nowNs - startNs !in 0L until WINDOW_NS) return false
        pending = true
        return true
    }

    /** 取样到时停止申请。已经提交给分析线程的最后一帧仍须检查是否多桌。 */
    @Synchronized
    fun endWindow(): Boolean {
        closing = true
        return !pending
    }

    @Synchronized
    fun cancel() {
        closing = true
        pending = false
        best = null
    }

    /** 只处理显式连拍。角度变换、时间倒退或出现邻桌时整次作废。 */
    @Synchronized
    fun offer(frame: FrozenFrame?, clarity: FrameClarity?): Boolean {
        check(choose)
        if (!pending) return false
        pending = false
        examined++
        val last = prior
        // 设备时钟和相机时钟的起点可能不同，只检查各自的跨度。
        if (last == null && frame != null) firstFrameNs = frame.info.timestampNs
        when {
            frame == null || frame.origin != Origin.STILL || clarity == null ->
                failure = "未能读取补拍画面，请重新拍摄。"
            last != null && (frame.info.timestampNs <= last.timestampNs ||
                frame.info.timestampNs - firstFrameNs !in 1L until WINDOW_NS ||
                frame.info.widthPx != last.widthPx || frame.info.heightPx != last.heightPx ||
                frame.crop != crop) -> failure = "画面时序或取景方向有变化，请保持手机稳定后重试。"
            clarity == FrameClarity.Rejected.MULTIPLE -> failure = "补拍中发现多张桌，请只拍原来这张桌。"
            clarity is FrameClarity.Measured -> {
                eligible++
                if (best == null || clarity.score > score + FrameClarity.TIE) {
                    score = clarity.score
                    best = frame
                }
            }
        }
        prior = frame?.info
        crop = frame?.crop
        closing = closing || failure != null || examined >= LIMIT
        return closing
    }

    fun result(): FrozenFrame? {
        if (!closing || pending || failure != null) return null
        val chosen = best ?: return null
        return FrozenFrame(chosen.bitmap, chosen.info, chosen.origin, chosen.crop, Selection(examined, eligible))
    }

    fun reason() = failure ?: if (examined == 0) "相机没有返回可用画面，请重试。"
        else "补拍未找到可比较的边缘，请在光线充足处拍全四角，或改用单拍。"

    data class Selection(val examined: Int, val eligible: Int)

    companion object {
        const val LIMIT = 3
        const val WINDOW_MS = 1_200L
        private const val WINDOW_NS = WINDOW_MS * 1_000_000L
    }
}
