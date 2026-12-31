package io.github.dugege007.cuecontour.core

import kotlin.math.*
import kotlin.test.*

class ScanSurveyTest {
    private val key = ScanKey("test",7,1)
    private val table = TableProfiles.STUDY.table
    private val completion = ScanCompletion()
    private var survey = ScanSurvey.first(key,table,completion)
    private val missing = PocketId.MIDDLE_RIGHT
    private val rails = RailId.entries.toSet()
    private val pockets = PocketId.entries.toSet()
    private val zones = TableZone.entries.toSet()
    private var stamp = 0L
    private fun frame(
        degrees: Int, blocked: ((Int,Int) -> Boolean)? = null, angle: Int = 0, mirror: Boolean = false,
    ): TrackedFrame {
        val info = FrameInfo(++stamp * 33_000_000,960,1080)
        val k = CameraIntrinsics(info,820.0,820.0,480.0,540.0)
        val a = degrees*PI/180
        val eye = ModelPoint(630+660*cos(a),1270+660*sin(a),3200.0)
        val pose = PoseCamera.known(k,eye,Vec3(1.0,.0,.0),Vec3(.0,1.0,.0))
        val display = PreviewTransform(info,FrameCrop(0,0,960,1080,angle),480,540,mirror=mirror)
        val full = TableMask.polygon(info,listOf(ImagePoint(.0,.0),ImagePoint(960.0,.0),
            ImagePoint(960.0,1080.0),ImagePoint(.0,1080.0)))
        val mask = if (blocked == null) full else full.retaining { x,y -> !blocked(x,y) }
        return TrackedFrame(key,table,pose,display,mask) { it-info.timestampNs in 0..80_000_000L }
    }

    private fun ball(f: TrackedFrame, at: TablePoint = TablePoint(480.0,1300.0)) =
        BallObservation(requireNotNull(f.camera.project(at.atHeight(table.ballDiameterMm/2))),BallKind.CUE,1.0)

    private fun checks(f: TrackedFrame) = ScanChecks(key,f.camera.info,true,true,rails,pockets)
    private fun inspect(
        f: TrackedFrame, checks: ScanChecks? = checks(f), seen: Set<TableZone> = zones,
        expected: ViewDecision = ViewDecision.ACCEPTED,
    ): SurveyFrame {
        val result = survey.observe(f,f.stampNs,f.camera.info,listOf(ball(f)),seen,1.0,checks=checks)
        assertEquals(expected,result)
        return assertNotNull(survey.current(f,f.stampNs))
    }

    @Test
    fun fourStepsAndLostPoseDoNotReplayCompletionOrReuseAStaleDraft() {
        val one = frame(0)
        val aligned = inspect(one,checks(one).copy(rails=emptySet(),pockets=emptySet()))
        assertFalse(aligned.ready)
        assertTrue(aligned.rails.isEmpty())
        for (dir in listOf(40,80)) {
            val f = frame(dir)
            val partial = inspect(f,checks(f).copy(pockets=pockets-missing))
            assertEquals(5,partial.pockets.size)
            assertFalse(partial.ready)
            assertNull(partial.completedNs)
        }
        assertFalse(aligned.valid(one.stampNs))
        val repeated = inspect(frame(84),expected=ViewDecision.REPEATED)
        assertFalse(repeated.ready)
        assertEquals(5,repeated.pockets.size)
        val done = inspect(frame(120))
        assertTrue(done.ready)
        assertEquals(done.frame.stampNs,done.completedNs)
        assertFalse(done.valid(done.frame.stampNs+80_000_001))
        val held = inspect(frame(122),expected=ViewDecision.REPEATED)
        assertEquals(done.completedNs,held.completedNs)
        survey.realign()
        assertFalse(held.valid(held.frame.stampNs))
        val again = inspect(frame(160))
        assertTrue(again.ready)
        assertNull(again.completedNs)
        survey.stop()
        assertFalse(again.valid(again.frame.stampNs))
        survey = ScanSurvey.first(key,table,completion)
        for (x in listOf(0,35)) inspect(frame(x))
        val resumed = inspect(frame(70))
        assertTrue(resumed.ready)
        assertNull(resumed.completedNs)
        survey = ScanSurvey.first(key,table)
        for (x in listOf(0,35)) inspect(frame(x))
        assertNotNull(inspect(frame(70)).completedNs)
    }

    @Test
    fun noChecksNoScaleUnknownZonesObstructionConflictAndMovementAllBlockCompletion() {
        inspect(frame(0),null)
        val corner = TableZone.TOP_RIGHT
        for (dir in listOf(40,80)) {
            val f = frame(dir)
            val current = inspect(f,checks(f).copy(measured=false),zones-corner)
            assertFalse(current.ready)
            assertEquals(setOf(corner),current.missing)
        }
        val obstruction = frame(120)
        assertFalse(inspect(obstruction,checks(obstruction).copy(blocked=setOf(corner))).ready)
        assertFalse(inspect(frame(120),expected=ViewDecision.REPEATED).ready)
        val uncertain = frame(155)
        assertFalse(inspect(uncertain,checks(uncertain).copy(unresolved=true)).ready)
        val ready = inspect(frame(195))
        assertTrue(ready.ready)
        assertNotNull(ready.completedNs)
        val changed = frame(240)
        val reopened = inspect(changed,checks(changed).copy(changedPockets=setOf(missing),
            changedRails=setOf(RailId.TOP)))
        assertFalse(reopened.ready)
        assertFalse(ready.valid(ready.frame.stampNs))
        assertNull(reopened.pockets[missing])
        assertNull(reopened.rails[RailId.TOP])
        val next = inspect(frame(280))
        assertTrue(next.ready)
        assertNull(next.completedNs)
        val moved = frame(300)
        assertEquals(ViewDecision.MOVED,survey.observe(moved,moved.stampNs,moved.camera.info,
            emptyList(),zones,1.0,checks=checks(moved).copy(stationary=false)))
        assertNull(survey.current(moved,moved.stampNs))
        assertTrue(survey.report().invalidated)
        assertFalse(next.valid(next.frame.stampNs))
    }

    @Test
    fun aCoveredPocketAndRailAreNotCreditedEvenOnAnOtherwiseValidAngle() {
        val f = frame(0,blocked={ x,y -> x in 468..486 && y in 120..550 })
        val partial = inspect(f)
        assertFalse(missing in partial.pockets)
        assertFalse(RailId.RIGHT_TOP in partial.rails)
        assertTrue(RailId.LEFT_TOP in partial.rails)
        val next = frame(55)
        fun stale(c: ScanChecks) {
            assertEquals(ViewDecision.STALE,survey.observe(next,next.stampNs,next.camera.info,listOf(ball(next)),
                zones,1.0,checks=c))
        }
        stale(checks(f))
        stale(checks(next).copy(key=key.copy(targetEpoch=8)))
        assertEquals(1,survey.report().acceptedViews)
        val good = inspect(next)
        assertTrue(missing in good.pockets)
        assertEquals(2,good.fusion.acceptedViews)
        val other = frame(100)
        assertEquals(ViewDecision.CONFLICT,survey.observe(other,other.stampNs,other.camera.info,
            listOf(ball(other,TablePoint(970.0,1840.0))),zones,1.0,checks=checks(other)))
        assertFalse(assertNotNull(survey.current(other,other.stampNs)).ready)
    }

    @Test
    fun maskedLineStopsOnBothSidesOfASinglePixelHoleAndNeverPaintsOverABall() {
        for (turn in listOf(0,90,180,270)) {
            val f = frame(0,blocked={ x,_ -> x == 400 },angle=turn,mirror=turn == 90)
            val a = ModelPoint(.0,1270.0,.0)
            val b = ModelPoint(1260.0,1270.0,.0)
            val center = TablePoint(620.0,1270.0)
            val ink = FrameInk(f,listOf(center))
            val lines = ink.projected(a,b,2.0,f.stampNs)
            assertEquals(3,lines.size)
            for (line in lines) for (i in 0..32) {
                val t = i/32.0
                val screen = ImagePoint(line.from.xPx*(1-t)+line.to.xPx*t,line.from.yPx*(1-t)+line.to.yPx*t)
                val raw = assertNotNull(f.preview.raw(screen))
                assertTrue(abs(raw.xPx-400) > 3)
                assertNull(f.camera.ray(raw).sphere(center.atHeight(28.575),28.575))
            }
            assertTrue(ink.projected(a,b,2.0,f.stampNs+100_000_000).isEmpty())
            val hidden = requireNotNull(f.camera.ray(ImagePoint(400.5,540.0)).plane(.0))
            assertNull(ink.direction(hidden.atHeight(.0),f.stampNs))
            assertNotNull(ink.direction(ModelPoint(4000.0,1000.0,.0),f.stampNs))
        }
    }
}
