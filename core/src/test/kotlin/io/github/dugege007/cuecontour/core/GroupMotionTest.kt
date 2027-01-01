package io.github.dugege007.cuecontour.core

import kotlin.test.*

class GroupMotionTest {
    private fun sample(x: Double,y: Double, dx: Double = .0) =
        GroupMotion.Match(ImagePoint(x,y),ImagePoint(1.03*x+.06*y+2+dx, .95*y-.03*x+8),12.0,1.01)

    @Test fun localFlowAccountsForTurnAndScaleWithoutExtrapolatingAcrossTheFrame() {
        val points = listOf(sample(100.0,100.0),sample(200.0,100.0),sample(300.0,100.0),
            sample(100.0,200.0),sample(200.0,200.0),sample(300.0,200.0))
        val model = assertNotNull(GroupMotion.fit(points))
        val d = assertNotNull(model.displacement(ImagePoint(170.0,180.0)))
        assertEquals(17.9,d.x,1e-6)
        assertEquals(-6.1,d.y,1e-6)
        assertNull(model.displacement(ImagePoint(720.0,200.0)))
        assertNull(GroupMotion.fit(points.take(4)))
        assertNull(GroupMotion.fit((1..7).map { sample(100.0,it*50.0) }))
        assertNull(GroupMotion.fit(points+sample(200.0,156.0,200.0)))
    }
}
