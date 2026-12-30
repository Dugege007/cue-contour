package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** 从正前方向右旋转为正。上下界均以弧度计，边界相切不代表可靠进球。 */
data class AngleBand(val from: Double, val to: Double) {
    init { require(from.isFinite() && to.isFinite() && from < to) }
    val width get() = to - from
    val middle get() = (from + to) / 2
    operator fun contains(angle: Double) = angle in from..to
}

internal const val EPS = 1e-9
internal fun Vec.ray(angle: Double) = this * cos(angle) + right * sin(angle)

/**
 * 以 v 表示袋内深度。对两侧分别求满足
 * side * (x + slope * (v-y)) < halfSpan(v) 的最紧上界。
 * 每段弧的边界事件只有端点或切点。直库段只需验端点。
 */
fun PocketModel.directWindow(target: TablePoint): AngleBand? {
    val (x, y) = local(target)
    if (y >= gate || (y >= startDepth && abs(x) >= halfSpan(y) - EPS)) return null
    if (corner && y < startDepth && abs(x) > halfSpan(y) + EPS) return null

    fun slopeLimit(side: Int): Double {
        val u = side * x
        var limit = (halfExit - u) / (gate - y)
        fun consider(point: Vec) {
            if (point.y > y + EPS) limit = min(limit, (point.x - u) / (point.y - y))
        }
        fun tighten(arc: Arc) {
            val radius = arc.radius + ballRadius
            if (arc.at(arc.end, ballRadius).y <= y) return
            val lo = max(arc.start, asin(((y - arc.c) / radius).coerceIn(-1.0, 1.0)))
            val hi = arc.end
            consider(arc.at(lo, ballRadius))
            consider(arc.at(hi, ballRadius))
            fun normal(phi: Double) = radius + (u - arc.h) * cos(phi) + (arc.c - y) * sin(phi)
            // 法线垂直于入射线。凸弧上导数的符号在射线前方至多翻转一次。
            if (normal(lo) >= 0 || normal(hi) <= 0) return
            var a = lo
            var b = hi
            repeat(48) {
                val mid = (a + b) / 2
                if (normal(mid) < 0.0) a = mid else b = mid
            }
            consider(arc.at((a + b) / 2, ballRadius))
        }
        tighten(nose)
        tighten(lining)
        return limit
    }

    val left = atan(-slopeLimit(-1))
    val right = atan(slopeLimit(1))
    return if (right - left > EPS) AngleBand(left, right) else null
}

fun PocketModel.dropPoint(target: TablePoint, angle: Double): TablePoint {
    val local = local(target)
    require(local.y < gate && abs(angle) < PI / 2)
    return world(local.x + (gate - local.y) * tan(angle), gate)
}

/** 球路段的最小间距。只看有限段，排除起点背后与终点以外的障碍。 */
internal fun distanceToLeg(start: TablePoint, end: TablePoint, point: TablePoint): Double {
    val v = end - start
    val w = point - start
    val len2 = v.dot(v)
    if (len2 < EPS * EPS) return w.length
    val t = (w.dot(v) / len2).coerceIn(0.0, 1.0)
    return hypot(w.x - v.x * t, w.y - v.y * t)
}
