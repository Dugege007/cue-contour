package io.github.dugege007.cuecontour.core

import kotlin.test.*

class LiveRailsGridTest {
    private val green = 0xff52b758.toInt()
    private val info = FrameInfo(1,331,197)

    @Test fun gridHasEmptyRimAndSamplesOnlyTheVisibleCellCenters() {
        val argb = IntArray(info.widthPx*info.heightPx) { if (it%17 < 9) green else 0xff77371a.toInt() }
        val plain = TablePhoto(info,argb)
        val masked = plain.masked(TableMask.polygon(info,listOf(
            ImagePoint(29.0,8.0), ImagePoint(295.0,18.0), ImagePoint(309.0,155.0), ImagePoint(5.0,180.0),
        )))
        for (step in 1..5) for (photo in listOf(plain,masked)) {
            val w = info.widthPx/step
            val h = info.heightPx/step
            val expected = IntArray((w+2)*(h+2))
            for (y in 0 until h) for (x in 0 until w) {
                expected[(y+1)*(w+2)+x+1] =
                    ClothAssist.clothTone(photo.pixel(x*step+step/2,y*step+step/2))
            }
            assertContentEquals(expected,photo.clothGrid(step))
        }
    }

    @Test fun edgeToEdgeClothCannotWrapRowsOrAddFictitiousRails() {
        for (dense in listOf(false,true)) {
            val argb = IntArray(info.widthPx*info.heightPx) { green }
            val all = LiveRails.find(TablePhoto(info,argb),dense=dense).single()
            assertEquals(1.0,all.coverage)
            assertTrue(all.edges.isEmpty())
            // The right end of a row and the left end of the next row are different patches.
            for (i in argb.indices) if (i%info.widthPx in 67..261) argb[i] = 0
            val halves = LiveRails.find(TablePhoto(info,argb),dense=dense)
            assertEquals(2,halves.size)
            assertTrue(halves.first().center.x < 67.0 && halves.last().center.x > 261.0)
            assertTrue(halves.all { it.coverage in .19..0.22 && it.tone == ClothAssist.clothTone(green) })
        }
    }
}
