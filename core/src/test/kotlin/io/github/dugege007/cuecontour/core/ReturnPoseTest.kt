package io.github.dugege007.cuecontour.core

import kotlin.test.*

class ReturnPoseTest {
    private val fitter = PoseFitter(3.0)

    private inner class PairCase(
        val direction: TableDirection = TableDirection.SAME,
        skip: Boolean = false, storedWidth: Double = 1260.0,
    ) {
        val live = VisitFixture()
        private val saved = VisitFixture(surveyedShape(storedWidth)).save("same",62)
        val table = requireNotNull(saved.shape.calibrationSpec(saved.revision))
        private val first = live.observe(62,810,direction)
        val view = run {
            if (skip) assertNull(live.frame(62,500,direction,badCheck=true))
            live.observe(62,-810,direction)
        }
        val match = live.search.compare(listOf(saved),first,view,live.now)
        val ticket = view.ticket
        val preview = PreviewTransform(ticket.mask.info,FrameCrop(0,0,1080,1120,0),540,560)
        init {
            assertEquals(RevisitStatus.DISTINCT,match.status)
            assertEquals(direction,match.direction)
        }
        fun tracker(target: TableSpec = table, lifetime: Long = 100, stable: Int = 2) =
            SpatialTracker(live.key,target,live.nearest,lifetime,stable)
        fun solve(v: LandmarkReader.View = view, order: TableDirection = direction, spec: TableSpec = table): PoseFit? {
            fun aligned(points: List<PoseAnchor>) = points.map { it.copy(at=order.point(it.at,spec)) }
            return fitter.fit(spec,v.fit.camera.optics,aligned(v.samples),aligned(v.checks))
        }
    }

    @Test
    fun onlyTheCurrentPoseIsDeliveredIncludingTheOppositeDirection() {
        for (order in listOf(TableDirection.SAME,TableDirection.TURNED)) with(PairCase(order)) {
            val target = tracker()
            val pose = assertNotNull(solve())
            val frame = assertNotNull(target.beginReturn(match,ticket,pose,preview,live.now,fitter))
            assertSame(pose.camera,frame.camera)
            assertEquals(live.now,frame.stampNs)
            assertEquals(if (order.flipX) 1440.0 else -180.0,frame.camera.eye.x,1e-4)
            assertEquals(-1L,frame.predecessorNs)
            assertNull(target.beginReturn(match,ticket,pose,preview,live.now,fitter))
            live.nearest.pause()
            assertFalse(frame.valid(live.now))
        }
    }

    @Test
    fun aGapExpiredFirstViewOrInexactSizeStartsOrdinaryStabilization() {
        val cases = listOf(PairCase(skip=true) to 0L,PairCase(storedWidth=1261.0) to 0L,PairCase() to 1L)
        for ((case,delayed) in cases) with(case) {
            val tracker = tracker(lifetime=if (delayed == 0L) 100 else 1)
            val pose = assertNotNull(solve())
            assertNull(tracker.beginReturn(match,ticket,pose,preview,live.now+delayed,fitter))
            val third = live.observe(62,-760)
            val crop = PreviewTransform(third.ticket.mask.info,preview.crop,540,560)
            assertNotNull(tracker.observe(live.key,third.ticket,assertNotNull(solve(third)),crop,live.now,true))
        }
    }

    @Test
    fun aPairCannotReplaceMoreThanOneFrameOrCrossARevisionSourceOrRealignment() {
        val other = PairCase()
        with(PairCase(TableDirection.TURNED)) {
            val pose = assertNotNull(solve())
            assertNull(tracker(stable=3).beginReturn(match,ticket,pose,preview,live.now,fitter))
            assertNull(tracker().beginReturn(other.match,ticket,pose,preview,live.now,fitter))
            assertNull(tracker().beginReturn(match,ticket,solve(order=TableDirection.SAME),preview,live.now,fitter))
            val wrong = TableSpec(table.widthMm,table.heightMm,table.ballDiameterMm,table.pockets,"old")
            assertNull(tracker(wrong).beginReturn(match,ticket,solve(spec=wrong),preview,live.now,fitter))
            val paused = tracker()
            paused.pause()
            assertNull(paused.beginReturn(match,ticket,pose,preview,live.now,fitter))
            assertNull(tracker().beginReturn(match,ticket,null,preview,live.now,fitter))
            live.observe(62,-700,direction)
            assertNull(tracker().beginReturn(match,ticket,pose,preview,live.now,fitter))
        }
    }
}
