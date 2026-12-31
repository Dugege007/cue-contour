package io.github.dugege007.cuecontour.core

import kotlin.math.hypot
import kotlin.test.*

class FrameClarityTest {
    private val info = FrameInfo(7, 640, 480)
    private val cloth = 0xff268060.toInt()
    private val plain = 0xff1c1823.toInt()

    private fun sample(
        softness: Int = 0, transpose: Boolean = false, patterned: Boolean = false, objects: Boolean = true,
        multiple: Boolean = false, clipped: Boolean = false, fabric: Int = cloth,
    ): TablePhoto {
        val image = if (transpose) info.copy(widthPx = info.heightPx, heightPx = info.widthPx) else info
        val pixels = IntArray(info.widthPx * info.heightPx)
        val balls = listOf(220 to 121, 409 to 155, 272 to 300, 350 to 340)
        for (y in 0 until 480) for (x in 0 until 640) {
            val index = if (transpose) x * 480 + y else y * 640 + x
            pixels[index] = when {
                multiple && x in 16..74 && y in 42..264 -> 0xff235ea7.toInt()
                x !in 100..540 || y !in (if (clipped) 0 else 58)..423 ->
                    if (patterned && (x / 6 + y / 6) % 2 == 0) -1 else plain
                !objects -> fabric
                else -> {
                    val radius = balls.minOf { (u,v) -> hypot((x-u).toDouble(), (y-v).toDouble()) }
                    if (softness == 0) {
                        if (radius < 18) -1 else fabric
                    } else {
                        val alpha = ((18 + softness - radius) / (2 * softness)).coerceIn(.0,1.0)
                        fun channel(shift: Int): Int {
                            val level = fabric shr shift and 255
                            return (level + (255-level) * alpha).toInt() shl shift
                        }
                        0xff000000.toInt() or channel(16) or channel(8) or channel(0)
                    }
                }
            }
        }
        return TablePhoto(image,pixels)
    }

    @Test
    fun edgesOnTheBedOutrankSmearsRegardlessOfRotationOrBusySurroundings() {
        for (portrait in listOf(false,true)) {
            fun measure(softness: Int, pattern: Boolean = false) =
                assertIs<FrameClarity.Measured>(FrameClarity.measure(sample(softness,portrait,pattern)))
            val crisp = measure(0)
            val mild = measure(2)
            val soft = measure(6)
            assertTrue(crisp.score > mild.score + FrameClarity.TIE)
            assertTrue(mild.score > soft.score + FrameClarity.TIE)
            assertEquals(crisp,measure(0,true))
            assertEquals(soft,measure(6,true))
        }
    }

    @Test
    fun partialAmbiguousAndUninformativeImagesHaveNoRanking() {
        assertEquals(FrameClarity.Rejected.MULTIPLE, FrameClarity.measure(sample(multiple = true)))
        assertEquals(FrameClarity.Rejected.CLIPPED, FrameClarity.measure(sample(clipped = true)))
        assertEquals(FrameClarity.Rejected.NO_EDGES, FrameClarity.measure(sample(objects = false)))
        assertEquals(FrameClarity.Rejected.NO_CLOTH, FrameClarity.measure(sample(fabric = 0xff091b16.toInt())))
        assertEquals(FrameClarity.Rejected.NO_CLOTH, FrameClarity.measure(sample(fabric = -1)))
        val tiny = IntArray(640 * 480) { if (it % 640 in 170..228 && it / 640 in 150..220) cloth else plain }
        assertEquals(FrameClarity.Rejected.TOO_SMALL, FrameClarity.measure(TablePhoto(info,tiny)))
    }

    @Test
    fun excludedPixelsNeitherCreateEdgesNorAffectTheEstimate() {
        val boundary = listOf(ImagePoint(105.0,65.0), ImagePoint(528.0,65.0),
            ImagePoint(528.0,404.0), ImagePoint(105.0,404.0))
        val area = TableMask.polygon(info,boundary)
        val full = FrameClarity.measure(sample().masked(area))
        assertIs<FrameClarity.Measured>(full)
        assertEquals(full,FrameClarity.measure(sample(multiple = true).masked(area)))
        val occluded = TableMask.polygon(info,listOf(ImagePoint(140.0,88.0), ImagePoint(453.0,88.0),
            ImagePoint(453.0,370.0), ImagePoint(140.0,370.0)))
        assertEquals(FrameClarity.Rejected.NO_EDGES,FrameClarity.measure(sample().masked(area.excluding(listOf(occluded)))))
    }
}
