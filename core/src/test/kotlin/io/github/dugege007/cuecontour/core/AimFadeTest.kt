package io.github.dugege007.cuecontour.core

import kotlin.test.*

class AimFadeTest {
    @Test
    fun stableFifteenDegreesFadeReversesFromCurrentLevelAndRollDoesNotRestart() {
        val fade = AimFade()
        fun tick(frameMs: Long, angle: Double, nowMs: Long = frameMs, visible: Boolean = true) =
            fade.sample(StanceSample(frameMs*1_000_000,true,visible,null,null,angle),nowMs*1_000_000)
        assertEquals(.0,tick(10,15.0))
        assertEquals(.0,tick(10,15.0,80))
        assertEquals(.0,tick(90,-15.0))
        assertEquals(.5,tick(210,.0),1e-9)
        assertEquals(1.0,tick(330,15.01),1e-9)
        assertEquals(1.0,tick(370,14.99))
        assertEquals(1.0,tick(380,15.01))
        assertEquals(1.0,tick(400,15.01))
        assertEquals(.5,tick(510,14.99,530),1e-9)
        assertEquals(.5,tick(530,15.0),1e-9)
        assertEquals(.75,tick(650,.0),1e-9)
        assertEquals(1.0,tick(770,.0))
        assertEquals(.0,tick(790,.0,visible=false))
        assertEquals(.0,tick(810,.0))
        assertEquals(.0,tick(830,.0))
        assertEquals(1.0,tick(1070,16.0))
        assertEquals(1.0,tick(1080,16.0))
        assertEquals(.0,tick(1340,16.0))
    }

    @Test
    fun reducedMotionStillRequiresTwoFramesAndEveryInvalidationClearsImmediately() {
        val fade = AimFade()
        val good = StanceSample(2,true,true,400.0,.0,.0)
        assertEquals(.0,fade.sample(good,3,true))
        assertEquals(1.0,fade.sample(good.copy(timestampNs=4),5,true))
        assertEquals(.0,fade.sample(null,6))
        assertEquals(.0,fade.sample(good.copy(timestampNs=8),7))
        assertEquals(.0,fade.sample(good.copy(timestampNs=9),10,true))
        assertEquals(1.0,fade.sample(good.copy(timestampNs=10),11,true))
        assertEquals(.0,fade.sample(good.copy(tracking=false),12))
        assertEquals(.0,fade.sample(good.copy(timestampNs=20),20,true))
        assertEquals(.0,fade.sample(good,19,true))
    }
}
