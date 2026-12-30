package io.github.dugege007.cuecontour.core

import kotlin.math.*
import kotlin.test.*

class TableGeometryTest {
    private val model = TableProfiles.STUDY.geometry
    private val table = model.table

    @Test
    fun trueSizeAndSixIndependentFramesOnBothVariants() {
        for (profile in TableProfiles.entries) {
            val geometry = profile.geometry
            val t = geometry.table
            assertEquals(profile, TableProfiles.forTable(t))
            assertEquals(6, geometry.pockets.size)
            assertEquals(6, geometry.cushions.size)
            assertEquals(28.575, geometry.sectionHeightMm, 1e-12)
            for (p in geometry.pockets.values) {
                val origin = p.reference.entry
                val center = TablePoint(t.widthMm / 2, t.heightMm / 2)
                assertTrue(p.local(center).y < 0)
                val q = p.local(p.world(-70.1, 43.7))
                assertEquals(-70.1, q.x, 1e-9)
                assertEquals(43.7, q.y, 1e-9)
                assertEquals(if (p.corner) 84.0 else if (t.widthMm == 1260.0) 86.0 else 87.0, p.reference.openingMm)
                assertEquals(if (p.forward.x < 0) 0.0 else t.widthMm, origin.xMm)
                assertEquals(if (!p.corner) 1270.0 else if (p.forward.y > 0) 2540.0 else 0.0, origin.yMm)
                assertEquals((p.reference.openingMm - t.ballDiameterMm) / 2,
                    p.halfSpan(p.nose.c), 1e-9)
                assertEquals(p.halfExit, p.halfSpan(p.gate), 1e-8)
            }
            val starts = geometry.cushions.flatMap { listOf(it.a, it.b) }.toSet()
            assertEquals(12, starts.size)
            for (point in starts) {
                assertTrue(minOf(abs(point.xMm), abs(point.yMm),
                    abs(t.widthMm - point.xMm), abs(t.heightMm - point.yMm)) < 1e-7)
            }
        }
    }

    @Test
    fun arcsTangentAtJoinBeforeAndAfterRadiusOffset() {
        for (p in model.pockets.values) {
            val a = p.nose
            val b = p.lining
            for (offset in listOf(0.0, 28.575)) {
                assertTrue((a.at(a.end, offset) - b.at(b.start, offset)).length < 1e-8)
                assertTrue((a.tangent(a.end) - b.tangent(b.start)).length < 1e-8)
                val point = a.at(a.start, offset)
                if (p.corner) assertEquals(-sqrt(2.0) * offset, point.x + point.y, 1e-7)
                else assertEquals(-offset, point.y, 1e-7)
            }
            for (side in listOf(-1, 1)) {
                val start = p.local(p.lip(side, 0.0))
                val sign = if (side == 1) 1 else -1
                assertTrue(sign * start.x > 0.0)
                val left = p.lip(side, 0.5) - p.lip(side, .499999)
                val right = p.lip(side, .500001) - p.lip(side, 0.5)
                assertTrue(left.unit.dot(right.unit) > 0.999999)
            }
        }
    }

    @Test
    fun studyCornerAndSideHaveDifferentStraightRailTangentPoints() {
        val side = model.pockets.getValue(PocketId.MIDDLE_LEFT)
        val corner = model.pockets.getValue(PocketId.BOTTOM_LEFT)
        assertEquals(1198.0, side.lip(1, 0.0).yMm, 1e-8)
        assertEquals(1342.0, side.lip(-1, 0.0).yMm, 1e-8)
        assertEquals(-28.575, side.startDepth, 1e-8)
        assertEquals(71.0 * sqrt(2.0) - 29, corner.lip(-1, 0.0).xMm, 1e-8)
        assertEquals(2540.0, corner.lip(-1, 0.0).yMm, 1e-8)
        assertTrue(side.halfSpan(28.0) > side.halfSpan(29.0))
        assertTrue(side.halfSpan(30.0) > side.halfSpan(29.0))
    }

    @Test
    fun rejectsUnitsReversedPocketsMissingCurvesWrongRevisionAndInvalidGate() {
        assertFailsWith<IllegalArgumentException> { TableGeometry(table, "fixture", "m") }
        assertFailsWith<IllegalArgumentException> { TableGeometry(table, "") }
        assertFailsWith<IllegalArgumentException> { TableGeometry(table, "fixture", dropDepthMm = 20.0) }
        assertFailsWith<IllegalArgumentException> { Arc(2.0, 3.0, 0.0, 0.1, .5) }
        assertFailsWith<IllegalArgumentException> { Arc(2.0, 3.0, 10.0, 0.5, .1) }
        val swapped = table.pockets.toMutableMap()
        swapped[PocketId.TOP_RIGHT] = table.pockets.getValue(PocketId.BOTTOM_RIGHT)
        val wrong = TableSpec(1260.0, 2540.0, 57.15, swapped, table.revision)
        assertFailsWith<IllegalArgumentException> { TableGeometry(wrong, "fixture") }
        assertNull(TableProfiles.forTable(wrong))
        assertNull(TableProfiles.find("study-1260-v2"))
    }
}
