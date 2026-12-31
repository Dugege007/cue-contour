package io.github.dugege007.cuecontour.core

import kotlin.math.*
import kotlin.test.*

class RailFollowerTest {
    private val table = TableProfiles.STUDY.table
    private val key = ScanKey("isolated",1,2)
    private val nearest = NearestTable(2,100,.0)
    private val follower = RailFollower(nearest,key,table,RailBand(44.0,42.0),40)

    private fun observe(
        time: Long, shift: Double, seed: Boolean = false, blocked: Boolean = false,
        empty: Boolean = false, changedFocal: Boolean = false, opposite: Boolean = false,
    ): RailEstimate? {
        val info = FrameInfo(time,720,1320)
        val mask = TableMask.polygon(info, listOf(
            ImagePoint(.0,.0),ImagePoint(720.0,.0),ImagePoint(720.0,1320.0),ImagePoint(.0,1320.0)))
        val visible = if (blocked) mask.retaining { x,_ -> x > 180 } else mask
        val selected = nearest.observe(info,listOf(
            TableSight(1,"mm",DistanceBand(500.0, 540.0),true,mask,visible),
        ),time) as? TableDecision.Selected ?: return null
        val k = CameraIntrinsics(info,if (changedFocal) 1210.0 else 1200.0,1200.0,360.0,660.0)
        fun corners(d: Double, z: Double) = listOf(
            -d to -d, (1260+d) to -d, (1260+d) to (2540+d), -d to (2540+d),
        ).map { (x,y) -> ImagePoint(360 + (x-630-shift)*1200 / (3000-z), 660 + (y-1270)*1200 / (3000-z)) }
        val rim = TableMask.polygon(info,corners(44.0,42.0))
        val pixels = IntArray(720 * 1320) {
            if (!empty && rim.contains(it % 720,it / 720)) 0xff45b899.toInt() else 0xff873916.toInt()
        }
        val start = if (seed) CameraCalibration.fit(table,info,corners(.0,.0),1200.0) else null
        return follower.follow(if (opposite) key.copy(layout=11) else key,selected,time,TablePhoto(info,pixels),k,start)
    }

    @Test
    fun fitsMotionFromPixelsStopsAtHiddenEdgeAndRequiresAnExplicitFreshSeed() {
        assertNull(observe(10,.0))
        val first = assertNotNull(observe(11,.0,seed=true))
        assertTrue(first.checkP95Px < 2)
        val next = assertNotNull(observe(12,31.0))
        val mark = assertNotNull(next.camera.project(ModelPoint(630.0,1270.0,28.575)))
        assertEquals(360 - 31*1200 / (3000 - 28.575),mark.xPx,1.0)
        assertNull(observe(13,33.0,blocked=true))
        assertNull(observe(14,33.0))
        assertNotNull(observe(15,32.0,seed=true))
        assertNull(observe(16,32.0,empty=true))
        assertNull(observe(17,32.0))
        assertNotNull(observe(18,32.0,seed=true))
        assertNull(observe(19,32.0,changedFocal=true))
        assertNull(observe(20,32.0,seed=true,opposite=true))
        assertNull(observe(21,32.0))
        assertNotNull(observe(22,32.0,seed=true))
        assertNull(observe(70,32.0))
    }
}
