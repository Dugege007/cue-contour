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

/** 竖向摆放，两只中袋在左右长边。entry 只是袋口的内沿参考点，不是瞄准点。 */
class TableSpec(
    val widthMm: Double,
    val heightMm: Double,
    val ballDiameterMm: Double,
    pockets: Map<PocketId, Pocket>,
    val revision: String = "fixture",
) {
    val pockets = pockets.toMap()

    init {
        require(revision.isNotBlank())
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

/** 确认入口与编辑界面共享校验。失败的草稿保留原球位。 */
class ConfirmedLayout(val table: TableSpec, balls: List<Ball>) {
    val balls = balls.toList()

    init {
        table.issue(this.balls)?.let { throw IllegalArgumentException(it.message) }
    }
}
