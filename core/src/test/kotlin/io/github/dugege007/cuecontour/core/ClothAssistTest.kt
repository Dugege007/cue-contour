package io.github.dugege007.cuecontour.core

import kotlin.math.*
import kotlin.test.*

class ClothAssistTest {
    private val frame = FrameInfo(44L, 720, 1280)
    private val corners = listOf(
        ImagePoint(45.0, 5.0), ImagePoint(675.0, 5.0),
        ImagePoint(675.0, 1275.0), ImagePoint(45.0, 1275.0),
    )
    private val fit = CameraCalibration.fit(Practice.table, frame, corners, 1300.0)

    @Test
    fun borrowedPixelsYieldRealCandidateKindsNotSeededPositions() {
        val bytes = IntArray(720 * 1280) { 0xff248c58.toInt() }
        val positions = listOf(
            TablePoint(830.0, 1250.0), TablePoint(200.0, 560.0),
            TablePoint(830.0, 990.0), TablePoint(490.0, 1440.0),
        )
        val types = listOf(BallKind.CUE, BallKind.EIGHT, BallKind.SOLID, BallKind.STRIPE)
        for ((i, p) in positions.withIndex()) {
            val (x,y) = fit.ballPixel(p)
            val radius = fit.radiusPx(p)
            for (u in x.toInt()-16..x.toInt()+16) for (v in y.toInt()-16..y.toInt()+16) {
                if (hypot(u + .5 - x, v + .5 - y) <= radius) {
                    bytes[v * 720 + u] = when (i) {
                        0 -> 0xfff9f6f4.toInt()
                        1 -> 0xff141316.toInt()
                        2 -> 0xfffa3724.toInt()
                        else -> if (abs(v - y) > radius * .40) -1 else 0xffe39337.toInt()
                    }
                }
            }
        }
        val found = ClothAssist.locate(TablePhoto(frame, bytes), fit)
        assertEquals(4, found.size)
        for ((i, center) in positions.withIndex()) {
            val match = found.single { it.center.distanceTo(center) < 4 }
            assertEquals(types[i], match.observation.kind)
        }
    }

    @Test
    fun blankNonClothAndMismatchedFramesCannotSupplyCandidates() {
        val none = TablePhoto(frame, IntArray(720 * 1280))
        assertTrue(ClothAssist.corners(none, Practice.table).isEmpty())
        assertTrue(ClothAssist.locate(none, fit).isEmpty())
        assertFailsWith<IllegalArgumentException> {
            ClothAssist.locate(TablePhoto(frame.copy(timestampNs = 45), IntArray(720 * 1280)), fit)
        }
        assertFailsWith<IllegalArgumentException> { TablePhoto(frame, IntArray(2)) }
    }

    @Test
    fun roughInnerCornersAreOnlySuggestedForAWholeClothRegion() {
        val pixels = IntArray(720 * 1280)
        for (x in 80..639) for (y in 80..1199) pixels[y * 720 + x] = 0xff188867.toInt()
        val suggested = ClothAssist.corners(TablePhoto(frame, pixels), Practice.table)
        assertEquals(4, suggested.size)
        assertEquals(80.0, suggested.first().xPx, 5.0)
        assertEquals(80.0, suggested.first().yPx, 5.0)
        for (x in 80..639) for (y in 0..80) pixels[y * 720 + x] = 0xff188867.toInt()
        assertTrue(ClothAssist.corners(TablePhoto(frame, pixels), Practice.table).isEmpty())
    }
}
