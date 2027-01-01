package io.github.dugege007.cuecontour.core

import kotlin.math.hypot
import kotlin.test.*

class BallStencilTest {
    private val info = FrameInfo(100_000_000,240,180)
    private val k = CameraIntrinsics(info,240.0,240.0,120.0,90.0)
    private val center = ImagePoint(120.0,90.0)
    private val red = 0xffd31121.toInt()
    private val blue = 0xff2528de.toInt()
    private val felt = 0xff319552.toInt()
    private fun scene(color: Int, band: Double = 90.0): TablePhoto =
        TablePhoto(info,IntArray(240*180) { i ->
            val x = i%240+.5-120
            val y = i/240+.5-90
            if (hypot(x,y) > 20.0) felt else if (x < band) color else -1
        })

    @Test fun dominantColorNeedsMultiplePixelsAndSurvivesMoreWhite() {
        fun read(color: Int, band: Double) = SurfaceKey.read(scene(color,band),center,20.0)!!
        val full = read(red,30.0).chroma!!
        val stripe = read(red,-1.0).chroma!!
        assertTrue(full.dot(stripe) > .99)
        assertTrue(full.dot(read(blue,-1.0).chroma!!) < .2)
        assertNull(read(red,-12.0).chroma)
        assertNull(read(-1,30.0).chroma)
    }

    @Test fun weakMergedArcMayRecoverItsOwnCenterButCannotVoteOrSurviveOnFelt() {
        val photo = scene(red)
        val signature = SurfaceKey.read(photo,center,20.0)!!
        val stencil = BallStencil.read(photo,center,20.0)!!
        val shifted = BallOutline(ImagePoint(132.0,90.0),20.0,signature,.42,4.0)
        fun restore(current: TablePhoto) = stencil.recheck(current,Grid(current,128).felt(null)!!,
            k,shifted,center,20.0,signature,signature)
        val corrected = assertNotNull(restore(photo))
        assertTrue(corrected.point.span(center) < 2.0)
        assertTrue(corrected.quality < .40)
        assertNull(restore(scene(felt)))
        assertNull(restore(scene(blue)))
    }
}
