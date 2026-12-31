package io.github.dugege007.cuecontour.core

import kotlin.math.hypot

/** 同一时间基准、同一尺度下，从光心到有限台布矩形的保守距离区间。 */
data class DistanceBand(val lowMm: Double, val highMm: Double) {
    init {
        require(lowMm >= 0 && highMm.isFinite() && lowMm <= highMm)
    }

    companion object {
        fun fromCamera(
            widthMm: Double, lengthMm: Double, camera: TablePoint, heightMm: Double, errorMm: Double,
        ): DistanceBand {
            require(widthMm.isFinite() && widthMm > 0 && lengthMm.isFinite() && lengthMm > 0)
            require(heightMm.isFinite() && errorMm.isFinite() && errorMm >= 0)
            val dx = camera.xMm - camera.xMm.coerceIn(0.0, widthMm)
            val dy = camera.yMm - camera.yMm.coerceIn(0.0, lengthMm)
            val distance = hypot(hypot(dx, dy), heightMm)
            return DistanceBand(maxOf(0.0, distance - errorMm), distance + errorMm)
        }
    }
}

/** 只传本帧的临时跟踪号，不能传档案命中、桌名或球。距离未知的疑似桌也须保留。 */
data class TableSight(
    val track: Long,
    val scale: String?,
    val distance: DistanceBand?,
    val reliable: Boolean,
    val region: TableMask,
    val visible: TableMask = region,
)

enum class PauseReason { MISSING, UNRELIABLE, SCALE, AMBIGUOUS, STABILIZING, STALE, OCCLUDED }
enum class Acquisition { FIRST, CONTINUING, RECOVERED, CHANGED }

sealed interface TableDecision {
    data class Paused(val reason: PauseReason) : TableDecision
    /** 每帧一张票，同一连续目标共享 epoch。禁止只用跟踪号判断旧回调。 */
    class Selected internal constructor(
        val track: Long,
        val epoch: Long,
        val acquisition: Acquisition,
        val mask: TableMask,
        internal val previous: Any?,
    ) : TableDecision {
        // 只保留相邻关系。不能沿票链持有历史掩膜，也不能用碰巧相同的时间戳代替上一票。
        internal val marker = Any()
    }
}

/**
 * 每个扫描会话独占，在同一串行调度器调用。失效回调在交出下一张票之前执行。
 * 时间与相机帧同源。没有新帧时由显示时钟调用 expire，提交副作用时再核对票。
 */
class NearestTable(
    private val stableFrames: Int,
    private val lifetimeNs: Long,
    private val marginMm: Double,
    private val onLost: (TableDecision.Selected) -> Unit = {},
) {
    init {
        require(stableFrames >= 2 && lifetimeNs > 0 && marginMm.isFinite() && marginMm >= 0)
    }

    /** 每个粗选实例各自编号。切换来源或量测坐标时，碰巧同号也不能续用旧票。 */
    internal class Source
    private data class Target(val source: Source, val scale: String, val track: Long)
    private val direct = Source()
    private var lastNs: Long? = null
    private var lastTarget: Target? = null
    private var pending: Target? = null
    private var streak = 0
    private var epoch = 0L
    private var active: TableDecision.Selected? = null

    fun pause() {
        val old = active
        active = null
        pending = null
        streak = 0
        if (old != null) onLost(old)
    }

    fun expire(nowNs: Long) {
        val last = lastNs ?: return
        if (nowNs < last || nowNs - last > lifetimeNs) pause()
    }

    fun accepts(ticket: TableDecision.Selected, nowNs: Long): Boolean {
        if (active !== ticket) return false
        expire(nowNs)
        return active === ticket
    }

    /** 只有当前可见像素可进入检测器、缓存和特征提取。禁止把全帧传给消费者再约定它自行裁剪。 */
    fun isolate(ticket: TableDecision.Selected, nowNs: Long, photo: TablePhoto): TablePhoto? =
        if (accepts(ticket, nowNs) && photo.info == ticket.mask.info) photo.masked(ticket.mask) else null

    internal fun timely(info: FrameInfo, nowNs: Long): Boolean =
        info.timestampNs in 0..nowNs && nowNs - info.timestampNs <= lifetimeNs

    fun observe(info: FrameInfo, sights: List<TableSight>, nowNs: Long): TableDecision =
        observe(info, sights, nowNs, direct)

    internal fun observe(info: FrameInfo, sights: List<TableSight>, nowNs: Long, source: Source): TableDecision {
        fun reject(reason: PauseReason): TableDecision.Paused {
            pause()
            return TableDecision.Paused(reason)
        }
        val stamp = info.timestampNs
        if (stamp < 0 || stamp > nowNs || stamp <= (lastNs ?: -1L)) return reject(PauseReason.STALE)
        expire(stamp)
        lastNs = stamp
        if (!timely(info, nowNs)) return reject(PauseReason.STALE)
        if (sights.isEmpty()) return reject(PauseReason.MISSING)
        if (sights.any { !it.reliable || it.region.info != info || it.visible.info != info || it.distance == null } ||
            sights.distinctBy { it.track }.size != sights.size) return reject(PauseReason.UNRELIABLE)
        val units = sights.first().scale
        if (units.isNullOrBlank() || sights.any { it.scale != units }) return reject(PauseReason.SCALE)
        val nearest = sights.minBy { it.distance!!.highMm }
        if (sights.any { it !== nearest && nearest.distance!!.highMm + marginMm >= it.distance!!.lowMm }) {
            return reject(PauseReason.AMBIGUOUS)
        }
        val target = Target(source, units, nearest.track)
        if (pending != target) {
            pause()
            pending = target
        }
        val owned = if (nearest.region === nearest.visible) nearest.region else nearest.region.intersect(nearest.visible)
        // 邻桌的不可见部分仍可能与目标重叠，不能把无回波理解成可透视。
        val visible = owned.excluding(sights.filter { it !== nearest }.map { it.region })
        if (visible.isEmpty) return reject(PauseReason.OCCLUDED)
        if (streak < stableFrames) streak++
        if (streak < stableFrames) return TableDecision.Paused(PauseReason.STABILIZING)
        val mode = when {
            active != null -> Acquisition.CONTINUING
            lastTarget == null -> Acquisition.FIRST
            lastTarget == target -> Acquisition.RECOVERED
            else -> Acquisition.CHANGED
        }
        if (active == null) epoch++
        lastTarget = target
        return TableDecision.Selected(nearest.track, epoch, mode, visible, active?.marker).also { active = it }
    }
}
