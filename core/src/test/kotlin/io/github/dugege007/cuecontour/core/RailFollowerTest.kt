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
        empty: Boolean = false, changedFocal: Boolean = false, opposite: Boolean = false, coverRows: Int = 0,
        exterior: Int? = null,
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
            val covered = it % 720 >= 627 && it / 720 in 300 until (300 + coverRows)
            when {
                exterior != null && it % 720 in 642..649 && it / 720 < 630 -> exterior
                !empty && !covered && rim.contains(it % 720,it / 720) -> 0xff45b899.toInt()
                else -> 0xff873916.toInt()
            }
        }
        val start = if (seed) CameraCalibration.fit(table,info,corners(.0,.0),1200.0) else null
        return follower.follow(if (opposite) key.copy(layout=11) else key,selected,time,TablePhoto(info,pixels),k,start)
    }

    @Test
    fun aShortObstructionAtTheForeshortenedEndDoesNotGetHalfTheVotes() {
        val info = FrameInfo(12,1220,900)
        val mask = TableMask.polygon(info,listOf(
            ImagePoint(.0,.0),ImagePoint(1220.0,.0),ImagePoint(1220.0,900.0),ImagePoint(.0,900.0)))
        val sight = TableSight(1,"mm",DistanceBand(500.0,540.0),true,mask,mask)
        observe(11,.0)
        val selected = assertIs<TableDecision.Selected>(nearest.observe(info,listOf(sight),12))
        val k = CameraIntrinsics(info,830.0,830.0,610.0,450.0)
        fun pixel(x: Double, y: Double, z: Double): ImagePoint {
            val r = .92
            val s = sqrt(1-r*r)
            val depth = 2425-r*(y-1270)-s*z
            return ImagePoint(610+830*(x-630)/depth,450+830*(s*(y-1270)-r*z)/depth)
        }
        fun corners(d: Double, z: Double) = listOf(
            pixel(-d,-d,z),pixel(1260+d,-d,z),pixel(1260+d,2540+d,z),pixel(-d,2540+d,z))
        val rim = TableMask.polygon(info,corners(44.0,42.0))
        val pixels = IntArray(1220*900) {
            val x = it%1220
            val y = it/1220
            val obscured = y < 423 && x > 610 && !rim.contains(x+18,y)
            if (rim.contains(x,y) && !obscured) 0xff45b899.toInt() else 0xff873916.toInt()
        }
        val start = assertNotNull(CameraCalibration.fit(table,info,corners(.0,.0),830.0))
        val result = assertNotNull(follower.follow(key,selected,12,TablePhoto(info,pixels),k,start))
        val center = assertNotNull(result.camera.project(ModelPoint(630.0,1270.0,28.575)))
        assertEquals(610.0,center.xPx,1.0)
        assertEquals(pixel(630.0,1270.0,28.575).yPx,center.yPx,1.0)
    }

    @Test
    fun anExteriorStripCannotHideTheClothBoundaryOnTheSameRay() {
        observe(1,.0)
        assertNotNull(observe(2,.0,seed=true))
        for ((index,color) in listOf(0xff2268a2.toInt(),0xff45b899.toInt()).withIndex()) {
            val result = assertNotNull(observe(3L+index,.0,exterior=color))
            val center = assertNotNull(result.camera.project(ModelPoint(630.0,1270.0,28.575)))
            assertEquals(360.0,center.xPx,1.0)
        }
    }

    @Test
    fun aReflectionAcrossAThirdOfTheSamplesCannotSupplyTheSlopeForTheWholeRail() {
        val trueEdge = List(36) { i ->
            val x = .1 + .8 * i / 35
            Vec(x, -5 + 13*x + .24*sin(i.toDouble()))
        }
        fun reflection(i: Int) = trueEdge[i].copy(y = -62 + 80 * trueEdge[i].x)
        for (start in 0..8) {
            val affected = start until start + 12
            val mixed = trueEdge.mapIndexed { i,h -> if (i in affected) reflection(i) else h }
            val matched = assertNotNull(edgeConsensus(mixed))
            assertEquals((0..35).filter { it !in affected },matched)
        }
        assertNull(edgeConsensus(trueEdge.mapIndexed { i,h -> if (i in 0..17) reflection(i) else h }))
    }

    @Test
    fun aCompromiseLineWithAnInlierMajorityStillLosesToTheLongCleanSegment() {
        for (bad in 7..12) {
            val hits = List(36) { i ->
                Vec(.028 + .02*i, if (i < bad) 10 - .65*i else .6 * sin(i*4.0))
            }
            assertEquals((bad..35).toList(),edgeConsensus(hits))
        }
    }

    @Test
    fun smallObjectOnOneSeamDoesNotHideOtherIndependentChecksButMajorDamageStillStops() {
        observe(1,.0)
        assertNotNull(observe(2,.0,seed=true))
        val partial = assertNotNull(observe(3,.0,coverRows=185))
        assertTrue(partial.rejectedChecks > 0)
        assertTrue(partial.checkP95Px > 4) // 原始分布不能因剔除坏点而消失。
        val center = assertNotNull(partial.camera.project(ModelPoint(630.0,1270.0,28.575)))
        assertEquals(360.0,center.xPx,1.0)
        assertEquals(660.0,center.yPx,1.0)
        assertNull(observe(4,.0,coverRows=680))
        assertNull(observe(5,.0))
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
