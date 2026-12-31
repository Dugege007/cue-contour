package io.github.dugege007.cuecontour.core

import kotlin.math.*

data class PartError(
    val count: Int, val p95Mm: Double, val maxMm: Double, val maxNormalDegrees: Double,
)
data class RailErrors(val straight: PartError, val start: PartError?, val end: PartError?)
data class ShapeFit(val shape: TableShape, val errors: Map<RailId, RailErrors>)

/**
 * 从已经按部件分开的库鼻折线反求四分之一圆肩。每条测线沿台面顺时针。
 * 两端之间的最长直线连接两处切点。未知方向、单位或非本族轮廓不能强套。
 */
object NoseFitter {
    private data class Trace(val points: List<ModelPoint>, val split: Int) {
        val first get() = points[split]
        val last get() = points[split + 1]
    }

    fun fit(
        input: Map<RailId, List<ModelPoint>>,
        space: ModelSpace?,
        reference: String,
        toleranceMm: Double,
    ): ShapeFit {
        requireNotNull(space) { "请指定单位与轴向" }
        require(toleranceMm in .0001..5.0)
        val traces = input.mapValues { (_, points) ->
            require(points.size >= 2)
            val metric = points.map { space.toTable(it, .0, .0) }
            val gaps = metric.zipWithNext { a, b -> hypot(a.x - b.x, a.y - b.y) }
            val split = gaps.indices.maxBy { gaps[it] }
            require(gaps[split] > 500 && gaps.count { it > 500 } == 1) { "无法识别直库切点" }
            Trace(metric, split)
        }
        fun edge(vararg ids: RailId, axis: (ModelPoint) -> Double): Double {
            val samples = ids.mapNotNull { traces[it] }.flatMap { listOf(axis(it.first), axis(it.last)) }
            require(samples.isNotEmpty()) { "缺少内沿尺度" }
            require(samples.max() - samples.min() <= 2 * toleranceMm) { "共线库段不一致" }
            return samples.average()
        }
        val left = edge(RailId.LEFT_TOP, RailId.LEFT_BOTTOM) { it.x }
        val right = edge(RailId.RIGHT_TOP, RailId.RIGHT_BOTTOM) { it.x }
        val top = edge(RailId.TOP) { it.y }
        val bottom = edge(RailId.BOTTOM) { it.y }
        val w = right - left
        val l = bottom - top
        val origin = space.toTable(ModelPoint(.0, .0, .0), w, l)
        require(abs(left + origin.x) <= toleranceMm && abs(top + origin.y) <= toleranceMm) { "原点或轴向不符" }
        fun estimate(value: Double) = Dimension(value, Evidence.FIT, reference, toleranceMm)
        val errors = mutableMapOf<RailId, RailErrors>()
        val rails = traces.mapValues { (id, trace) ->
            val axis = RailAxis(id, w, l)
            val local = trace.points.map { axis.local(TablePoint(it.x - left, it.y - top)) }
            val height = (trace.first.z + trace.last.z) / 2
            val straight = local.subList(trace.split, trace.split + 2)
            require(straight.last().x - straight.first().x > 500) { "部件方向错误" }
            require(trace.points.all { abs(it.z - height) <= toleranceMm }) { "库鼻不在同一截面" }
            val straightError = summarize(straight.map { abs(it.y) }, .0, toleranceMm)
            val first = local.take(trace.split + 1).asReversed()
            val last = local.drop(trace.split + 1).map { Vec(axis.length - it.x, it.y) }
            fun fitJaw(points: List<Vec>): Pair<Shoulder?, PartError?> {
                if (points.size < 9) return null to null
                val tangent = points.first().x
                require(points.zipWithNext().all { (u, v) -> u.x > v.x && u.y < v.y }) {
                    "袋肩折返、自交或轴向错误"
                }
                // 切点为原点，(t-u)^2 + (v-r)^2 = r^2。每四点留一，不参与半径拟合。
                val estimates = points.mapIndexedNotNull { i, p ->
                    if (i % 4 == 2 || p.y < 1.0) null
                    else ((tangent - p.x).pow(2) + p.y * p.y) / (2 * p.y)
                }.sorted()
                if (estimates.size < 4) return null to null
                val r = estimates[estimates.size / 2]
                if (points.last().y < r - toleranceMm) return null to null
                val holdout = mutableListOf<Double>()
                var maxAngle = .0
                for ((i, p) in points.withIndex()) {
                    val radial = Vec(p.x - tangent, p.y - r)
                    val residual = abs(radial.length - r)
                    require(residual <= toleranceMm && p.y <= r + toleranceMm) { "袋肩与相切圆弧不符" }
                    if (i % 4 == 2) {
                        holdout += residual
                        if (i < points.lastIndex) {
                            val tangentAt = (points[i + 1] - points[i - 1]).unit
                            maxAngle = max(maxAngle, asin(abs(tangentAt.dot(radial.unit)).coerceAtMost(1.0)) * 180 / PI)
                        }
                    }
                }
                val error = summarize(holdout, maxAngle, toleranceMm)
                return Shoulder(estimate(tangent), estimate(r)) to error
            }
            val (a, residualA) = fitJaw(first)
            val (b, residualB) = fitJaw(last)
            errors[id] = RailErrors(straightError, residualA, residualB)
            RailShape(estimate(height), a, b)
        }
        return ShapeFit(TableShape(estimate(w), estimate(l), null, rails), errors)
    }

    private fun summarize(values: List<Double>, normal: Double, tolerance: Double): PartError {
        val sorted = values.sorted()
        require(sorted.last() <= tolerance && normal <= 1.0) { "测点偏差或法线不合格" }
        return PartError(sorted.size, sorted[ceil(sorted.size * .95).toInt() - 1], sorted.last(), normal)
    }
}
