package io.github.dugege007.cuecontour

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dugege007.cuecontour.core.*
import io.github.dugege007.cuecontour.history.*
import io.github.dugege007.cuecontour.ui.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class SurveyOverlayTest {
    @get:Rule val ui = createComposeRule()
    private val folder by lazy {
        File(ApplicationProvider.getApplicationContext<Context>().cacheDir,"feedback-" + newId())
    }
    private val store by lazy { TableArchive(folder) }
    private val rig by lazy { RevisitRig(store).apply { enroll(23) } }
    private val review by lazy { rig.review(23) }

    @After fun finish() { folder.deleteRecursively() }

    private fun capture(
        x: Int, y: Int, changed: Boolean = false, fill: Boolean = false, repeat: Boolean = false,
    ): SurveyFrame {
        val active = review
        val frame = requireNotNull(active.follow(requireNotNull(rig.frame(x,y))))
        val cue = BallObservation(rig.point(520.0,1950.0,28.575),BallKind.CUE,.98)
        val pocket = setOf(PocketId.MIDDLE_RIGHT)
        val checks = ScanChecks(frame.key,frame.camera.info,true,true,
            pockets=if (fill) pocket else emptySet(),changedPockets=if (changed) pocket else emptySet())
        val decision = active.offer(frame,frame.camera.info,listOf(cue),TableZone.entries.toSet(),.99,checks=checks)
        assertEquals(if (repeat) ViewDecision.REPEATED else ViewDecision.ACCEPTED,decision)
        return requireNotNull(active.progress(frame))
    }

    private fun tick() {
        ui.mainClock.advanceTimeBy(48)
        ui.waitForIdle()
    }

    private fun setup() {
        val first = capture(-600,300,changed=true)
        val second = capture(600,260)
        assertEquals(5,first.pockets.size)
        assertFalse(first.valid(rig.now))
        assertEquals(6,second.rails.size)
        assertFalse(second.ready)
    }

    @Test
    fun matchedTableOnlyBorrowsStaticPartsAndNeverBorrowsCompletedBallCoverage() {
        val first = capture(-650,320)
        assertTrue(first.returning)
        assertEquals(6,first.rails.size)
        assertEquals(6,first.pockets.size)
        assertFalse(first.ready)
        assertEquals(1,first.fusion.acceptedViews)
        assertFalse(capture(560,350).ready)
        val direct = capture(80,-640)
        assertTrue(direct.ready)
        assertEquals(direct.frame.stampNs,direct.completedNs)
        assertEquals(1,direct.fusion.estimate.balls.size)
        review.realign()
        assertFalse(direct.valid(rig.now))
        assertNull(review.follow(requireNotNull(rig.frame(625,0))))
        val resumed = capture(-560,-365)
        assertTrue(resumed.ready)
        assertNull(resumed.completedNs)
        store.forget(review.entry.head)
        assertFalse(resumed.valid(rig.now))
    }

    @Test
    fun missingPocketThenCompleteThenLosePoseShowsOneCheckAndRecordingRemainsTouchable() {
        setup()
        val gap = capture(80,-640)
        assertFalse(gap.ready)
        var shown by mutableStateOf(gap)
        var stops = 0
        var taps = 0
        var automatic = false
        var practice by mutableStateOf(false)
        var reduce by mutableStateOf(true)
        ui.mainClock.autoAdvance = false
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f,1.35f)) {
                CueContourTheme(if (practice) Skin.Felt else Skin.Graphite) {
                    Box(Modifier.requiredSize(488.dp,560.dp).testTag("view").background(Color(0xff15443c))) {
                        val record = RecordControls(true,false,false,true,"无声录像",null) { stops++ }
                        RecordButtonAtBottom(record)
                        SurveyOverlay(shown,null,{ rig.now },Modifier.matchParentSize(),name="训练桌",
                            bottom=66.dp,simplify=reduce)
                        Box(Modifier.align(Alignment.BottomStart)) {
                            SurveyReviewButton(shown,{ rig.now }) { draft, ready ->
                                taps++
                                automatic = ready
                                assertEquals(1,draft.balls.size)
                            }
                        }
                    }
                }
            }
        }
        tick()
        ui.onNodeWithText("右中袋",substring=true).assertExists()
        ui.onNodeWithText("袋 5/6",substring=true).assertExists()
        ui.onNodeWithTag("surveyCheck",useUnmergedTree=true).assertDoesNotExist()
        ui.onNodeWithText("手动核对").performClick()
        tick()
        assertEquals(1,taps)
        assertFalse(automatic)
        ui.onNodeWithTag("record").performTouchInput { click(center) }
        tick()
        assertEquals(1,stops)
        val done = capture(-580,-400,fill=true)
        assertTrue(done.ready)
        ui.runOnIdle { shown=done; practice=true; reduce=false }
        tick()
        ui.onNodeWithText("扫描完成 · 请核对球位").assertExists()
        ui.onNodeWithTag("surveyCheck",useUnmergedTree=true).assertExists()
        ui.onNodeWithText("核对球位").performClick()
        tick()
        assertEquals(2,taps)
        assertTrue(automatic)
        rig.now += 101_000_000
        tick()
        ui.onNodeWithText("请重新对齐").assertExists()
        ui.onNodeWithTag("surveyCheck",useUnmergedTree=true).assertDoesNotExist()
        ui.onNodeWithTag("surveyInk").assertDoesNotExist()
        ui.onNodeWithText("核对球位").assertDoesNotExist()
        assertEquals(2,taps)
    }

    @Composable
    private fun BoxScope.RecordButtonAtBottom(record: RecordControls) {
        Box(Modifier.align(Alignment.BottomEnd)) { RecordButton(record) }
    }

    @Test
    fun pixelsCloseThenFadeOnNewFramesAndReducedMotionDoesNotWait() {
        setup()
        var shown by mutableStateOf(capture(0,-600,fill=true))
        val start = requireNotNull(shown.completedNs)
        var reduce by mutableStateOf(false)
        ui.mainClock.autoAdvance = false
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Box(Modifier.requiredSize(488.dp,560.dp).background(Color.Black).testTag("previewPixels")) {
                    SurveyOverlay(shown,null,{ rig.now },Modifier.matchParentSize(),bottom=56.dp,simplify=reduce)
                }
            }
        }
        fun countBright(): Int {
            tick()
            val pixels = ui.onNodeWithTag("previewPixels").captureToImage().toPixelMap()
            var n = 0
            for (y in 110 until pixels.height) for (x in 0 until pixels.width) {
                val color = pixels[x,y]
                if (color.green > .4f) {
                    assertTrue("录像保留区",y < 504)
                    n++
                }
            }
            return n
        }
        fun step(n: Int) {
            var last = shown
            repeat(n) { last = capture(0,-600,repeat=true) }
            assertEquals(start,last.completedNs)
            ui.runOnIdle { shown=last }
        }
        assertEquals(0,countBright())
        step(6)
        assertEquals(180_000_000L,rig.now-start)
        assertTrue(countBright() > 200)
        step(14)
        assertEquals(600_000_000L,rig.now-start)
        assertEquals(0,countBright())
        ui.onNodeWithText("扫描完成 · 请核对球位").assertExists()
        ui.runOnIdle { reduce=true }
        assertTrue(countBright() > 200)
        ui.runOnIdle { rig.active=false }
        assertEquals(0,countBright())
        ui.onNodeWithText("扫描完成",substring=true).assertDoesNotExist()
    }

    @Test
    fun cameraWindowMismatchAmbiguityManualModeAndAimingHideAllSpaceMarks() {
        val one = capture(-580,210)
        var pause by mutableStateOf<SurveyPause?>(null)
        ui.mainClock.autoAdvance=false
        ui.setContent {
            SurveyOverlay(one,pause,{ rig.now },Modifier.size(180.dp,200.dp))
        }
        tick()
        ui.onNodeWithText("请重新对齐").assertExists()
        for (reason in listOf(SurveyPause.SEARCH,SurveyPause.MOVING,SurveyPause.MANUAL,SurveyPause.AIM)) {
            ui.runOnIdle { pause=reason }
            tick()
            ui.onNodeWithTag("surveyInk").assertDoesNotExist()
            if (reason == SurveyPause.AIM) ui.onNodeWithTag("surveyStatus").assertDoesNotExist()
            else ui.onNodeWithText(reason.label).assertExists()
        }
    }
}
