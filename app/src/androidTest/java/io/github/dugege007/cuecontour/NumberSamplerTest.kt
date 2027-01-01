package io.github.dugege007.cuecontour

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dugege007.cuecontour.core.*
import io.github.dugege007.cuecontour.capture.*
import io.github.dugege007.cuecontour.ui.NumberCheck
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject

@RunWith(AndroidJUnit4::class)
class NumberSamplerTest {
    @get:Rule val ui = createComposeRule()

    private fun sample(word: String, angle: Float, erased: Boolean = false): DigitRead? {
        val bitmap = Bitmap.createBitmap(144,144,Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val ink = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.drawColor(Color.rgb(52,151,85))
        canvas.rotate(angle,72f,72f)
        ink.color = Color.rgb(24,63,195)
        canvas.drawCircle(72f,72f,56f,ink)
        ink.color = Color.WHITE
        canvas.drawCircle(72f,72f,22f,ink)
        ink.typeface = Typeface.DEFAULT_BOLD
        ink.textSize = 28f
        ink.color = Color.BLACK
        ink.textAlign = Paint.Align.CENTER
        canvas.drawText(word,72f,82f,ink)
        if (erased) {
            ink.color = Color.WHITE
            canvas.drawRect(72f,52f,94f,92f,ink)
        }
        val pixels = IntArray(144*144)
        bitmap.getPixels(pixels,0,144,0,0,144,144)
        return BallDigits.read(TablePhoto(FrameInfo(1,144,144),pixels),ImagePoint(72.0,72.0),56.0)
    }

    @Test fun charactersUseInkAndDoNotRelyOnTheBlueUndercoat() {
        var correct = 0
        for (n in listOf(2,3,4,5,6,8,9,10,11,12,13,14,15)) for (angle in listOf(0f,85f,194f,258f)) {
            val actual = sample("$n",angle)
            if (n == 6 || n == 9) assertNull(actual?.number)
            else if (actual?.number != null) {
                assertEquals("expected $n at $angle got $actual",n,actual.number)
                correct++
            }
        }
        assertTrue("too few complete glyphs: $correct",correct >= 12)
        assertNull(sample("",.0f)?.number)
        assertNull(sample("10",.0f,true)?.number)
    }

    @Test fun labelsRejectUnrecognizedWordsAndRequireExplicitManualCorrection() {
        val mark = NumberInk("推断 10 号",true,146f,92f,16f)
        assertEquals(mark,NumberInk.read(JSONObject(mark.json().toString())))
        assertTrue(runCatching { NumberInk.read(mark.json().put("inferred",false)) }.isFailure)
        val choice = NumberChoice(NumberState.INFERRED,10,NumberSource.PATTERN,mapOf(10 to .9),listOf(100),"test")
        var called = false
        var updated: Int? = null
        ui.setContent { NumberCheck("ball",choice,200L) { called=true; updated=it } }
        ui.onNodeWithText("推断 10 号",substring=true).assertExists()
        ui.onNodeWithText("校正球号").performClick()
        assertFalse(called)
        ui.onNodeWithText("12").performClick()
        assertEquals(12,updated)
        ui.onNodeWithText("校正球号").performClick()
        ui.onNodeWithText("撤下号码").performClick()
        assertNull(updated)
    }
}
