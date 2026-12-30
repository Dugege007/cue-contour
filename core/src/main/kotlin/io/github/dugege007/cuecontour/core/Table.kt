package io.github.dugege007.cuecontour.core

/** 俯视台面左上角为原点，x 向右、y 向下。球心以其在台布上的垂直投影表示。 */
data class TablePoint(val xMm: Double, val yMm: Double) {
    init {
        require(xMm.isFinite() && yMm.isFinite())
    }
}

enum class PocketId { TOP_LEFT, TOP_RIGHT, MIDDLE_LEFT, MIDDLE_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT }

data class Pocket(val entry: TablePoint, val openingMm: Double) {
    init {
        require(openingMm.isFinite() && openingMm > 0)
    }
}

/** 竖向摆放球桌，两只中袋在左右长边。尺寸和有效入袋点均由配置提供。 */
class TableSpec(
    val widthMm: Double,
    val heightMm: Double,
    val ballDiameterMm: Double,
    pockets: Map<PocketId, Pocket>,
) {
    val pockets = pockets.toMap()

    init {
        require(widthMm.isFinite() && heightMm.isFinite())
        require(ballDiameterMm > 0 && ballDiameterMm < minOf(widthMm, heightMm))
        require(this.pockets.keys == PocketId.entries.toSet()) { "需要六个袋口的配置" }
    }
}

enum class BallKind { CUE, EIGHT, SOLID, STRIPE, UNKNOWN }
enum class BallGroup { SOLID, STRIPE }

/** id 仅用于本局内关联球体，不要求识别球号。 */
data class Ball(val id: String, val kind: BallKind, val center: TablePoint) {
    init {
        require(id.isNotBlank())
    }
}

/** 进入推荐流程前的结构校验。未识别、待纠正的球应保留在估计结果中。 */
class ConfirmedLayout(val table: TableSpec, balls: List<Ball>) {
    val balls = balls.toList()

    init {
        require(this.balls.map { it.id }.distinct().size == this.balls.size) { "球体标识重复" }
        require(this.balls.count { it.kind == BallKind.CUE } == 1) { "需要一颗母球" }
        require(this.balls.count { it.kind == BallKind.EIGHT } <= 1) { "黑八重复" }
        require(this.balls.none { it.kind == BallKind.UNKNOWN }) { "仍有球体类别待确认" }
        require(this.balls.all {
            it.center.xMm in 0.0..table.widthMm && it.center.yMm in 0.0..table.heightMm
        }) { "球心超出台面范围" }
    }
}
