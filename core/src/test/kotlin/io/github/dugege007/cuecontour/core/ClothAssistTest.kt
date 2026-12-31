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
    fun aVisibleColouredBandKeepsAWhiteFacingStripeOutOfTheCueSlot() {
        val pair = listOf(TablePoint(304.0, 558.0), TablePoint(880.0, 1346.0))
        fun candidates(stripe: Int?): List<LocatedBall> {
            val bytes = IntArray(720 * 1280) { 0xff248c58.toInt() }
            pair.forEachIndexed { i, center ->
                val (x,y) = fit.ballPixel(center)
                val r = fit.radiusPx(center)
                for (u in x.toInt()-16..x.toInt()+16) for (v in y.toInt()-16..y.toInt()+16) {
                    if (hypot(u + .5 - x, v + .5 - y) > r) continue
                    bytes[v * 720 + u] = when {
                        i == stripe && u + .5 - x > .40 * r -> 0xff6748be.toInt()
                        i != stripe && hypot(u + .5 - x,v + .5 - y) < r * .12 -> 0xffd93024.toInt()
                        else -> 0xfff6f7f8.toInt()
                    }
                }
            }
            return ClothAssist.locate(TablePhoto(frame, bytes), fit)
        }
        for (stripe in pair.indices) {
            val found = candidates(stripe)
            assertEquals(2, found.size)
            assertEquals(BallKind.STRIPE, found.single { it.center.distanceTo(pair[stripe]) < 4 }.observation.kind)
            assertEquals(BallKind.CUE, found.single { it.center.distanceTo(pair[1-stripe]) < 4 }.observation.kind)
        }
        val twoWhite = candidates(null)
        assertEquals(2, twoWhite.size)
        assertTrue(twoWhite.all { it.observation.kind == BallKind.UNKNOWN })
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
    fun edgeOfAnotherClothPreventsSuggestingTheLargeCentralTable() {
        for (edgeTone in listOf(0xff188867.toInt(), 0xff15599f.toInt())) {
            val pixels = IntArray(720 * 1280)
            for (x in 80..639) for (y in 80..1199) pixels[y * 720 + x] = 0xff188867.toInt()
            for (x in 0..34) for (y in 760..1279) pixels[y * 720 + x] = edgeTone
            assertTrue(ClothAssist.corners(TablePhoto(frame, pixels), Practice.table).isEmpty())
        }
    }

    @Test
    fun pixelsFromExcludedAreasCannotGenerateOrClassifyABall() {
        val bytes = IntArray(720 * 1280) { 0xff248c58.toInt() }
        for (x in 10..710) for (y in 400..450) {
            if (hypot(x - 182.0, y - 425.0) < 14 || hypot(x - 460.0, y - 425.0) < 14) {
                bytes[y * 720 + x] = if (x < 300) -1 else 0xff141316.toInt()
            }
        }
        val photo = TablePhoto(frame, bytes)
        assertEquals(2, ClothAssist.locate(photo, fit).size)
        val occluded = TableMask.polygon(frame, listOf(
            ImagePoint(410.0, 350.0), ImagePoint(540.0, 350.0), ImagePoint(490.0, 540.0),
        ))
        val mask = TableMask.polygon(frame, corners).excluding(listOf(occluded))
        val found = ClothAssist.locate(photo.masked(mask), fit)
        assertEquals(BallKind.CUE, found.single().observation.kind)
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
