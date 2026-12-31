package io.github.dugege007.cuecontour.core

import kotlin.math.*
import kotlin.test.*

class SpatialTrackerTest {
    private val target = NearestTable(2, 200, 0.0)
    private val key = ScanKey("sample", 1, 4)
    private val table = TableProfiles.STUDY.table
    private val tracker = SpatialTracker(key, table, target, 90)
    private val cue = TablePoint(630.0, 1640.0)
    private val heading = Vec(.5, -sqrt(.75))
    private val ball = TablePoint(630.0,700.0) + heading * 57.15
    private val aim = requireNotNull(CueAim.solve(cue,ball,ball + heading * 650.0,57.15))

    private fun ticket(n: Long, covered: Boolean = false, track: Long = 7): TableDecision.Selected? {
        val info = FrameInfo(n, 320, 240)
        val p = TableMask.polygon(info,listOf(ImagePoint(.0,.0),ImagePoint(320.0,.0),
            ImagePoint(320.0,240.0),ImagePoint(.0,240.0)))
        val mask = if (covered) p.retaining { x,y -> x !in 145..175 || y !in 104..136 } else p
        return target.observe(info, listOf(TableSight(track,"mm",DistanceBand(550.0,555.0),true,p,mask)),n)
            as? TableDecision.Selected
    }

    private fun frame(
        n: Long, behind: Double = 1000.0, lateral: Double = .0, turn: Int = 0, flip: Boolean = false,
        covered: Boolean = false, lookingDown: Boolean = false, outside: Boolean = false, oriented: Boolean = true,
        moved: Boolean = false, fitTime: Long = n, context: ScanKey = key, ready: TableDecision.Selected? = ticket(n, covered),
    ): TrackedFrame? {
        val selected = ready ?: return null
        val at = ModelPoint(cue.xMm + lateral, cue.yMm + behind, 820.0)
        val focus = cue.atHeight(28.575)
        val axis = if (lookingDown) Vec3(.0,.0,-1.0) else (focus - at).unit
        val right = if (lookingDown) Vec3(1.0,.0,.0) else Vec3(-axis.y,axis.x,.0).unit
        val down = right.cross(axis)
        val info = selected.mask.info
        val optics = CameraIntrinsics(info.copy(timestampNs = fitTime),165.0,165.0,if (outside) 452.0 else 160.0,120.0)
        val camera = PoseCamera.known(optics,at,right,down)
        val pose = PoseFit(table,camera,(0..7).toSet(),.3,.7,6)
        val display = PreviewTransform(info,FrameCrop(0,0,320,240,turn),360,720,mirror=flip)
        return tracker.observe(context,selected,pose,display,n,oriented,ballMoved=moved)
    }

    @Test
    fun signedStanceUsesCueToGhostRatherThanTargetDirectionOrPhoneRotation() {
        assertNull(frame(0))
        assertNull(frame(1))
        val pose = assertNotNull(frame(2,lateral=200.0))
        val result = pose.stance(aim,2)
        assertEquals(1000.0,assertNotNull(result.behindMm),1e-7)
        assertEquals(200.0,assertNotNull(result.lateralMm),1e-7)
        assertEquals(11.309932,assertNotNull(result.angleDeg),1e-5)
        assertTrue(result.eligible)
        var n = 2L
        for (angle in listOf(15.1,15.0,14.9,.0,-14.9,-15.0,-15.1,-30.0)) {
            for (rotation in listOf(0,270,90,180)) {
                val offset = tan(angle * PI / 180) * 2000
                val view = assertNotNull(frame(++n,2000.0,offset,rotation,rotation == 270))
                val r = view.stance(aim,n)
                assertEquals(angle,assertNotNull(r.angleDeg),1e-7)
                assertEquals(abs(angle) <= 15, r.eligible)
                val raw = assertNotNull(view.project(cue.atHeight(28.575),n))
                val ground = assertNotNull(view.project(cue.atHeight(.0),n))
                assertTrue(raw != ground)
                val ray = assertNotNull(view.ray(raw,n))
                assertTrue(assertNotNull(ray.plane(28.575)).distanceTo(cue) < 1e-7)
            }
        }
        assertFalse(assertNotNull(frame(++n,-250.0,.0)).stance(aim,n).eligible)
        assertFalse(assertNotNull(frame(++n,.0,880.0)).stance(aim,n).eligible)
        assertFalse(assertNotNull(frame(++n,25.0,lookingDown=true)).stance(aim,n).eligible)
        assertFalse(assertNotNull(frame(++n,outside=true)).stance(aim,n).eligible)
        val blocked = assertNotNull(frame(++n,covered=true))
        assertFalse(blocked.stance(aim,n).eligible)
        assertNull(blocked.project(cue.atHeight(28.575),n))
        assertNull(blocked.ray(ImagePoint(180.0,360.0),n))
    }

    @Test
    fun staleCallbackNeverReplacesNewerFrameAndOcclusionLossOrMotionHidesOldGuidance() {
        frame(0)
        frame(1)
        val old = assertNotNull(frame(2))
        val third = assertNotNull(ticket(3))
        assertFalse(old.valid(3))
        val latest = assertNotNull(frame(3,ready=third))
        assertNull(frame(3,ready=third))
        assertNull(frame(3,context=key.copy(layout=2),moved=true,ready=third))
        assertSame(latest,tracker.active(3))
        assertNull(frame(4,fitTime=2))
        assertFalse(latest.valid(4))
        assertNull(frame(5))
        val recovered = assertNotNull(frame(6))
        assertNull(frame(7,oriented=false))
        assertFalse(recovered.valid(7))
        assertNull(frame(8))
        val exposed = assertNotNull(frame(9))
        assertTrue(exposed.valid(99))
        assertFalse(exposed.valid(100))
        assertNull(frame(101))
        assertNotNull(frame(102))
        assertNull(frame(103,moved=true))
        assertNull(tracker.active(103))
        for (n in 104L..107L) assertNull(frame(n))
    }

    @Test
    fun aDifferentNearestTableAndAnExpiredEpochCannotReuseThisLayout() {
        frame(1)
        frame(2)
        val first = assertNotNull(frame(3))
        assertNull(ticket(4,track=2))
        assertFalse(first.valid(4))
        assertNull(frame(5,ready=ticket(5,track=2)))
        assertNull(ticket(6))
        val back = assertNotNull(ticket(7))
        assertNotEquals(key.targetEpoch,back.epoch)
        assertNull(frame(7,ready=back))
        assertNull(tracker.active(7))
    }
}
