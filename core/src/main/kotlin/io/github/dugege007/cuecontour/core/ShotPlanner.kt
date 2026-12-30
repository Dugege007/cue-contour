package io.github.dugege007.cuecontour.core

/** 相对于球员从母球向假想球观察的方向。 */
enum class CutDirection { LEFT, STRAIGHT, RIGHT }

/** 两个瞄准视图共用同一方案。score 只用于同一球局内排序，不代表进球概率。 */
data class ShotPlan(
    val targetBallId: String,
    val pocketId: PocketId,
    val ghostCenter: TablePoint,
    val direction: CutDirection,
    val cutAngleDeg: Double,
    val thickness: Double,
    val score: Double,
) {
    init {
        require(targetBallId.isNotBlank())
        require(cutAngleDeg in 0.0..90.0 && thickness in 0.0..1.0)
        require(score.isFinite())
    }
}

fun interface ShotPlanner {
    /** 可行直进方案按评分降序排列，无可行方案时返回空列表。 */
    fun recommend(layout: ConfirmedLayout, group: BallGroup): List<ShotPlan>
}
