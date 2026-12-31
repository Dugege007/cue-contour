package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** 相撞瞬间的假设。ROLL 画的是重新转为纯滚动后的方向，省略过渡弧。 */
enum class CueMotion { STUN, ROLL }

enum class TravelEnd { LENGTH, STOP, BALL, JAW, POCKET, RAIL }

/** 从同样式来程起始不透明度的一半淡至零。按总里程计，转折点不重置。 */
fun travelOpacity(fraction: Double, ribbon: Boolean = true): Double {
    val alpha = ribbonAlpha(fraction)
    return if (ribbon) alpha * .5 else .5 * alpha / ribbonAlpha(0.0)
}

data class CueLeg(val start: TablePoint, val end: TablePoint, val beforeMm: Double) {
    val lengthMm = start.distanceTo(end)
}

/** budgetMm 仅控制示意线长度。风险可来自末段的直线延长，不预测实际停球位置。 */
class CueTravel internal constructor(
    val motion: CueMotion,
    val separationDeg: Double?,
    val budgetMm: Double,
    val legs: List<CueLeg>,
    val end: TravelEnd,
    val scratch: PocketId? = null,
) {
    val beyond get() = scratch != null && end == TravelEnd.LENGTH
}

fun CueAim.travel(layout: ConfirmedLayout, motion: CueMotion): CueTravel? {
    val geometry = TableProfiles.forTable(layout.table)?.geometry ?: return null
    val diameter = layout.table.ballDiameterMm
    val radius = diameter / 2
    if (layout.balls.singleOrNull { it.kind == BallKind.CUE }?.center != cue ||
        layout.balls.none { it.kind != BallKind.CUE && it.center == target } ||
        abs(ghost.distanceTo(target) - diameter) > EPS ||
        ghost.xMm !in radius..(layout.table.widthMm-radius) ||
        ghost.yMm !in radius..(layout.table.heightMm-radius)) return null

    val incoming = (ghost - cue).unit
    val normal = (target - ghost).unit
    val transfer = normal * incoming.dot(normal)
    val tangent = incoming - transfer
    val departing = when (motion) {
        CueMotion.STUN -> tangent
        CueMotion.ROLL -> tangent + transfer * (2.0 / 7)
    }
    val budget = cue.distanceTo(ghost) / 2
    val others = layout.balls.filter { it.kind != BallKind.CUE && it.center != target }
    if (others.any { it.center.distanceTo(ghost) < diameter - EPS }) return null
    if (departing.length <= EPS) return CueTravel(motion, null, budget, emptyList(), TravelEnd.STOP)
    val angle = atan2(abs(departing.cross(normal)), departing.dot(normal)) * 180 / PI
    val legs = mutableListOf<CueLeg>()
    var start = ghost
    var heading = departing.unit
    var used = 0.0
    // 每次碰库只消耗已走的长度。异常零长来回或非闭合轮廓不继续外推。
    repeat(6) {
        val hit = geometry.firstContact(start, heading, others) ?: return null
        val remaining = budget - used
        val length = min(hit.distance, remaining)
        val point = start + heading * length
        if (length > EPS) legs += CueLeg(start, point, used)
        used += length
        if (hit.distance > remaining + EPS) {
            return CueTravel(motion, angle, budget, legs, TravelEnd.LENGTH, hit.risk)
        }
        val wall = hit.inward
        if (wall == null || budget - used <= EPS) {
            return CueTravel(motion, angle, budget, legs, hit.end, hit.risk)
        }
        start = point
        heading = heading - wall * (2 * heading.dot(wall))
    }
    return CueTravel(motion, angle, budget, legs, TravelEnd.RAIL)
}

private data class TravelHit(
    val distance: Double, val end: TravelEnd, val inward: Vec? = null, val risk: PocketId? = null,
)

/** 比较同一条球心射线上最早的事件。直库是有限线段，袋口的两段肩弧各自偏置一次。 */
private fun TableGeometry.firstContact(start: TablePoint, d: Vec, others: List<Ball>): TravelHit? {
    var nearest: TravelHit? = null
    fun consider(hit: TravelHit) {
        if (hit.distance >= -EPS && hit.distance < (nearest?.distance ?: Double.POSITIVE_INFINITY) - EPS) {
            nearest = if (hit.distance < 0) hit.copy(distance = 0.0) else hit
        }
    }
    val r = sectionHeightMm
    for (ball in others) {
        val delta = ball.center - start
        val cross = delta.cross(d)
        val disc = 4 * r * r - cross * cross
        if (disc > EPS && delta.dot(d) > EPS) consider(TravelHit(delta.dot(d) - sqrt(disc), TravelEnd.BALL))
    }
    for (wall in cushions) {
        val edge = wall.b - wall.a
        val along = edge.unit
        val inward = along.right
        val speed = -d.dot(inward)
        if (speed <= EPS) continue
        val distance = ((start - wall.a).dot(inward) - r) / speed
        val at = (start - wall.a).dot(along) + distance * d.dot(along)
        if (at in -EPS..edge.length + EPS) consider(TravelHit(distance, TravelEnd.RAIL, inward))
    }
    for (pocket in pockets.values) with(pocket) {
        val p = local(start)
        val u = Vec(d.dot(right), d.dot(forward))
        for (side in listOf(-1, 1)) for (arc in listOf(nose, lining)) {
            val center = Vec(side * arc.h, arc.c)
            val v = center - p
            val off = v.cross(u)
            val radius = arc.radius + r
            val disc = radius * radius - off * off
            if (disc <= EPS) continue
            val distance = v.dot(u) - sqrt(disc)
            if (distance < -EPS) continue
            val outward = u * distance - v
            val phi = atan2(outward.y, -side * outward.x)
            if (phi !in arc.start - EPS..arc.end + EPS) continue
            // 单擦肩可能落袋时也示警，但不把未校准的弧面反弹画成确定折线。
            val risk = if (u.y > EPS && singleShoulder(start, atan2(u.x, u.y)) != null) id else null
            consider(TravelHit(distance, TravelEnd.JAW, risk = risk))
        }
        if (u.y > EPS) {
            val distance = (gate - p.y) / u.y
            if (abs(p.x + distance * u.x) <= halfExit + EPS) {
                consider(TravelHit(distance, TravelEnd.POCKET, risk = id))
            }
        }
    }
    return nearest
}
