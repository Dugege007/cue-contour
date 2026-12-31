package io.github.dugege007.cuecontour.core

import kotlin.math.*
import kotlin.test.*

class ShapeFitTest {
    private val builder = ShapeBuilder()
    private val base = TableShape.template(TableProfiles.STUDY.table)
    private fun dim(mm: Double) = Dimension(mm, Evidence.TEMPLATE, "fixture")
    private fun traces(shape: TableShape, space: ModelSpace) =
        builder.build(shape).cushions.mapValues { (_, rail) ->
            rail.nose.map { space.fromTable(it, shape.width.mm, shape.length.mm) }
        }

    @Test
    fun twoWidthsWithSixPocketsRoundTripInBothCoordinateSystems() {
        for (profile in TableProfiles.entries) for (space in ModelSpace.entries) {
            val source = TableShape.template(profile.table)
            val calibrated = assertNotNull(source.calibrationSpec(profile.table.revision))
            assertNull(TableProfiles.forTable(calibrated))
            for ((id, pocket) in calibrated.pockets) {
                assertEquals(profile.table.pockets.getValue(id).openingMm, pocket.openingMm, 1e-8)
            }
            val samples = traces(source, space)
            val result = NoseFitter.fit(samples, space, "synthetic mesh", .1)
            val fit = result.shape
            assertEquals(profile.table.widthMm, fit.width.mm, 1e-8)
            assertEquals(profile.table.heightMm, fit.length.mm, 1e-8)
            assertEquals(Evidence.FIT, fit.width.source)
            assertEquals(28.575, source.ballCenterHeightMm)
            assertNull(fit.ballCenterHeightMm)
            assertNull(fit.calibrationSpec("missing-ball"))
            assertNull(fit.slate)
            assertNull(fit.clearanceMm(TablePoint(250.0, 100.0)))
            for (id in PocketId.entries) assertEquals(profile.table.pockets.getValue(id).entry, fit.anchor(id))
            assertEquals(6, result.errors.size)
            val regenerated = traces(fit, space)
            for ((id, rail) in fit.rails) {
                val errors = result.errors.getValue(id)
                for (error in listOf(errors.start!!, errors.end!!)) {
                    assertTrue(error.count >= 4)
                    assertTrue(error.maxMm < 1e-7 && error.maxNormalDegrees < 1e-6)
                    assertTrue(error.p95Mm <= error.maxMm)
                }
                assertEquals(35.0, rail.height.mm, 1e-7)
                assertEquals(29.0, rail.start!!.radius.mm, 1e-7)
                val points = samples.getValue(id)
                assertEquals(points.size, regenerated.getValue(id).size)
                for ((a, b) in points.zip(regenerated.getValue(id))) {
                    assertEquals(a.x, b.x, 1e-7)
                    assertEquals(a.y, b.y, 1e-7)
                    assertEquals(a.z, b.z, 1e-7)
                }
            }
        }
    }

    @Test
    fun oneJawChangesOneRailAndGlobalResizeInvalidatesAllSix() {
        val id = RailId.RIGHT_TOP
        val rail = base.rails.getValue(id)
        val jaw = rail.end!!
        val replacement = rail.copy(end = jaw.copy(tangent = dim(76.0), radius = dim(33.0)))
        val modified = TableShape(base.width, base.length, base.ball, base.rails + (id to replacement))
        val before = builder.build(base).cushions
        val after = builder.build(modified).cushions
        assertEquals(setOf(id), modified.changedRails(base))
        for (other in RailId.entries - id) {
            assertEquals(before.getValue(other).nose, after.getValue(other).nose)
        }
        val points = after.getValue(id).nose
        val straight = points.zipWithNext().maxBy { (a, b) -> abs(b.y - a.y) }
        assertEquals(1260.0, straight.second.x, 1e-9)
        assertEquals(1270.0 - 76.0, straight.second.y, 1e-9)
        val fitted = NoseFitter.fit(traces(modified, ModelSpace.TABLE_MM), ModelSpace.TABLE_MM, "local", .1)
        assertEquals(33.0, fitted.shape.rails.getValue(id).end!!.radius.mm, 1e-8)
        assertEquals(29.0, fitted.shape.rails.getValue(RailId.RIGHT_BOTTOM).start!!.radius.mm, 1e-8)
        val resized = TableShape(dim(1270.0), modified.length, modified.ball, modified.rails)
        assertEquals(6, resized.changedRails(modified).size)
        assertEquals(0.0, base.clearanceMm(TablePoint(28.575, 350.0))!!, 1e-8)
        assertEquals(10.0, base.clearanceMm(TablePoint(38.575, 350.0))!!, 1e-8)
    }

    @Test
    fun holesStayUnknownWhileWrongUnitsOrientationAndBrokenArcsFailClosed() {
        val space = ModelSpace.CENTER_METRES
        val all = traces(base, space)
        val id = RailId.TOP
        val row = all.getValue(id)
        fun fit(points: List<ModelPoint>, unit: ModelSpace? = space) =
            NoseFitter.fit(all + (id to points), unit, "masked", .1)
        val missing = fit(row.drop(row.size / 2 - 1)).shape
        assertNull(missing.rails.getValue(id).start)
        assertNull(missing.calibrationSpec("missing-shoulder"))
        assertNotNull(missing.rails.getValue(id).end)
        assertFalse(id in builder.build(missing).cushions)
        assertFailsWith<IllegalArgumentException> { fit(row, null) }
        assertFailsWith<IllegalArgumentException> { fit(row, ModelSpace.TABLE_MM) }
        assertFailsWith<IllegalArgumentException> { fit(row.reversed()) }
        assertFailsWith<IllegalArgumentException> { fit(row.map { it.copy(y = -it.y) }) }
        assertFailsWith<IllegalArgumentException> { fit(row.toMutableList().apply { this[3] = row[10] }) }
        assertFailsWith<IllegalArgumentException> {
            fit(row.mapIndexed { index, p -> if (index == row.size / 2 + 2) p.copy(y = p.y + .001) else p })
        }
        assertFailsWith<IllegalArgumentException> { dim(Double.NaN) }
        assertFailsWith<IllegalArgumentException> { dim(1.0).copy(source = Evidence.MEASURED) }
    }

    @Test
    fun slateAndRubberAreSeparateClosedOrientedSolids() {
        val plate = SlateShape(dim(1360.0), dim(2640.0), dim(42.0), dim(120.0), dim(40.0), dim(52.0), dim(90.0))
        val table = TableShape(base.width, base.length, base.ball, base.rails, plate)
        val model = builder.build(table)
        val slate = assertNotNull(model.slate)
        val deck = slate.vertices.filter { it.z == 0.0 }
        assertEquals(1360.0, deck.maxOf { it.x } - deck.minOf { it.x }, .0001)
        assertEquals(2640.0, deck.maxOf { it.y } - deck.minOf { it.y }, .0001)
        assertEquals(-42.0, slate.vertices.minOf { it.z })
        assertTrue(deck.any { abs(it.y - 1270) < 2 && abs(it.x - 1270) < .1 })
        for (mesh in model.cushions.values.map { it.solid } + slate) {
            val edges = mutableSetOf<Pair<Int, Int>>()
            val faces = mesh.faces
            assertEquals(faces.map { it.reversed() }, mesh.facesIn(ModelSpace.CENTER_METRES))
            var volume = 0.0
            for ((i, j, k) in faces) {
                for (pair in listOf(i to j, j to k, k to i)) assertTrue(edges.add(pair))
                val a = mesh.vertices[i]
                val b = mesh.vertices[j]
                val c = mesh.vertices[k]
                volume += a.x * (b.y * c.z - c.y * b.z) + a.y * (b.z * c.x - b.x * c.z) +
                    a.z * (b.x * c.y - b.y * c.x)
            }
            assertTrue(volume > 0)
            assertTrue(edges.all { (a, b) -> (b to a) in edges })
            assertEquals(2, mesh.vertices.size - edges.size / 2 + faces.size)
        }
        assertFailsWith<IllegalArgumentException> { plate.copy(sideDepth = dim(100.0)) }
    }
}
