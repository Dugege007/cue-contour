package io.github.dugege007.cuecontour.core

import kotlin.math.*
import kotlin.test.*

class BallFusionTest {
    private val table = TableProfiles.STUDY.table
    private val key = ScanKey("shot", 7, 1)
    private val focal = 1080.0
    private val base = listOf(
        Ball("cue", BallKind.CUE, TablePoint(500.0, 1850.0)),
        Ball("first", BallKind.SOLID, TablePoint(343.0, 452.0)),
        Ball("near", BallKind.SOLID, TablePoint(401.0, 452.0)),
        Ball("eight", BallKind.EIGHT, TablePoint(760.0, 1340.0)),
        Ball("stripe", BallKind.STRIPE, TablePoint(1175.0, 110.0)),
    )

    // 独立针孔模型，绕桌旋转。径向畸变只在投影末端施加。
    private fun view(
        stamp: Long, degrees: Double, points: List<Ball> = base, reverse: Boolean = false,
        context: ScanKey = key, shape: TableSpec = table, blur: Double = 1.0,
        distorted: Boolean = false, wrongPocket: Boolean = false, visible: Set<TableZone> = TableZone.entries.toSet(),
    ): ScanView {
        val theta = degrees * PI / 180
        val info = FrameInfo(stamp, 1920, 1280)
        fun project(p: TablePoint, z: Double): ImagePoint {
            val u = p.xMm - table.widthMm / 2
            val v = p.yMm - table.heightMm / 2
            val x = u * cos(theta) - v * sin(theta)
            val y = u * sin(theta) + v * cos(theta)
            val depth = 3800 - y * .8 - z * .6
            val a = x / depth
            val b = (y * .6 - z * .8) / depth
            val r = a * a + b * b
            val f = if (distorted) focal * (1 - .23 * r + .04 * r * r) else focal
            return ImagePoint(960 + a * f, 640 + b * f)
        }
        val marks = TableCorner.entries.associateWith { corner ->
            val anchor = table.pockets.getValue(PocketId.valueOf(corner.name)).entry
            val p = if (reverse) TablePoint(table.widthMm - anchor.xMm, table.heightMm - anchor.yMm) else anchor
            project(p, .0)
        }
        val balls = points.map { BallObservation(project(it.center, 28.575), it.kind, .98) }
        val pockets = if (wrongPocket) mapOf(PocketId.MIDDLE_LEFT to project(TablePoint(90.0,1270.0), .0))
            else emptyMap()
        return ScanView.fit(context, shape, FrameDetections(info, marks, pockets, balls),
            if (distorted) RadialLens(focal, -.23, .04, 1.4) else null, blur, visible)
    }

    @Test
    fun correctsLensAndRecoversEyeAndBallHeightWithAPhysicalProjection() {
        val v = view(1, 90.0, distorted = true)
        val eye = assertNotNull(v.camera.eye())
        assertEquals(3670.0, eye.x, 1e-4)
        assertEquals(1270.0, eye.y, 1e-4)
        assertEquals(2280.0, eye.z, 1e-4)
        assertTrue(v.camera.metricResidual < 1e-7)
        for ((i, hit) in v.balls.withIndex()) assertTrue(hit.center.distanceTo(base[i].center) < 1e-4)
        assertFailsWith<IllegalArgumentException> { RadialLens(focal, -1.0, .0, 1.0) }
        val lens = RadialLens(focal, -.1, .0, .5)
        assertFailsWith<IllegalArgumentException> { lens.correct(v.info, ImagePoint(.0,.0)) }
        assertEquals(ImagePoint(960.0,640.0), lens.correct(v.info, ImagePoint(960.0,640.0)))
    }

    @Test
    fun keepsIdsAcrossOppositeEntryOcclusionAndNeighbouringSameColourBalls() {
        val fusion = BallFusion(key, table)
        assertEquals(ViewDecision.ACCEPTED, fusion.offer(view(1, .0)))
        val first = fusion.report().evidence
        assertTrue(fusion.report().estimate.needsRescan)
        assertEquals(ViewDecision.REPEATED, fusion.offer(view(2, 7.0, reverse = true)))
        assertEquals(ViewDecision.REVERSED, fusion.offer(view(3, 165.0, base.reversed().drop(1), true)))
        assertEquals(ViewDecision.ACCEPTED, fusion.offer(view(4, 280.0, base.reversed())))
        val report = fusion.report()
        assertEquals(3, report.acceptedViews)
        assertEquals(5, report.evidence.size)
        for (point in first) {
            val after = report.evidence.single { it.ball.id == point.ball.id }
            assertTrue(point.ball.center.distanceTo(after.ball.center) < .0001)
            assertEquals(if (point.ball.kind == BallKind.STRIPE) 2 else 3, after.views)
        }
        assertEquals(1.0, report.estimate.coverage)
        assertTrue(report.revisit.isEmpty())
    }

    @Test
    fun duplicateAmbiguousAndUncalibratedViewsNeverManufactureCoverage() {
        val symmetric = listOf(
            TablePoint(155.0,296.0), TablePoint(1105.0,2244.0), TablePoint(412.0,1790.0), TablePoint(848.0,750.0),
        ).mapIndexed { i,p -> Ball("s$i", BallKind.SOLID, p) }
        val fusion = BallFusion(key, table)
        fusion.offer(view(1, .0, symmetric))
        val before = fusion.report()
        assertEquals(ViewDecision.SYMMETRIC, fusion.offer(view(2, 180.0, symmetric, true)))
        assertEquals(ViewDecision.UNRELIABLE, fusion.offer(view(3, 40.0, blur = .03)))
        assertEquals(ViewDecision.UNRELIABLE, fusion.offer(view(4, 80.0, wrongPocket = true)))
        assertEquals(ViewDecision.CONFLICT, fusion.offer(view(5, 91.0, base)))
        assertEquals(before, fusion.report())
        assertEquals(6, before.revisit.size)
    }

    @Test
    fun rejectsOldTableOrEpochAndMovementClearsLockedAndPendingPositions() {
        val fusion = BallFusion(key, table)
        fusion.offer(view(100, .0))
        val first = fusion.report().evidence.first().ball
        val fixed = first.copy(center = first.center + Vec(8.0, -4.0))
        fusion.lock(fixed)
        assertEquals(ViewDecision.STALE, fusion.offer(view(99, 15.0), ballMoved = true))
        assertEquals(ViewDecision.STALE, fusion.offer(view(110, 15.0, context = key.copy(targetEpoch = 8))))
        assertEquals(ViewDecision.STALE, fusion.offer(view(120, 15.0, context = key.copy(layout = 2))))
        val other = TableSpec(1270.0, table.heightMm, table.ballDiameterMm, table.pockets, table.revision)
        assertEquals(ViewDecision.STALE, fusion.offer(view(120, 15.0, shape = other)))
        assertEquals(ViewDecision.ACCEPTED, fusion.offer(view(101, 60.0)))
        assertEquals(fixed, fusion.report().evidence.single { it.locked }.ball)
        assertEquals(ViewDecision.MOVED, fusion.offer(view(102, 61.0), ballMoved = true))
        assertTrue(fusion.report().invalidated)
        assertTrue(fusion.report().estimate.balls.isEmpty())
        assertEquals(ViewDecision.STALE, fusion.offer(view(103, 140.0)))
    }

    @Test
    fun reversedOcclusionAndARealCueDisplacementDoNotGiveFalseCompletion() {
        val fusion = BallFusion(key, table)
        fusion.offer(view(1, .0))
        val blocked = TableZone.entries.toSet() - TableZone.MIDDLE_LEFT
        fusion.offer(view(2, 160.0, reverse = true, visible = blocked))
        assertEquals(setOf(TableZone.MIDDLE_RIGHT), fusion.report().revisit)
        assertEquals(1, fusion.report().zoneViews[TableZone.MIDDLE_RIGHT])
        assertEquals(2, fusion.report().zoneViews[TableZone.MIDDLE_LEFT])
        assertEquals(5, fusion.report().zoneViews.values.count { it == 2 })
        assertTrue(fusion.report().estimate.coverage < 1)
        val moved = listOf(base.first().copy(center = TablePoint(128.0, 2030.0))) + base.drop(1)
        assertEquals(ViewDecision.MOVED, fusion.offer(view(3, 161.0, moved)))
        assertTrue(fusion.report().invalidated)
        assertTrue(fusion.report().estimate.balls.isEmpty())
    }

    @Test
    fun testsMovementInTheSameCoordinatesAsTheOtherMatchedBalls() {
        val fusion = BallFusion(key, table)
        fusion.offer(view(1, .0))
        fusion.offer(view(2, 60.0))
        // 所有球都受标定偏差影响。母球另外有 33 mm 的局部误差，不能直接判为一杆结束。
        val shifted = base.map {
            it.copy(center = it.center + Vec(.0, if (it.kind == BallKind.CUE) 65.0 else 32.0))
        }
        assertEquals(ViewDecision.REPEATED, fusion.offer(view(3, 61.0, shifted)))
        assertFalse(fusion.report().invalidated)
        val moved = listOf(shifted.first().copy(center = TablePoint(114.0, 2115.0))) + shifted.drop(1)
        assertEquals(ViewDecision.MOVED, fusion.offer(view(4, 160.0, moved, reverse = true)))
        assertTrue(fusion.report().invalidated)
    }

    @Test
    fun robustWeightingRestoresMissingBallAndDoesNotAcceptOneOffGlare() {
        val fusion = BallFusion(key, table)
        val glare = Ball("glare", BallKind.UNKNOWN, TablePoint(690.0,2000.0))
        fun shifted(mm: Double) = base.map { it.copy(center = it.center + Vec(mm, .0)) }
        fusion.offer(view(0, .0, shifted(7.0).dropLast(1)))
        fusion.offer(view(1, 40.0, shifted(-7.0) + glare))
        fusion.offer(view(2, 80.0, shifted(.0)))
        fusion.offer(view(3, 120.0, shifted(22.0), blur = .20))
        val result = fusion.report()
        assertEquals(4, result.acceptedViews)
        assertEquals(5, result.evidence.size)
        assertEquals(setOf(TableZone.BOTTOM_RIGHT), result.revisit)
        for (ball in base) {
            val error = result.estimate.balls.minOf { ball.center.distanceTo(it.center) }
            assertTrue(error < 7, "误差 $error")
        }
    }
}
