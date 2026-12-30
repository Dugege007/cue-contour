package io.github.dugege007.cuecontour.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CoreContractTest {
    // 虚拟尺寸只用于契约测试，不作为中式八球默认配置。
    private val pockets = mapOf(
        PocketId.TOP_LEFT to Pocket(TablePoint(0.0, 0.0), 100.0),
        PocketId.TOP_RIGHT to Pocket(TablePoint(1000.0, 0.0), 100.0),
        PocketId.MIDDLE_LEFT to Pocket(TablePoint(0.0, 1000.0), 110.0),
        PocketId.MIDDLE_RIGHT to Pocket(TablePoint(1000.0, 1000.0), 110.0),
        PocketId.BOTTOM_LEFT to Pocket(TablePoint(0.0, 2000.0), 100.0),
        PocketId.BOTTOM_RIGHT to Pocket(TablePoint(1000.0, 2000.0), 100.0),
    )
    private val table = TableSpec(1000.0, 2000.0, 50.0, pockets)
    private val cue = Ball("cue", BallKind.CUE, TablePoint(500.0, 1500.0))

    @Test
    fun syntheticFixtureRetainsIdsKindsAndMillimetres() {
        val fixture = requireNotNull(javaClass.getResource("/synthetic-layout.csv"))
        val balls = fixture.readText().lineSequence()
            .filterNot { it.isBlank() || it.startsWith("#") }
            .drop(1)
            .map { row ->
                val (id, kind, x, y) = row.split(',')
                Ball(id, BallKind.valueOf(kind), TablePoint(x.toDouble(), y.toDouble()))
            }.toList()
        val layout = ConfirmedLayout(table, balls)
        val overlap = LayoutDraft(table, balls).edit("solid-a", cue.center)
        assertFailsWith<IllegalArgumentException> { overlap.confirm() }
        assertEquals(balls, overlap.undo().confirm().balls)
        assertEquals(4, layout.balls.size)
        assertEquals(cue, layout.balls.single { it.kind == BallKind.CUE })
        assertEquals(TablePoint(750.0, 600.0), layout.balls.single { it.id == "stripe-a" }.center)
    }

    @Test
    fun rejectsIncompleteOrInvalidTableGeometry() {
        assertFailsWith<IllegalArgumentException> {
            TableSpec(1000.0, 2000.0, 50.0, pockets - PocketId.MIDDLE_LEFT)
        }
        assertFailsWith<IllegalArgumentException> { TableSpec(1000.0, 2000.0, 0.0, pockets) }
        assertFailsWith<IllegalArgumentException> { TablePoint(Double.NaN, 0.0) }
    }

    @Test
    fun partialEstimateCannotEnterPlanningUntilCorrected() {
        val unknown = Ball("a", BallKind.UNKNOWN, TablePoint(100.0, 200.0))
        val estimate = LayoutEstimate(listOf(cue, unknown), 0.4, 0.3, needsRescan = true)
        assertFailsWith<IllegalArgumentException> { ConfirmedLayout(table, estimate.balls) }
        val corrected = unknown.copy(kind = BallKind.SOLID)
        val layout = ConfirmedLayout(table, listOf(cue, corrected))
        assertEquals(BallKind.SOLID, layout.balls.last().kind)
        assertEquals(BallKind.UNKNOWN, estimate.balls.last().kind)
    }

    @Test
    fun rejectsAmbiguousBallsAndOutOfBoundsCenters() {
        val target = Ball("a", BallKind.STRIPE, TablePoint(120.0, 260.0))
        assertFailsWith<IllegalArgumentException> { ConfirmedLayout(table, listOf(target)) }
        assertFailsWith<IllegalArgumentException> {
            ConfirmedLayout(table, listOf(cue, target.copy(kind = BallKind.CUE)))
        }
        assertFailsWith<IllegalArgumentException> {
            ConfirmedLayout(table, listOf(cue, target.copy(id = cue.id)))
        }
        val eight = target.copy(kind = BallKind.EIGHT)
        assertFailsWith<IllegalArgumentException> {
            ConfirmedLayout(table, listOf(cue, eight, eight.copy(id = "b", center = TablePoint(400.0, 400.0))))
        }
        assertFailsWith<IllegalArgumentException> {
            ConfirmedLayout(table, listOf(cue, target.copy(center = TablePoint(1001.0, 500.0))))
        }
    }

    @Test
    fun requiresExactlyFourBytesPerPixelAndFiniteConfidence() {
        val info = FrameInfo(timestampNs = 10L, widthPx = 3, heightPx = 2)
        assertEquals(24, RgbaFrame(info, ByteArray(24)).bytes.size)
        for (size in listOf(20, 23, 25, 28)) {
            assertFailsWith<IllegalArgumentException> { RgbaFrame(info, ByteArray(size)) }
        }
        assertFailsWith<IllegalArgumentException> {
            BallObservation(ImagePoint(1.0, 1.0), BallKind.CUE, Double.NaN)
        }
        assertFailsWith<IllegalArgumentException> {
            LayoutEstimate(emptyList(), 1.1, 0.5, needsRescan = true)
        }
    }
}
