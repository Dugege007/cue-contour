package io.github.dugege007.cuecontour.core

import kotlin.math.*
import kotlin.test.*

class CueAimTest {
    @Test
    fun obliqueAxesAndBothCutsHaveConsistentSignedOffsetAndContact() {
        for (heading in listOf(0.0, .23, 1.04, 1.92, 3.85, 4.21, 5.44)) {
            val cue = TablePoint(250.0, 400.0)
            val axis = Vec(cos(heading), sin(heading))
            val ghost = cue + axis * 250.0
            for (sign in -1..1) {
                val outgoing = axis.ray(sign * PI / 6)
                val target = ghost + outgoing * 57.15
                val aim = assertNotNull(CueAim.solve(cue, target, target + outgoing * 520.0, 57.15))
                assertEquals(sign * .5, aim.signedOffset, 1e-8)
                assertEquals(1 - abs(sign) * .5, aim.thickness, 1e-8)
                assertEquals(sign * .25, aim.contactOffset, 1e-8)
                assertEquals(aim.contactOffset, (aim.contact - ghost).dot(axis.right) / 57.15, 1e-8)
                assertEquals(0.0, aim.ghost.distanceTo(ghost), 1e-8)
            }
        }
    }

    @Test
    fun ribbonStartsAtCueCircleAndFadesAtTheSameGhost() {
        val aim = assertNotNull(CueAim.solve(
            TablePoint(20.0, 20.0), TablePoint(225.0, 225.0), TablePoint(300.0, 300.0), 57.15,
        ))
        val vertices = aim.ribbon(57.15 / 2)
        val axis = (aim.ghost - aim.cue).unit
        for (p in vertices.dropLast(2)) {
            assertEquals(57.15 / 2, p.distanceTo(aim.cue), 1e-7)
            assertTrue((p - aim.cue).dot(axis) <= 1e-8)
        }
        val (a, b) = vertices.takeLast(2)
        assertEquals(57.15, a.distanceTo(b), 1e-7)
        assertEquals(0.0, (a - aim.ghost).dot(axis), 1e-7)
        assertEquals(.44, ribbonAlpha(-.3))
        assertEquals(.22, ribbonAlpha(.5))
        assertEquals(.0, ribbonAlpha(1.1))
    }

    @Test
    fun noProjectionForDegenerateOrReverseCollision() {
        val t = TablePoint(100.0, 0.0)
        val c = TablePoint(50.0, 0.0)
        assertNull(CueAim.solve(c, t, t, 50.0))
        assertNull(CueAim.solve(c, t, TablePoint(250.0, 0.0), 50.0))
        assertNull(CueAim.solve(c, t, c, 50.0))
    }
}
