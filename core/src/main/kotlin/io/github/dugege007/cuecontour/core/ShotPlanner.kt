package io.github.dugege007.cuecontour.core

/** 相对于球员从母球向假想球观察的方向。 */
enum class CutDirection { LEFT, STRAIGHT, RIGHT }

/** 桌面和瞄准投影共用同一方案。score 只用于同一球局内排序，不代表进球概率。 */
data class ShotPlan(
    val targetBallId: String,
    val pocketId: PocketId,
    val ghostCenter: TablePoint,
    val direction: CutDirection,
    val cutAngleDeg: Double,
    val thickness: Double,
    val score: Double,
    val contactPoint: TablePoint,
    val dropPoint: TablePoint,
    val window: AngleBand,
    val firstEdge: TablePoint,
    val lastEdge: TablePoint,
    val cueDistanceMm: Double,
    val objectDistanceMm: Double,
    val marginMm: Double,
) {
    init {
        require(targetBallId.isNotBlank())
        require(cutAngleDeg in 0.0..90.0 && thickness in 0.0..1.0)
        require(score.isFinite() && cueDistanceMm > 0 && objectDistanceMm > 0 && marginMm >= 0)
    }
}

fun interface ShotPlanner {
    /** 可行直进方案按评分降序排列，无可行方案时返回空列表。 */
    fun recommend(layout: ConfirmedLayout, group: BallGroup): List<ShotPlan>
}

enum class BallStatus {
    OTHER_GROUP, EIGHT_LOCKED, CONFIRM_CLEAR, UNCALIBRATED,
    TOUCHING, UNREACHABLE, CONTACT_ONLY, DIRECT,
}

enum class Obstruction { CUE_PATH, OBJECT_PATH, RAIL, REVERSE, NO_GATE }

data class BlockedPath(
    val pocket: PocketId?,
    val reason: Obstruction,
    val blockerId: String? = null,
)

data class BallReport(
    val id: String,
    val status: BallStatus,
    val blocked: Set<BlockedPath> = emptySet(),
    val contactWindows: List<AngleBand> = emptyList(),
)

data class ShotAnalysis(
    val layout: ConfirmedLayout,
    val group: BallGroup,
    val clearConfirmed: Boolean,
    val requestId: Long,
    val reports: List<BallReport>,
    val plans: List<ShotPlan>,
) {
    val revision get() = layout.table.revision
    val canConfirmClear get() = reports.any { it.status == BallStatus.CONFIRM_CLEAR }
}
