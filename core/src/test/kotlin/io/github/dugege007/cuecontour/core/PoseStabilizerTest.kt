package io.github.dugege007.cuecontour.core

import kotlin.math.*
import kotlin.test.*

class PoseStabilizerTest {
    private val table = TableProfiles.STUDY.table
    private val filter = PoseStabilizer(table)
    private val target = ModelPoint(180.0,2000.0,28.575)

    private fun camera(i: Int, offsetMm: Double = .0): PoseCamera {
        val info = FrameInfo(i*40_000_000L,800,600)
        return PoseCamera.known(CameraIntrinsics(info,640.0,640.0,400.0,300.0),
            ModelPoint(630.0+offsetMm,3700.0,1000.0),Vec3(1.0,.0,.0),Vec3(.0,sin(.42),-cos(.42)))
    }

    private fun error(a: PoseCamera,b: PoseCamera): Double {
        val p = assertNotNull(a.project(target))
        val q = assertNotNull(b.project(target))
        return hypot(p.xPx-q.xPx,p.yPx-q.yPx)
    }

    @Test
    fun stationaryNoiseFallsButAChangeOfDirectionDoesNotCostAFrame() {
        val reference = camera(0)
        var prior = reference
        var raw = .0
        var stabilized = .0
        for (i in 1..48) {
            val measured = camera(i,if (i%2 == 0) 1.7 else -1.7)
            prior = filter.follow(prior,null,measured)
            assertEquals(measured.info,prior.info)
            raw += error(reference,measured).pow(2)
            stabilized += error(reference,prior).pow(2)
            assertTrue(error(measured,prior) < 1)
        }
        assertTrue(sqrt(stabilized/raw) < .3)
        val right = camera(49,80.0)
        val left = camera(50,-60.0)
        assertSame(right,filter.follow(prior,null,right))
        assertSame(left,filter.follow(right,null,left))
    }

    @Test
    fun rotationPredictionIsTheReferenceAndLongIntervalsDoNotSmooth() {
        val old = camera(1)
        val turn = Vec3(.0,.04,.0)
        val predicted = old.predict(camera(2).optics,turn)
        val measured = camera(2,1.0).predict(predicted.optics,turn)
        assertTrue(error(old,predicted)>15)
        val output = filter.follow(old,predicted,measured)
        assertTrue(error(predicted,output) < error(predicted,measured)*.5)
        val fresh = camera(24,1.0)
        assertSame(fresh,filter.follow(old,null,fresh))
    }
}
