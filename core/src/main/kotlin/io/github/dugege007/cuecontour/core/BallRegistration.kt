package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** 由同源观测给出的本局 ID 和去畸变图像中的球心。不接受上一帧的屏幕坐标。 */
class BallWitness(
    val key: ScanKey, val info: FrameInfo, centers: Map<String,ImagePoint>, val moved: Boolean = false,
) {
    val centers = centers.toMap()
}

private fun CameraRay.front(balls: List<Ball>, radius: Double): Ball? {
    var closest: Ball? = null
    var depth = Double.POSITIVE_INFINITY
    for (ball in balls) {
        val d = sphere(ball.center.atHeight(radius),radius) ?: continue
        if (d < depth) {
            closest = ball
            depth = d
        }
    }
    return closest
}

/** 与单个静止球局绑定。跟踪丢失可以重新积累，球动或冲突则需要重新确认整个球局。 */
class BallRegistration(val key: ScanKey, val layout: ConfirmedLayout, private val tolerancePx: Double) {
    init { require(tolerancePx > 0 && tolerancePx.isFinite()) }
    private val balls = layout.balls.associateBy { it.id }
    private val r = layout.table.ballDiameterMm/2
    private var known = emptySet<String>()
    private var stamp = -1L
    private var latest: RegisteredBalls? = null
    var stopped = false
        private set

    fun pause() {
        known = emptySet()
        latest = null
    }

    fun stop() {
        pause()
        stopped = true
    }

    fun observe(frame: TrackedFrame, witness: BallWitness, nowNs: Long): RegisteredBalls? {
        val camera = frame.camera
        if (stopped || frame.key != key || witness.key != key || witness.info != camera.info ||
            !layout.table.sameGeometry(frame.table) || frame.stampNs <= stamp || !frame.valid(nowNs)) return null
        if (frame.predecessorNs != null && frame.predecessorNs != stamp) pause()
        stamp = frame.stampNs
        latest = null
        if (witness.moved || witness.centers.keys.any { it !in balls }) {
            stop()
            return null
        }
        val visible = mutableSetOf<String>()
        for ((id,pixel) in witness.centers) {
            if (!frame.owns(pixel)) continue
            val ball = balls.getValue(id)
            val projected = camera.project(ball.center.atHeight(r))
            if (projected == null || hypot(pixel.xPx-projected.xPx,pixel.yPx-projected.yPx) > tolerancePx) {
                stop()
                return null
            }
            // 量测中心和预测中心都应落在该球可见的表面。被其他实体挡住时不穿透点选。
            if (frame.owns(projected) && camera.ray(pixel).front(layout.balls,r) == ball &&
                camera.ray(projected).front(layout.balls,r) == ball) visible += id
        }
        val stable = visible.intersect(known)
        known = visible
        if (stable.isEmpty()) return null
        return RegisteredBalls(frame,layout,stable) { it === latest }.also { latest = it }
    }
}

sealed interface BallPick {
    data object None : BallPick
    data object Cue : BallPick
    data class Select(val group: BallGroup) : BallPick
    class Confirm internal constructor(val candidates: List<Ball>) : BallPick
}

fun BallKind.playingGroup() = when (this) {
    BallKind.SOLID -> BallGroup.SOLID
    BallKind.STRIPE -> BallGroup.STRIPE
    else -> null
}

class RegisteredBalls internal constructor(
    val frame: TrackedFrame, val layout: ConfirmedLayout, private val stable: Set<String>,
    private val active: (RegisteredBalls) -> Boolean,
) {
    internal val radius = layout.table.ballDiameterMm/2
    internal val cue = layout.balls.single { it.kind == BallKind.CUE }
    fun valid(nowNs: Long) = active(this) && frame.valid(nowNs)
    fun visible(ball: Ball, nowNs: Long) = ball.id in stable && ball in layout.balls && valid(nowNs) &&
        frame.screen(ball.center.atHeight(radius)) != null

    /** 直接命中时只取前表面。触控扩展只在空白处生效，碰到实球不能穿过它改选另一颗。 */
    fun pick(point: ImagePoint, reachPx: Double, nowNs: Long): BallPick {
        require(reachPx.isFinite() && reachPx >= 0)
        if (!valid(nowNs)) return BallPick.None
        val ray = frame.ray(point,nowNs) ?: return BallPick.None
        val first = ray.front(layout.balls,radius)
        if (first != null) {
            if (!visible(first,nowNs)) return BallPick.None
            if (first.kind == BallKind.CUE) return BallPick.Cue
            return first.kind.playingGroup()?.let(BallPick::Select) ?: BallPick.None
        }
        if (reachPx == .0) return BallPick.None
        val candidates = layout.balls.mapNotNull { ball ->
            if (!visible(ball,nowNs)) return@mapNotNull null
            val at = frame.screen(ball.center.atHeight(radius)) ?: return@mapNotNull null
            val distance = hypot(point.xPx-at.xPx,point.yPx-at.yPx)
            if (distance > reachPx) return@mapNotNull null
            // 扩大命中区时也不跨过掩膜中的遮挡或其它球。
            val steps = ceil(distance/min(.5,frame.preview.scale*.5)).toInt()
            if (steps > 4096) return@mapNotNull null
            for (i in 1..steps) {
                val t = i.toDouble()/steps
                val p = ImagePoint(point.xPx+(at.xPx-point.xPx)*t,point.yPx+(at.yPx-point.yPx)*t)
                val test = frame.ray(p,nowNs) ?: return@mapNotNull null
                val hit = test.front(layout.balls,radius)
                if (hit != null && hit != ball) return@mapNotNull null
            }
            ball to distance
        }.sortedBy { it.second }.map { it.first }
        val targets = candidates.filter { it.kind.playingGroup() != null }
        if (targets.isEmpty()) return BallPick.None
        if (candidates.size > 1) return BallPick.Confirm(candidates)
        return BallPick.Select(requireNotNull(targets.single().kind.playingGroup()))
    }

    /** 目标球表面 K 必须朝向相机，且射线最先遇到这颗球。 */
    internal fun surface(ball: Ball, p: ModelPoint, nowNs: Long): ImagePoint? {
        if (!visible(ball,nowNs)) return null
        val normal = p-ball.center.atHeight(radius)
        if (abs(normal.length-radius) > .01 || normal.dot(frame.camera.eye-p) <= .0) return null
        val pixel = frame.screen(p) ?: return null
        return pixel.takeIf { frame.ray(it,nowNs)?.front(layout.balls,radius) == ball }
    }
}
