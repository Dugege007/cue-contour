package io.github.dugege007.cuecontour.core

import kotlin.math.*
import kotlin.test.*

class ShoulderPreviewTest {
    private val geometry = TableProfiles.STUDY.geometry
    private val side = geometry.pockets.getValue(PocketId.MIDDLE_RIGHT)
    private val x = 250 * tan(25.0 * PI / 180)
    private val t = side.world(x, -250.0)

    @Test
    fun zeroInterceptIsOneLiningContactNotAGap() {
        val a = atan2(-x, 250.0)
        val hit = assertNotNull(side.singleShoulder(t, a))
        assertEquals(-1, hit.side)
        val q = side.local(hit.contact)
        assertEquals(-43.016502, q.x, .00001)
        assertEquals(30.218577, q.y, .00001)
        assertEquals(-9.206817, side.local(hit.exit).x, .00001)
        assertEquals(28.575, hit.impactCenter.distanceTo(hit.contact), 1e-7)
        assertEquals(16.920603, side.halfExit, .00001)
        val direct = assertNotNull(side.directWindow(t))
        assertNull(side.singleShoulder(t, direct.middle))
        val both = side.shoulderBands(t)
        assertEquals(2, both.size)
        fun b(a: Double) = x + 250 * tan(a)
        val (left, right) = both
        assertEquals(-7.923, b(left.window.from), .001)
        assertEquals(4.582, b(left.window.to), .001)
        assertEquals(21.433, b(right.window.from), .001)
        assertEquals(22.403, b(right.window.to), .001)
        assertTrue(a in left.window)
        assertEquals(direct.from, left.window.to, 1e-7)
        assertEquals(direct.to, right.window.from, 1e-7)
        assertTrue(hit.arcLengthMm in left.arcRangeMm)
        assertTrue(side.shoulderBands(t, .45) != both)
        assertEquals(direct, side.directWindow(t))
    }

    @Test
    fun mirroredCenterAndCornerTrialsStayOutsideDirectRanges() {
        var checked = 0
        for (p in geometry.pockets.values) {
            for (degrees in listOf(0, 12, 25, 33)) {
                val lateral = 250 * tan(degrees * PI / 180)
                val target = p.world(lateral, -250.0)
                val other = p.world(-lateral, -250.0)
                val window = p.directWindow(target)
                val left = p.shoulderBands(target)
                val right = p.shoulderBands(other).reversed()
                assertEquals(left.size, right.size)
                for ((a, b) in left.zip(right)) {
                    assertEquals(a.window.from, -b.window.to, 1e-7)
                    assertEquals(a.window.to, -b.window.from, 1e-7)
                    assertEquals(-a.sample.side, b.sample.side)
                    assertTrue(a.arcRangeMm.start >= 0 && a.arcRangeMm.endInclusive >= a.arcRangeMm.start)
                    assertTrue(window == null || a.window.middle !in window)
                    for (i in 1..9) {
                        val v = a.window.from + a.window.width * i / 10
                        val hit = assertNotNull(p.singleShoulder(target, v))
                        val (u, depth) = p.local(hit.exit)
                        assertTrue(abs(u) < p.halfExit)
                        assertEquals(48.0, depth, 1e-7)
                        assertEquals(28.575, hit.impactCenter.distanceTo(hit.contact), 1e-7)
                        checked++
                    }
                }
            }
        }
        assertTrue(checked >= 250)
    }

    @Test
    fun widerThroatsAndDifferentRadiiAreRecomputed() {
        for (w in listOf(64.0, 84.0, 104.0)) {
            val original = geometry.table
            val pockets = original.pockets.mapValues { it.value.copy(openingMm = w) }
            val table = TableSpec(1260.0, 2540.0, 57.15, pockets)
            val fixture = TableGeometry(table, "synthetic")
            for (p in fixture.pockets.values) {
                val cone = assertNotNull(p.directWindow(p.world(0.0, -500.0)))
                assertEquals(0.0, cone.middle, 1e-9)
                assertEquals((w - 57.15) / 2, p.halfSpan(p.nose.c), 1e-6)
                if (w == 64.0 && !p.corner) {
                    assertNull(p.directWindow(p.world(-250 * tan(38 * PI / 180), -250.0)))
                }
                val p2 = TableGeometry(table, "synthetic", noseRadiusMm = 24.0).pockets.getValue(p.id)
                assertNotEquals(cone, p2.directWindow(p.world(0.0, -500.0)))
                if (!p.corner) assertNull(p.directWindow(p.world(300.0, -28.575)))
            }
        }
    }

    @Test
    fun previewNeverMovesTheDirectAimAndRejectsStalePlan() {
        val d = side.forward.ray(assertNotNull(side.directWindow(t)).middle)
        val balls = listOf(Ball("c", BallKind.CUE, t - d * 450.0), Ball("t", BallKind.SOLID, t))
        val analysis = DirectPlanner.analyze(ConfirmedLayout(geometry.table, balls), BallGroup.SOLID)
        val plan = analysis.plans.single { it.pocketId == side.id }
        assertEquals(2, analysis.shoulderPreview(plan).size)
        assertEquals(side.directWindow(t), plan.window)
        assertTrue(analysis.shoulderPreview(plan.copy(targetBallId = "absent")).isEmpty())
    }
}
