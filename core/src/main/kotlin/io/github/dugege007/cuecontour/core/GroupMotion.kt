package io.github.dugege007.cuecontour.core

import kotlin.math.*

/**
 * 短时局部搜索的起点。由别的球在相邻两帧的位移拟合一阶近似。
 * 不外推到远离球群处，不生成位姿、图元或毫米证据。
 */
internal class GroupMotion private constructor(
    private val center: ImagePoint, private val spread: Double,
    private val base: Vec, private val horizontal: Vec, private val vertical: Vec,
    val gain: Double, val count: Int,
) {
    class Match(val from: ImagePoint,val to: ImagePoint,val radius: Double,val scale: Double)

    private fun offset(p: ImagePoint): Vec = base+horizontal*(p.xPx-center.xPx)+vertical*(p.yPx-center.yPx)

    fun displacement(p: ImagePoint): Vec? = if (p.span(center) <= 2.3*spread) offset(p) else null

    companion object {
        private fun solve(pairs: List<Match>): GroupMotion? {
            val center = ImagePoint(pairs.map { it.from.xPx }.average(),pairs.map { it.from.yPx }.average())
            var xx = .0
            var xy = .0
            var yy = .0
            var dx = Vec(.0,.0)
            var dy = Vec(.0,.0)
            var sum = Vec(.0,.0)
            for (q in pairs) {
                val x = q.from.xPx-center.xPx
                val y = q.from.yPx-center.yPx
                val move = Vec(q.to.xPx-q.from.xPx,q.to.yPx-q.from.yPx)
                sum += move
                dx += move*x
                dy += move*y
                xx += x*x
                xy += x*y
                yy += y*y
            }
            val determinant = xx*yy-xy*xy
            val trace = xx+yy
            if (trace < pairs.size*4*pairs.map { it.radius }.median().pow(2) ||
                determinant <= .014*trace*trace) return null
            val horizontal = (dx*yy-dy*xy)*(1/determinant)
            val vertical = (dy*xx-dx*xy)*(1/determinant)
            if (max(horizontal.length,vertical.length) > .18) return null
            val gain = pairs.map { it.scale }.median().coerceIn(.93,1.07)
            return GroupMotion(center,sqrt(trace/pairs.size),sum*(1.0/pairs.size),horizontal,vertical,gain,pairs.size)
        }

        fun fit(pairs: List<Match>): GroupMotion? {
            if (pairs.size < 5 || pairs.any { it.radius <= 0 || it.scale !in .65..1.45 }) return null
            val rough = solve(pairs) ?: return null
            val good = pairs.filter { q ->
                val d = rough.offset(q.from)
                hypot(q.to.xPx-q.from.xPx-d.x,q.to.yPx-q.from.yPx-d.y) <= max(2.0,.27*q.radius)
            }
            if (good.size < 5 || good.size*4 < 3*pairs.size) return null
            return if (good.size == pairs.size) rough else solve(good)
        }
    }
}
