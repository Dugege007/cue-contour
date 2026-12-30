package io.github.dugege007.cuecontour.core

import kotlin.math.*
import kotlin.test.*

class DirectPlannerTest {
    private val study = TableProfiles.STUDY
    private val table = study.table
    private val model = study.geometry
    private val d = table.ballDiameterMm
    private val pocket = model.pockets.getValue(PocketId.MIDDLE_RIGHT)
    private val t = pocket.world(0.0, -350.0)
    private val c = pocket.world(0.0, -850.0)

    private fun layout(cue: TablePoint, target: TablePoint, vararg others: TablePoint) =
        ConfirmedLayout(table, listOf(Ball("c", BallKind.CUE, cue), Ball("t", BallKind.SOLID, target)) +
            others.mapIndexed { i, p -> Ball("block$i", BallKind.STRIPE, p) })

    private fun analyze(layout: ConfirmedLayout) = DirectPlanner.analyze(layout, BallGroup.SOLID)
    private fun plan(layout: ConfirmedLayout, id: PocketId = pocket.id) =
        analyze(layout).plans.single { it.pocketId == id }

    @Test
    fun straightAndMirroredThirtyDegreeCutsAreMeasuredFromCueToGhost() {
        val straight = plan(layout(c, t))
        assertEquals(0.0, straight.cutAngleDeg, 1e-7)
        assertEquals(1.0, straight.thickness, 1e-8)
        assertEquals(CutDirection.STRAIGHT, straight.direction)
        assertEquals(pocket.world(0.0, 48.0), straight.dropPoint)
        assertEquals(d, t.distanceTo(straight.ghostCenter), 1e-8)
        for (side in listOf(-1, 1)) {
            val cue = straight.ghostCenter - pocket.forward.ray(side * PI / 6) * 400.0
            val cut = plan(layout(cue, t))
            assertEquals(if (side > 0) CutDirection.LEFT else CutDirection.RIGHT, cut.direction)
            assertEquals(30.0, cut.cutAngleDeg, 1e-7)
            assertEquals(.5, cut.thickness, 1e-8)
            assertEquals(d / 2, cut.contactPoint.distanceTo(cut.ghostCenter), 1e-8)
            assertEquals(d / 2, cut.contactPoint.distanceTo(t), 1e-8)
        }
    }

    @Test
    fun sixPocketsUseDynamicTangentsAndRealAngularBisectors() {
        for (p in model.pockets.values) {
            val target = p.world(250 * tan(25.0 * PI / 180), -250.0)
            val band = assertNotNull(p.directWindow(target))
            val centerRay = p.forward.ray(band.middle)
            val shot = plan(layout(target - centerRay * 350.0, target), p.id)
            assertEquals(band, shot.window)
            assertEquals(0.0, shot.cutAngleDeg, 1e-6)
            assertEquals(48.0, p.local(shot.dropPoint).y, 1e-7)
            val x0 = p.local(target).x
            fun b(phi: Double) = x0 + 250 * tan(phi)
            if (!p.corner) {
                assertEquals(4.582, b(band.from), .001)
                assertEquals(21.433, b(band.to), .001)
                assertEquals(13.1080513, b(band.middle), .00001)
                assertTrue(-25.0 * PI / 180 !in band)
                assertTrue(abs((b(band.from) + b(band.to)) / 2 - b(band.middle)) > .10)
            }
        }
    }

    @Test
    fun independentSampledArcsBracketTheAnalyticTangents() {
        // 对每个边界独立采样 4001 个偏置弧点，直接比较 T 到各点的角度。
        for (p in model.pockets.values) {
            for (depth in listOf(125.0, 250.0, 600.0)) {
                for (deg in listOf(-34, -18, 0, 18, 34)) {
                    val x = depth * tan(deg * PI / 180)
                    val band = p.directWindow(p.world(x, -depth))
                    var low = -PI / 2
                    var high = PI / 2
                    for (arc in listOf(p.nose, p.lining)) {
                        for (i in 0..4000) {
                            val phi = arc.start + (arc.end - arc.start) * i / 4000
                            val u = arc.h - (arc.radius + d / 2) * cos(phi)
                            val v = arc.c + (arc.radius + d / 2) * sin(phi)
                            low = max(low, atan2(-u - x, v + depth))
                            high = min(high, atan2(u - x, v + depth))
                        }
                    }
                    if (high <= low) assertNull(band) else {
                        assertNotNull(band)
                        assertEquals(low, band.from, 1e-6)
                        assertEquals(high, band.to, 1e-6)
                    }
                }
            }
        }
    }

    @Test
    fun distinguishesThinFirstContactNoDirectAndCompletelyHidden() {
        val hidden = analyze(layout(c, t, pocket.world(0.0, -590.0)))
        val blocked = hidden.reports.single { it.id == "t" }
        assertEquals(BallStatus.UNREACHABLE, blocked.status)
        assertTrue(blocked.blocked.any { it.blockerId == "block0" && it.reason == Obstruction.CUE_PATH })
        assertTrue(hidden.plans.isEmpty())
        val canTouch = analyze(layout(c, t, pocket.world(46.0, -585.0)))
        assertTrue(canTouch.reports.single { it.id == "t" }.contactWindows.isNotEmpty())
        assertTrue(canTouch.plans.none { it.pocketId == pocket.id })
        val nearTop = TablePoint(630.0, 35.0)
        val noDirect = analyze(layout(TablePoint(630.0, 400.0), nearTop))
        assertEquals(BallStatus.CONTACT_ONLY, noDirect.reports.single().status)
        val touching = analyze(layout(t - pocket.forward * d, t))
        assertEquals(BallStatus.TOUCHING, touching.reports.single().status)
        assertTrue(touching.plans.isEmpty())
    }

    @Test
    fun obstacleCanRemoveOrShortenJustOneRoute() {
        val original = plan(layout(c, t))
        val oneBlocked = analyze(layout(c, t, pocket.world(0.0, -190.0)))
        assertTrue(oneBlocked.plans.none { it.pocketId == pocket.id })
        assertTrue(oneBlocked.plans.isNotEmpty())
        assertTrue(oneBlocked.reports.first { it.id == "t" }.blocked.any { it.reason == Obstruction.OBJECT_PATH })
        val left = plan(layout(c, t, pocket.world(56.0, -160.0)))
        assertTrue(left.window.width < original.window.width && left.window.middle < 0)
        assertTrue(pocket.local(left.dropPoint).x < 0)
        val right = plan(layout(c, t, pocket.world(-56.0, -160.0)))
        assertEquals(left.window.middle, -right.window.middle, 1e-9)
        val partialCue = plan(layout(c, t, pocket.world(56.7, -460.0)))
        assertTrue(partialCue.window.width < original.window.width)
        assertTrue(pocket.local(partialCue.dropPoint).x > 0)
    }

    @Test
    fun confirmationAndTableIdentityAreMandatoryBeforeEightBall() {
        val eight = Ball("8", BallKind.EIGHT, t)
        val cue = Ball("cue", BallKind.CUE, c)
        val pair = ConfirmedLayout(table, listOf(cue, eight))
        assertTrue(analyze(pair).canConfirmClear)
        assertTrue(DirectPlanner.recommend(pair, BallGroup.SOLID).isEmpty())
        val cleared = DirectPlanner.analyze(pair, BallGroup.SOLID, true, 117)
        assertTrue(cleared.plans.isNotEmpty() && cleared.plans.all { it.targetBallId == "8" })
        assertEquals(117L, cleared.requestId)
        val remaining = Ball("1", BallKind.SOLID, TablePoint(325.0, 420.0))
        val full = ConfirmedLayout(table, pair.balls + remaining)
        assertEquals(BallStatus.EIGHT_LOCKED,
            DirectPlanner.analyze(full, BallGroup.SOLID, true).reports.single { it.id == "8" }.status)
        val unknown = TableSpec(1260.0, 2540.0, d, table.pockets)
        val unsupported = analyze(ConfirmedLayout(unknown, full.balls))
        assertTrue(unsupported.plans.isEmpty())
        assertTrue(unsupported.reports.any { it.status == BallStatus.UNCALIBRATED })
    }

    @Test
    fun stableRankingAndClearanceOverTwoHundredSyntheticPositions() {
        for (n in 0 until 200) {
            val game = Practice.generate(n, solids = 5, stripes = 5).getOrThrow()
            val result = analyze(game)
            val swapped = analyze(ConfirmedLayout(table, game.balls.reversed()))
            assertEquals(result.plans, swapped.plans)
            assertTrue(result.plans.zipWithNext().all { (a,b) -> a.score >= b.score })
            val cue = game.balls.first { it.kind == BallKind.CUE }.center
            for (plan in result.plans) {
                val ball = game.balls.first { it.id == plan.targetBallId }
                assertEquals(BallKind.SOLID, ball.kind)
                val target = ball.center
                val heading = (plan.dropPoint - target).unit
                assertTrue((plan.ghostCenter - cue).dot(heading) > 0.0)
                assertEquals(d, plan.ghostCenter.distanceTo(target), 1e-7)
                for (b in game.balls.filter { it != ball && it.kind != BallKind.CUE }) {
                    assertTrue(distanceToLeg(cue, plan.ghostCenter, b.center) >= d - 1e-7)
                    assertTrue(distanceToLeg(target, plan.dropPoint, b.center) >= d - 1e-7)
                }
            }
        }
    }

    @Test
    fun denseBruteForceDirectionsAgreeAfterBothLegsAreClipped() {
        // 不使用求解器的事件分段或距离函数。用点积、叉积和两端圆盘逐射线检验。
        fun blocked(a: TablePoint, b: TablePoint, center: TablePoint): Boolean {
            val ab = b - a
            val v = center - a
            if (v.dot(ab) <= 0) return v.length < d - 1e-7
            if (v.dot(ab) >= ab.dot(ab)) return (center - b).length < d - 1e-7
            return abs(v.cross(ab)) / ab.length < d - 1e-7
        }
        var checks = 0
        for (seed in 0 until 60) {
            val game = Practice.generate(seed, solids = 4, stripes = 6).getOrThrow()
            val analysis = analyze(game)
            val cue = game.balls.single { it.kind == BallKind.CUE }
            for (ball in game.balls.filter { it.kind == BallKind.SOLID }) {
                val target = ball.center
                val others = game.balls - cue - ball
                for (p in model.pockets.values) {
                    val band = p.directWindow(target) ?: continue
                    val windows = analysis.plans.filter { it.pocketId == p.id && it.targetBallId == ball.id }
                    for (i in 0 until 51) {
                        val a = band.from + band.width * (i + .5) / 51
                        val end = p.dropPoint(target, a)
                        val ray = (end - target).unit
                        val g = target - ray * d
                        val free = g.xMm in d/2..table.widthMm - d/2 &&
                            g.yMm in d/2..table.heightMm - d/2 && (g - cue.center).dot(ray) > 0 &&
                            others.none { blocked(cue.center, g, it.center) || blocked(target, end, it.center) }
                        assertEquals(free, windows.any { a in it.window },
                            "seed=$seed id=${ball.id} pocket=${p.id} angle=$a")
                        checks++
                    }
                }
            }
        }
        assertTrue(checks > 40000)
    }
}
