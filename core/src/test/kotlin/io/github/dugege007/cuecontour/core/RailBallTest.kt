package io.github.dugege007.cuecontour.core

import kotlin.math.*
import kotlin.test.*

/** 只用独立针孔和球面求交造图。四边的内沿在台布面，球心比它高半球径。 */
class RailBallTest {
    private val table = TableProfiles.STUDY.table
    private val info = FrameInfo(120,1200,1080)
    private val r = table.ballDiameterMm/2
    private val focal = 930.0
    private val cloth = 0xff277558.toInt()
    private val blue = 0xff165ab8.toInt()

    private fun example(
        dx: Int, dy: Int, paint: Int = blue, obstruction: Boolean = false, extra: Boolean = false,
        outside: Int = 0xff372d21.toInt(), kind: Int = 0, known: Boolean = true, edgeMask: Boolean = false,
    ): List<LocatedBall> {
        val axis = hypot(dx.toDouble(),dy.toDouble())
        val ux = dx/axis
        val uy = dy/axis
        val height = .68
        val tilt = sqrt(1-height*height)
        val d = 3160.0
        fun camera(x: Double, y: Double, z: Double): DoubleArray {
            val u = (x-630)*uy - (y-1270)*ux
            val v = (x-630)*ux + (y-1270)*uy
            return doubleArrayOf(u,height*v-tilt*z,d-tilt*v-height*z)
        }
        fun pixel(x: Double,y: Double): ImagePoint {
            val (a,b,c) = camera(x,y,.0)
            return ImagePoint(600+focal*a/c,540+focal*b/c)
        }
        val corners = listOf(pixel(.0,.0),pixel(1260.0,.0),pixel(1260.0,2540.0),pixel(.0,2540.0))
        val model = CameraCalibration.fit(table,info,corners,focal)
        val region = TableMask.polygon(info,corners)
        val bytes = IntArray(1200*1080) { if (region.contains(it%1200,it/1200)) cloth else outside }
        val hidden = mutableSetOf<Int>()
        fun draw(p: TablePoint, hide: Boolean) {
            val (x,y,z) = camera(p.xMm,p.yMm,r)
            val a = 600+focal*x/z
            val b = 540+focal*y/z
            for (i in a.toInt()-47..a.toInt()+47) for (j in b.toInt()-47..b.toInt()+47) {
                val u = (i+.5-600)/focal
                val v = (j+.5-540)/focal
                val dot = u*x+v*y+z
                val hit = when (kind) {
                    1 -> abs(i-a) < 4 && abs(j-b) < 36
                    2 -> abs(i-a) < 24 && abs(j-b) < 3
                    3 -> false
                    else -> dot*dot >= (x*x+y*y+z*z-r*r)*(u*u+v*v+1)
                }
                if (hit && region.contains(i,j)) bytes[j*1200+i] = paint
                if (hide && hypot(i+.5-a,j+.5-b) < 4) hidden += j*1200+i
                if (edgeMask && j == b.toInt() && abs(i+.5-a) in 2.0..5.0) hidden += j*1200+i
            }
        }
        draw(left,obstruction)
        draw(right,obstruction)
        if (extra) draw(interior,false)
        val input = TablePhoto(info,bytes)
        val photo = if (hidden.isEmpty()) input else input.masked(region.retaining { x,y -> y*1200+x !in hidden })
        return ClothAssist.locate(photo,model,refineContour=known)
    }

    private val left = TablePoint(29.4,995.0)
    private val right = TablePoint(1230.6,1545.0)
    private val interior = TablePoint(590.0,640.0)

    @Test
    fun recoversClippedColouredSphereUsingRemainingArcWithoutSeeingOutside() {
        for ((dx,dy) in listOf(1 to 3,-1 to -3,0 to 1,0 to -1)) {
            val first = example(dx,dy,extra=true)
            assertEquals(first,example(dx,dy,extra=true,outside=0xffbe5a2a.toInt()))
            assertNotNull(first.singleOrNull { it.center.distanceTo(interior) < 6 })
            val expected = if (dx >= 0) left else right
            val seen = assertNotNull(first.singleOrNull { it.center.distanceTo(expected) < 10 },"$dx,$dy $first")
            assertEquals(BallKind.SOLID,seen.observation.kind)
            assertTrue(first.size <= 3)
        }
    }

    @Test
    fun aDifferentPaintAlsoWorksButACroppedWhiteOrBlackPatchNeverSuppliesASpecialBall() {
        val red = example(1,3,paint=0xffc73724.toInt())
        assertEquals(BallKind.SOLID,red.single { it.center.distanceTo(left) < 10 }.observation.kind)
        for (color in listOf(0xffe0deda.toInt(), 0xff161313.toInt())) {
            assertTrue(example(1,3,paint=color).none { it.center.distanceTo(left) < r })
        }
        assertTrue(example(1,3,known=false).none { it.center.distanceTo(left) < r })
        assertTrue(example(1,3,edgeMask=true).none { it.center.distanceTo(left) < r })
    }

    @Test
    fun stripsPocketsMissingCenterAndPlainClothDoNotManufactureAnExtraBall() {
        for (direction in listOf(-1,1)) {
            for (kind in 1..3) assertTrue(example(0,direction,kind=kind).isEmpty())
            assertTrue(example(0,direction,obstruction=true).isEmpty())
            assertTrue(example(0,direction,paint=cloth).isEmpty())
        }
    }
}
