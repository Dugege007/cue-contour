package io.github.dugege007.cuecontour

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dugege007.cuecontour.core.*
import io.github.dugege007.cuecontour.ui.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.sqrt

@RunWith(AndroidJUnit4::class)
class TravelOpacityTest {
    @Test fun aHeadOnBankNeverDarkensWhereTheBallRetracesItsPath() {
        val table = TableProfiles.STUDY.table
        val ghost = TablePoint(1100.0, 1030.0)
        val cue = TablePoint(800.0, 1030.0 + 600 * sqrt(.75))
        val target = TablePoint(1100.0, 1030.0 - table.ballDiameterMm)
        val aim = requireNotNull(CueAim.solve(cue, target, TablePoint(1100.0, 700.0), table.ballDiameterMm))
        val layout = ConfirmedLayout(table, listOf(
            Ball("c", BallKind.CUE, cue), Ball("t", BallKind.SOLID, target),
        ))
        val trace = requireNotNull(aim.travel(layout, CueMotion.STUN))
        assertEquals(2, trace.legs.size)
        val size = Size(720f, 1350f)
        val map = TableMap(table, size, false)
        for (style in LineStyle.entries) {
            val bitmap = ImageBitmap(720, 1350)
            CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(bitmap), size) {
                drawTravel(trace, style, map, 3f)
            }
            val pixels = IntArray(720 * 1350)
            bitmap.asAndroidBitmap().getPixels(pixels, 0, 720, 0, 0, 720, 1350)
            val peak = pixels.maxOf { it ushr 24 }
            val band = style == LineStyle.RIBBON
            assertTrue("peak $style = $peak", peak in if (band) 54..57 else 125..129)
            val midpoint = map.at(TablePoint(ghost.xMm + 65.7, ghost.yMm))
            val measured = pixels[midpoint.y.toInt() * 720 + midpoint.x.toInt()] ushr 24
            val expected = travelOpacity(65.7 / 300, band) * 255
            assertEquals(expected, measured.toDouble(), 2.5)
        }
    }
}
