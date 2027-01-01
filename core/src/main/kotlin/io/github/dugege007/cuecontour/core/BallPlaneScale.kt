package io.github.dugege007.cuecontour.core

import kotlin.math.*

/**
 * 同一台面上等大球的中心共面。针孔投影的逆深度随像点线性变化，
 * 视场偏心修正后的短半径近似为 fR/Z。只用于拒绝拼接、缩小的轮廓，不写回球位。
 */
internal object BallPlaneScale {
    fun expected(target: BallOutline, group: List<BallOutline>): Double? {
        val peers = group.filter { it !== target && it.quality >= .36 }
        if (peers.size < 5) return null
        val cx = peers.sumOf { it.point.xPx }/peers.size
        val cy = peers.sumOf { it.point.yPx }/peers.size
        val radius = peers.sumOf { it.radius }/peers.size
        var xx = .0
        var yy = .0
        var xy = .0
        var rx = .0
        var ry = .0
        for (p in peers) {
            val x = p.point.xPx-cx
            val y = p.point.yPx-cy
            xx += x*x
            yy += y*y
            xy += x*y
            rx += x*(p.radius-radius)
            ry += y*(p.radius-radius)
        }
        val det = xx*yy-xy*xy
        if (xx+yy < 6*radius*radius*peers.size || det < .012*(xx+yy)*(xx+yy)) return null
        val dx = (rx*yy-ry*xy)/det
        val dy = (ry*xx-rx*xy)/det
        if (hypot(dx,dy) > .20) return null
        val u = target.point.xPx-cx
        val v = target.point.yPx-cy
        if ((u*u*yy+v*v*xx-2*u*v*xy)/det > 2.0) return null
        val estimate = radius+u*dx+v*dy
        if (estimate !in .56*radius..1.70*radius) return null
        val error = peers.map { abs(it.radius-radius-(it.point.xPx-cx)*dx-(it.point.yPx-cy)*dy) }
        if (error.median() > .065*radius+.45 || error.count { it < .13*radius+.45 }*4 < peers.size*3) return null
        return estimate
    }

    fun consistent(target: BallOutline, group: List<BallOutline>): Boolean {
        val expected = expected(target,group) ?: return true
        return abs(target.radius-expected) < .20*expected+.8
    }
}
