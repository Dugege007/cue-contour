package io.github.dugege007.cuecontour.core

import kotlin.test.*

class BallPlaneScaleTest {
    private fun ball(x: Double,y: Double,scale: Double = 1.0,quality: Double = .8) =
        BallOutline(ImagePoint(x,y),(10+.01*x+.025*y)*scale,SurfaceKey(.0,.0,.0,.0),quality,.3)

    @Test fun foreshorteningIsNotAUnionOfTwoBallsAndTheTargetCannotConfirmItsOwnRadius() {
        val regular = listOf(ball(60.0,90.0),ball(320.0,60.0),ball(450.0,110.0),
            ball(60.0,265.0),ball(275.0,265.0),ball(415.0,270.0))
        val merged = ball(200.0,120.0,1.48)
        val small = ball(200.0,120.0,.60)
        val correct = ball(200.0,120.0)
        assertEquals(15.0,assertNotNull(BallPlaneScale.expected(merged,regular+merged)),1e-5)
        assertTrue(BallPlaneScale.consistent(correct,regular+correct))
        assertFalse(BallPlaneScale.consistent(merged,regular+merged))
        assertFalse(BallPlaneScale.consistent(small,regular+small))
        val blended = ball(200.0,120.0,1.23,.4)
        val nearby = ball(210.0,140.0,1.20,.4)
        assertFalse(BallPlaneScale.consistent(blended,regular+blended+nearby))
        assertTrue(BallPlaneScale.consistent(ball(200.0,120.0,1.10,.4),regular))
        assertNull(BallPlaneScale.expected(merged,regular.take(4)+merged))
        assertNull(BallPlaneScale.expected(merged,(1..6).map { ball(48.0,it*35.0) }))
        assertNull(BallPlaneScale.expected(ball(1300.0,27.0),regular))
        assertNull(BallPlaneScale.expected(merged,(1..6).map { ball(it*60.0,55.0+(it%2)*210.0,quality=.2) }))
    }
}
