package io.github.dugege007.cuecontour.core

import kotlin.math.hypot
import kotlin.test.*

class ManualTableTest {
    private val frame = FrameInfo(52, 720, 1280)
    private val points = listOf(
        ImagePoint(80.0,80.0), ImagePoint(640.0,80.0),
        ImagePoint(640.0,1200.0), ImagePoint(80.0,1200.0),
    )
    private val table = TableProfiles.STUDY.table
    private val camera = CameraCalibration.fit(table,frame,points)
    private val green = 0xff188867.toInt()
    private val blue = 0xff15599f.toInt()
    private val dark = 0xff131313.toInt()

    private fun scene(exterior: (Int,Int) -> Int): TablePhoto {
        val pixels = IntArray(720 * 1280) { i ->
            val x = i % 720
            val y = i / 720
            when {
                x !in 80..639 || y !in 80..1199 -> exterior(x,y)
                hypot(x - 194.0,y - 287.0) < 13 -> -1
                hypot(x - 433.0,y - 777.0) < 13 -> dark
                else -> green
            }
        }
        return TablePhoto(frame,pixels)
    }

    @Test
    fun floorWrappingTheTableCannotBlockAnExplicitCropOrAffectItsCandidates() {
        val clean = ClothAssist.locate(scene { _,_ -> dark },camera)
        assertEquals(2,clean.size)
        val floor = scene { x,y ->
            if (x !in 56..662 || y !in 52..1227) blue else dark
        }
        assertTrue(ClothAssist.survey(floor,table).ambiguous)
        assertTrue(ClothAssist.corners(floor,table).isEmpty())
        assertEquals(clean,ClothAssist.locate(floor,camera))
        val picked = ClothAssist.cornersAt(floor,table,ImagePoint(360.0,640.0))
        assertEquals(4,picked.size)
        for ((i, corner) in points.withIndex()) {
            assertEquals(corner.xPx,picked[i].xPx,6.0)
            assertEquals(corner.yPx,picked[i].yPx,6.0)
        }
        assertEquals(2,ClothAssist.locate(floor,CameraCalibration.fit(table,frame,picked)).size)
        for (miss in listOf(
            ImagePoint(194.0,287.0), ImagePoint(10.0,10.0), ImagePoint(70.0,380.0),
            ImagePoint(-.1,320.0), ImagePoint(720.0,1280.0),
        )) assertTrue(ClothAssist.cornersAt(floor,table,miss).isEmpty())
        assertEquals(FrameClarity.Rejected.MULTIPLE,FrameClarity.measure(floor))
    }

    @Test
    fun aTapCannotPromoteAClippedNeighbourOrBridgeAnInteriorIsland() {
        val edge = scene { x,y -> if (x <= 34 && y >= 760) green else dark }
        assertTrue(ClothAssist.cornersAt(edge,table,ImagePoint(22.0,998.0)).isEmpty())
        assertTrue(ClothAssist.corners(edge,table).isEmpty())
        val patch = IntArray(720 * 1280) { i ->
            val x = i % 720
            val y = i / 720
            if (x in 106..174 && y in 723..791) blue else edge.pixel(x,y)
        }
        val blocked = TablePhoto(frame,patch)
        assertTrue(ClothAssist.cornersAt(blocked,table,ImagePoint(350.0,530.0)).isEmpty())
        assertFailsWith<AmbiguousCrop> { ClothAssist.locate(blocked,camera) }
    }

    @Test
    fun eitherCompleteClothCanBeManuallyChosenByAPointButNeitherIsTheAutomaticDefault() {
        val wide = FrameInfo(100,1280,720)
        val photo = TablePhoto(wide,IntArray(1280 * 720) { i ->
            val x = i % 1280
            val y = i / 1280
            when {
                x in 50..349 && y in 60..659 -> blue
                x in 660..979 && y in 40..679 -> green
                else -> dark
            }
        })
        assertTrue(ClothAssist.corners(photo,table).isEmpty())
        for ((x,first) in listOf(200.0 to 50.0,820.0 to 660.0)) {
            val found = ClothAssist.cornersAt(photo,table,ImagePoint(x,350.0))
            assertEquals(4,found.size)
            assertEquals(first,found[0].xPx,6.0)
            assertEquals(first + if (x < 500) 300.0 else 320.0,found[1].xPx,6.0)
        }
    }

    @Test
    fun manySeparateSignsOutsideTheSelectionDoNotBlockOrBypassACrop() {
        val signs = scene { x,y -> if (x in 12..61 && y % 110 in 11..78) blue else dark }
        assertTrue(ClothAssist.regions(signs).size > 8)
        assertTrue(ClothAssist.corners(signs,table).isEmpty())
        val wider = CameraCalibration.fit(table, frame,points.map {
            if (it.xPx == 80.0) it.copy(xPx = 50.0) else it
        })
        assertFailsWith<AmbiguousCrop> { ClothAssist.locate(signs,wider) }
        assertEquals(ClothAssist.locate(scene { _,_ -> dark },camera),ClothAssist.locate(signs,camera))
    }
}
