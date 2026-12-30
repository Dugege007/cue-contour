package io.github.dugege007.cuecontour.core

import kotlin.math.hypot

/** 九尺研究样本。内沿和球径有公开依据，净宽为合成假设。 */
object Practice {
    const val VERSION = 1
    val table = TableSpec(
        1260.0, 2540.0, 57.15,
        mapOf(
            PocketId.TOP_LEFT to Pocket(TablePoint(0.0, 0.0), 84.0),
            PocketId.TOP_RIGHT to Pocket(TablePoint(1260.0, 0.0), 84.0),
            PocketId.MIDDLE_LEFT to Pocket(TablePoint(0.0, 1270.0), 86.0),
            PocketId.MIDDLE_RIGHT to Pocket(TablePoint(1260.0, 1270.0), 86.0),
            PocketId.BOTTOM_LEFT to Pocket(TablePoint(0.0, 2540.0), 84.0),
            PocketId.BOTTOM_RIGHT to Pocket(TablePoint(1260.0, 2540.0), 84.0),
        ),
        revision = "study-1260-v1",
    )

    /** 版本 1 固定使用 32 位 LCG，取高 24 位。输入相同则跨平台可复现至 0.1 mm。 */
    fun generate(
        seed: Int,
        table: TableSpec = this.table,
        solids: Int = 3,
        stripes: Int = 3,
    ): Result<ConfirmedLayout> = runCatching {
        require(solids in 0..7 && stripes in 0..7) { "每组最多七颗球" }
        val margin = table.ballDiameterMm
        require(minOf(table.widthMm, table.heightMm) > margin * 2) { "球桌太小，无法生成练习" }
        var state = seed
        fun sample(extent: Double): Double {
            state = state * 1664525 + 1013904223
            val mm = margin + (extent - margin * 2) * ((state ushr 8) / 16777216.0)
            return kotlin.math.floor(mm * 10 + 0.5) / 10
        }
        val balls = mutableListOf<Ball>()
        fun place(id: String, kind: BallKind) {
            repeat(128) {
                val point = TablePoint(sample(table.widthMm), sample(table.heightMm))
                if (table.allowed(point) && balls.none { it.center.distanceTo(point) < margin }) {
                    balls.add(Ball(id, kind, point))
                    return
                }
            }
            throw IllegalArgumentException("放不下这些球，请减少数量或更换球局")
        }
        place("cue", BallKind.CUE)
        place("8", BallKind.EIGHT)
        repeat(solids) { place((it + 1).toString(), BallKind.SOLID) }
        repeat(stripes) { place((it + 9).toString(), BallKind.STRIPE) }
        ConfirmedLayout(table, balls)
    }
}

fun TablePoint.distanceTo(other: TablePoint): Double = hypot(xMm - other.xMm, yMm - other.yMm)

/** 仅用于静止草稿。保守排除袋口，球路另以有效碰撞边界计算。 */
fun TableSpec.allowed(point: TablePoint): Boolean {
    val r = ballDiameterMm / 2
    return point.xMm in r..(widthMm - r) && point.yMm in r..(heightMm - r) &&
        pockets.values.none { point.distanceTo(it.entry) <= it.openingMm / 2 + r }
}

data class LayoutIssue(val message: String, val ids: Set<String> = emptySet())

fun TableSpec.issue(balls: List<Ball>): LayoutIssue? {
    if (balls.map { it.id }.distinct().size != balls.size) return LayoutIssue("球体标识重复")
    fun of(kind: BallKind) = balls.filter { it.kind == kind }.map { it.id }.toSet()
    if (balls.size > 16) return LayoutIssue("最多放置 16 颗球")
    val unknown = of(BallKind.UNKNOWN)
    if (unknown.isNotEmpty()) return LayoutIssue("请标明待确认球的类别", unknown)
    val cue = of(BallKind.CUE)
    if (cue.size != 1) return LayoutIssue(if (cue.isEmpty()) "缺少母球" else "只能有一颗母球", cue)
    if (of(BallKind.EIGHT).size > 1) return LayoutIssue("只能有一颗黑八", of(BallKind.EIGHT))
    for (kind in listOf(BallKind.SOLID, BallKind.STRIPE)) {
        if (of(kind).size > 7) return LayoutIssue("同一球组最多七颗球", of(kind))
    }
    balls.forEachIndexed { i, ball ->
        if (!allowed(ball.center)) return LayoutIssue("球太靠近袋口或超出台边", setOf(ball.id))
        for (j in 0 until i) {
            if (ball.center.distanceTo(balls[j].center) + 1e-8 < ballDiameterMm) {
                return LayoutIssue("两颗球重叠，请拉开距离", setOf(ball.id, balls[j].id))
            }
        }
    }
    return null
}
