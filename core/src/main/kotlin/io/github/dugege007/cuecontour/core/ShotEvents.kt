package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** 将母球首碰与目标球路径的变化位置全部映射为同一方向轴上的事件。 */
internal class ShotEvents(
    private val axis: Vec,
    private val base: AngleBand,
) {
    private val values = mutableListOf(base.from, base.to)

    /** n·(axis cosθ + right sinθ) = limit，覆盖正负根。 */
    private fun roots(n: Vec, limit: Double) {
        val len = n.length
        if (len < EPS || abs(limit) > len + EPS) return
        val center = atan2(n.dot(axis.right), n.dot(axis))
        val half = acos((limit / len).coerceIn(-1.0, 1.0))
        for (candidate in listOf(center - half, center + half)) {
            val angle = when {
                candidate < -PI -> candidate + 2 * PI
                candidate > PI -> candidate - 2 * PI
                else -> candidate
            }
            if (angle in base) values.add(angle)
        }
    }

    fun addCueEvents(cue: TablePoint, target: TablePoint, table: TableSpec, others: List<Ball>) {
        val ct = target - cue
        val d = table.ballDiameterMm
        val r = d / 2
        // C→G 和出球方向垂直的临界值，以及假想球心经过四条库边的安全偏移线。
        roots(ct, d)
        for (x in listOf(r, table.widthMm - r)) roots(Vec(1.0, 0.0), (target.xMm - x) / d)
        for (y in listOf(r, table.heightMm - r)) roots(Vec(0.0, 1.0), (target.yMm - y) / d)
        for (ball in others) {
            val cb = ball.center - cue
            val unit = cb.unit
            val sine = (d / cb.length).coerceAtMost(1.0)
            val cosine = sqrt(max(0.0, 1 - sine * sine))
            for (side in listOf(-1, 1)) {
                // G 经由从 C 向障碍圆的两条切线。只在有限线段内判断是否真会相撞。
                val normal = unit * sine + unit.right * (side * cosine)
                roots(normal, normal.dot(ct) / d)
            }
            // G 本身进入障碍圆，因此最近点从线内移到端点也不会漏掉窄窗口。
            val bt = target - ball.center
            roots(bt, bt.dot(bt) / (2 * d))
        }
    }

    fun addObjectEvents(pocket: PocketModel, target: TablePoint, d: Double, others: List<Ball>) {
        val start = pocket.local(target)
        for (ball in others) {
            val tb = ball.center - target
            roots(tb.right, d)
            roots(tb.right, -d)
            val end = pocket.local(ball.center)
            val depth = pocket.gate - end.y
            if (abs(depth) <= d) {
                val half = sqrt(max(0.0, d * d - depth * depth))
                for (u in listOf(end.x - half, end.x + half)) {
                    val angle = atan2(u - start.x, pocket.gate - start.y)
                    if (angle in base) values.add(angle)
                }
            }
        }
    }

    /** 只合并同属可行区的相邻段。单个孤立相切点没有可用角宽。 */
    fun passing(test: (Vec) -> Boolean): List<AngleBand> {
        values.sort()
        val good = mutableListOf<AngleBand>()
        var start: Double? = null
        var last = values.first()
        for (next in values.drop(1)) {
            if (next - last < EPS) continue
            if (test(axis.ray((last + next) / 2))) {
                if (start == null) start = last
            } else if (start != null) {
                good.add(AngleBand(start, last))
                start = null
            }
            last = next
        }
        if (start != null) good.add(AngleBand(start, last))
        return good
    }
}
