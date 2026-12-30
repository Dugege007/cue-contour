package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** 只求静止、直接、无侧旋的平面几何。未确认清组绝不猜测已清台。 */
object DirectPlanner : ShotPlanner {
    override fun recommend(layout: ConfirmedLayout, group: BallGroup): List<ShotPlan> =
        analyze(layout, group).plans

    fun analyze(
        layout: ConfirmedLayout,
        group: BallGroup,
        clearConfirmed: Boolean = false,
        requestId: Long = 0,
    ) = solve(layout, group, clearConfirmed, requestId, TableProfiles.forTable(layout.table)?.geometry)

    internal fun solve(
        layout: ConfirmedLayout,
        group: BallGroup,
        clearConfirmed: Boolean,
        requestId: Long,
        geometry: TableGeometry?,
    ): ShotAnalysis {
        val kind = if (group == BallGroup.SOLID) BallKind.SOLID else BallKind.STRIPE
        val left = layout.balls.any { it.kind == kind }
        val cue = layout.balls.single { it.kind == BallKind.CUE }
        val plans = mutableListOf<ShotPlan>()
        val reports = layout.balls.filter { it != cue }.sortedBy { it.id }.map { ball ->
            val locked = when {
                ball.kind == BallKind.EIGHT && left -> BallStatus.EIGHT_LOCKED
                ball.kind == BallKind.EIGHT && !clearConfirmed -> BallStatus.CONFIRM_CLEAR
                ball.kind != kind && ball.kind != BallKind.EIGHT -> BallStatus.OTHER_GROUP
                geometry == null -> BallStatus.UNCALIBRATED
                else -> null
            }
            if (locked != null) return@map BallReport(ball.id, locked)
            if (ball.center.distanceTo(cue.center) <= layout.table.ballDiameterMm + EPS) {
                return@map BallReport(ball.id, BallStatus.TOUCHING)
            }
            val query = ShotQuery(layout, ball)
            val blocks = mutableSetOf<BlockedPath>()
            val contact = query.firstContact(blocks)
            if (contact.isEmpty()) return@map BallReport(ball.id, BallStatus.UNREACHABLE, blocks)
            val countBefore = plans.size
            for (pocket in requireNotNull(geometry).pockets.values) {
                plans.addAll(query.direct(pocket, blocks))
            }
            val status = if (plans.size > countBefore) BallStatus.DIRECT else BallStatus.CONTACT_ONLY
            BallReport(ball.id, status, blocks, contact)
        }
        val order = compareByDescending<ShotPlan> { it.score }
            .thenBy { it.targetBallId }.thenBy { it.pocketId }.thenBy { it.window.from }
        return ShotAnalysis(layout, group, !left && clearConfirmed, requestId, reports, plans.sortedWith(order))
    }
}

/** 一颗目标球与当前母球的碰撞约束，所有袋口和独立首碰检查共用。 */
internal class ShotQuery(layout: ConfirmedLayout, val ball: Ball) {
    val table = layout.table
    val cue = layout.balls.single { it.kind == BallKind.CUE }.center
    val target = ball.center
    val others = layout.balls.filter { it.kind != BallKind.CUE && it.id != ball.id }
    val diameter = table.ballDiameterMm
    private val r = diameter / 2
    private val ct = target - cue

    fun cueBlock(heading: Vec, pocket: PocketId?): BlockedPath? {
        val ghost = target - heading * diameter
        if ((ghost - cue).dot(heading) <= EPS) return BlockedPath(pocket, Obstruction.REVERSE)
        if (ghost.xMm !in r..(table.widthMm - r) || ghost.yMm !in r..(table.heightMm - r)) {
            return BlockedPath(pocket, Obstruction.RAIL)
        }
        for (other in others) {
            if (distanceToLeg(cue, ghost, other.center) < diameter - EPS) {
                return BlockedPath(pocket, Obstruction.CUE_PATH, other.id)
            }
        }
        return null
    }

    /** 允许的球心碰撞法线区间，相对 C→T。零长度出杆不生成方案。 */
    fun firstContact(blocks: MutableSet<BlockedPath>): List<AngleBand> {
        if (ct.length <= diameter + EPS) {
            blocks += BlockedPath(null, Obstruction.REVERSE)
            return emptyList()
        }
        val half = acos(diameter / ct.length)
        val events = ShotEvents(ct.unit, AngleBand(-half, half))
        events.addCueEvents(cue, target, table, others)
        return events.passing { direction ->
            val block = cueBlock(direction, null)
            if (block != null) blocks += block
            block == null
        }
    }

    fun direct(pocket: PocketModel, blocks: MutableSet<BlockedPath>): List<ShotPlan> {
        val window = pocket.directWindow(target)
        if (window == null) {
            blocks += BlockedPath(pocket.id, Obstruction.NO_GATE)
            return emptyList()
        }
        val events = ShotEvents(pocket.forward, window)
        events.addCueEvents(cue, target, table, others)
        events.addObjectEvents(pocket, target, diameter, others)
        val depth = pocket.gate - pocket.local(target).y
        val passing = events.passing { d ->
            val block = cueBlock(d, pocket.id)
            if (block != null) {
                blocks += block
                false
            } else {
                val entry = target + d * (depth / d.dot(pocket.forward))
                val obstacle = others.firstOrNull { distanceToLeg(target, entry, it.center) < diameter - EPS }
                if (obstacle != null) blocks += BlockedPath(pocket.id, Obstruction.OBJECT_PATH, obstacle.id)
                obstacle == null
            }
        }
        return passing.mapNotNull { segment -> makePlan(pocket, segment) }
    }

    private fun makePlan(pocket: PocketModel, window: AngleBand): ShotPlan? {
        val heading = pocket.forward.ray(window.middle)
        val drop = pocket.dropPoint(target, window.middle)
        val ghost = target - heading * diameter
        val incoming = ghost - cue
        if (cueBlock(heading, pocket.id) != null) return null
        val cross = incoming.unit.cross(heading).coerceIn(-1.0, 1.0)
        val angle = atan2(abs(cross), incoming.unit.dot(heading))
        val direction = when {
            abs(cross) < EPS -> CutDirection.STRAIGHT
            cross > 0 -> CutDirection.RIGHT
            else -> CutDirection.LEFT
        }
        // 净空仅指其他球与两条有限路径的间隙，袋口容错单独以角宽计。
        val margin = others.minOfOrNull {
            min(distanceToLeg(cue, ghost, it.center), distanceToLeg(target, drop, it.center)) - diameter
        } ?: table.heightMm
        if (margin < -EPS) return null
        val distance = target.distanceTo(drop)
        val thickness = 1 - abs(cross)
        val score = .36 * thickness +
            .17 / (1 + incoming.length / 800) + .17 / (1 + distance / 800) +
            .12 * (margin / diameter).coerceIn(0.0, 1.0) +
            .18 * (window.width / (5 * PI / 180)).coerceAtMost(1.0)
        return ShotPlan(
            ball.id, pocket.id, ghost, direction, angle * 180 / PI, thickness, score,
            target - heading * r, drop, window,
            pocket.dropPoint(target, window.from), pocket.dropPoint(target, window.to),
            incoming.length, distance, margin.coerceAtLeast(0.0),
        )
    }
}
