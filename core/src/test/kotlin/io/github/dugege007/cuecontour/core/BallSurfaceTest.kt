package io.github.dugege007.cuecontour.core

import kotlin.math.*
import kotlin.test.*

class BallSurfaceTest {
    private val center = ImagePoint(56.0,56.0)
    private val radius = 40.0
    private val blue = 0xff203ec3.toInt()
    private val pixels = IntArray(112*112)
    private fun ball(draw: (Double, Double) -> Int): TablePhoto {
        for (i in pixels.indices) {
            val u = (i%112+.5-56)/radius
            val v = (i/112+.5-56)/radius
            pixels[i] = if (u*u+v*v <= 1.0) draw(u,v) else 0xff39ad59.toInt()
        }
        return TablePhoto(FrameInfo(0,112,112),pixels.copyOf())
    }

    @Test fun numberDiskIsNotAStripeAndMaskedInkCannotProvideARead() {
        val photo = ball { x,y -> if (x*x+y*y < .135) -1 else blue }
        val actual = assertNotNull(BallSurface.measure(photo,center,radius))
        assertEquals(PaintBand.SOLID,actual.band)
        assertEquals(2,PoolColors.matches(actual).maxBy { it.value }.key)
        assertNull(BallDigits.read(photo,center,radius)?.number)
        assertNull(BallSurface.measure(photo,center,3.1))
        assertNull(BallDigits.read(photo,center,11.0))
    }

    @Test fun whiteRimAndVisiblePaintAreRequiredRatherThanANeighborOrGlint() {
        for (angle in listOf(.0,.5,1.57,2.27)) {
            val photo = ball { x,y -> if (abs(x*cos(angle)+y*sin(angle)) < .38) blue else -1 }
            val surface = assertNotNull(BallSurface.measure(photo,center,radius))
            assertEquals(PaintBand.STRIPE,surface.band)
            assertNull(BallDigits.read(photo,center,radius)?.number)
        }
        assertNull(BallSurface.measure(ball { x,y -> if (hypot(x-.56,y) < .12) blue else -1 },center,radius))
        assertNull(BallSurface.measure(ball { _,_ -> 0xff14202a.toInt() },center,radius))
        assertNull(BallSurface.measure(ball { _,_ -> blue },ImagePoint(10.0,30.0),radius))
        assertNull(BallDigits.read(ball { _,_ -> -1 },center,radius)?.number)
    }

    @Test fun aBroadSingleReflectionDoesNotMakeAStripedBall() {
        for (angle in listOf(.0,.6,1.57,3.5)) {
            val glare = ball { x,y -> if (x*cos(angle)+y*sin(angle) < -.08) -1 else blue }
            val surface = assertNotNull(BallSurface.measure(glare,center,radius))
            assertEquals(PaintBand.UNCLEAR,surface.band)
        }
    }

    @Test fun everyFamilyExistsAndPurpleVariantsCompete() {
        val hues = listOf(55.0,225.0,356.0,278.0,28.0,144.0,354.0)
        val levels = listOf(.98,.78,.91,.59,.98,.51,.45)
        for (i in hues.indices) {
            val color = BallSurface(hues[i],.74,levels[i],PaintBand.SOLID,1.0,.85,.08)
            val result = PoolColors.matches(color)
            assertTrue(result.getValue(i+1) > .82)
        }
        val lilac = BallSurface(274.0,.40,.92,PaintBand.STRIPE,.9,.42,.51)
        val matches = PoolColors.matches(lilac)
        assertEquals(matches[4],matches[5])
    }

    @Test fun randomTextureAndEmptyOrCroppedInputsNeverCrashTheReader() {
        val noise = kotlin.random.Random(34)
        repeat(32) {
            val photo = ball { _,_ -> -0x1000000 or noise.nextInt(1 shl 24) }
            assertNull(BallDigits.read(photo,center,radius)?.number)
            assertNull(BallDigits.read(photo,ImagePoint(-1.0,54.0),radius))
        }
    }
}
