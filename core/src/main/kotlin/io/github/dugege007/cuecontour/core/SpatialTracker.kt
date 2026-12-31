package io.github.dugege007.cuecontour.core

import kotlin.math.*

data class StanceSample(
    val timestampNs: Long, val tracking: Boolean, val inView: Boolean,
    val behindMm: Double?, val lateralMm: Double?, val angleDeg: Double?,
) {
    // 只吸收浮点计算恰好在边界上的舍入差。稳定时长另由显示层处理。
    val eligible get() = tracking && inView && angleDeg != null && abs(angleDeg) <= 15.0 + 1e-9
}

/** 仅在绑定的显示帧有效。显示、触摸和延时回调均按调用时刻复核。 */
class TrackedFrame internal constructor(
    val key: ScanKey, val table: TableSpec, val camera: PoseCamera, val preview: PreviewTransform,
    private val mask: TableMask, internal val predecessorNs: Long? = null,
    private val checkTime: (Long) -> Boolean,
) {
    val stampNs get() = camera.info.timestampNs
    fun valid(nowNs: Long) = checkTime(nowNs)

    internal fun owns(pixel: ImagePoint) = mask.contains(pixel)

    internal fun owns(x: Int, y: Int) = mask.contains(x,y)

    internal fun screen(p: ModelPoint): ImagePoint? {
        val raw = camera.project(p) ?: return null
        if (!mask.contains(raw)) return null
        return preview.screen(raw)
    }

    fun project(p: ModelPoint, nowNs: Long): ImagePoint? = if (valid(nowNs)) screen(p) else null

    fun ray(at: ImagePoint, nowNs: Long): CameraRay? {
        if (!valid(nowNs)) return null
        val raw = preview.raw(at) ?: return null
        return if (mask.contains(raw)) camera.ray(raw) else null
    }

    fun stance(aim: CueAim, nowNs: Long): StanceSample {
        if (!valid(nowNs)) return StanceSample(stampNs, false, false, null, null, null)
        val u = (aim.ghost - aim.cue).unit
        val delta = TablePoint(camera.eye.x, camera.eye.y) - aim.cue
        val b = -delta.dot(u)
        val s = delta.dot(u.right)
        val alpha = if (b > 0) atan2(s, b) * 180 / PI else null
        val f = camera.forward
        val viewing = f.z < 0 && hypot(f.x, f.y) > 1e-8 &&
            screen(aim.cue.atHeight(table.ballDiameterMm / 2)) != null
        return StanceSample(stampNs, true, viewing, b, s, alpha)
    }
}

/**
 * 每个已定向的静止球局单独持有。只接受同一近桌当前票、同一时基且有留出点的本帧解。
 * 相机更换或球动后销毁这一局。短时丢测则重新累计，不能沿用旧投影。
 */
class SpatialTracker(
    private val key: ScanKey, private val table: TableSpec, private val nearest: NearestTable,
    private val lifetimeNs: Long, private val stableFrames: Int = 2,
    private val activeSource: () -> Boolean = { true },
) {
    init { require(stableFrames >= 2 && lifetimeNs > 0) }

    private var latest = -1L
    private var count = 0
    private var generation = 0L
    private var current: TrackedFrame? = null
    private var stopped = false

    fun pause() {
        generation++
        current = null
        count = 0
    }

    fun close() {
        pause()
        stopped = true
    }

    fun active(nowNs: Long): TrackedFrame? = current?.takeIf { it.valid(nowNs) }

    /** 仅限命中当帧。以存档几何重新核验相邻量测，前帧只计稳定，不对外产生可绘制的帧。 */
    fun beginReturn(
        match: RevisitResult, ticket: TableDecision.Selected, fit: PoseFit?, preview: PreviewTransform,
        nowNs: Long, fitter: PoseFitter,
    ): TrackedFrame? {
        if (latest >= 0 || stopped || match.status != RevisitStatus.DISTINCT || match.key != key ||
            match.marker !== ticket.marker || ticket.epoch != key.targetEpoch || !nearest.accepts(ticket,nowNs)) return null
        val memory = match.distinct ?: return null
        val order = match.direction ?: return null
        val saved = memory.shape.calibrationSpec(memory.revision) ?: return null
        if (order.mirrored || table.revision != saved.revision || table.widthMm != saved.widthMm ||
            table.heightMm != saved.heightMm || table.pockets != saved.pockets) return null
        if (generation == 0L && fit != null && match.adjacent?.verify(
            table,fit.camera,order,nowNs,lifetimeNs,nearest,fitter,
        ) == true) count = 1
        return observe(key,ticket,fit,preview,nowNs,oriented = true)
    }

    fun observe(
        context: ScanKey, ticket: TableDecision.Selected, fit: PoseFit?, preview: PreviewTransform,
        nowNs: Long, oriented: Boolean, ballMoved: Boolean = false,
    ): TrackedFrame? {
        if (stopped || context != key || ticket.epoch != key.targetEpoch || !nearest.accepts(ticket, nowNs)) {
            return null
        }
        val info = ticket.mask.info
        val stamp = info.timestampNs
        if (ballMoved || !activeSource()) {
            close()
            return null
        }
        if (stamp <= latest) return null
        if (latest >= 0 && stamp - latest > lifetimeNs) pause()
        latest = stamp
        // 丢测后首次恢复没有前驱。即使业务层漏掉一次空回调，也不能跨缺口累计球心复见。
        val predecessor = current?.stampNs ?: -1L
        current = null
        val version = ++generation
        if (fit == null || !oriented || !table.sameGeometry(fit.table) || fit.camera.info != info ||
            info != preview.info || nowNs - stamp !in 0..lifetimeNs) {
            pause()
            return null
        }
        if (count < stableFrames) count++
        if (count < stableFrames) return null
        val frame = TrackedFrame(key, table, fit.camera, preview, ticket.mask, predecessor) { now ->
            when {
                version != generation -> false
                !activeSource() -> {
                    close()
                    false
                }
                now < stamp || now - stamp > lifetimeNs -> {
                    pause()
                    false
                }
                // 下一张有效近桌票已到、同帧位姿还未到时只撤画，不能打断连续采样。
                else -> nearest.accepts(ticket, now)
            }
        }
        current = frame
        return frame
    }
}
