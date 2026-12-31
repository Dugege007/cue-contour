package io.github.dugege007.cuecontour

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dugege007.cuecontour.core.*
import io.github.dugege007.cuecontour.ui.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class AimingHudTest {
    @get:Rule val ui = createComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val name = "aiming-test-" + UUID.randomUUID()
    private val settings by lazy { context.getSharedPreferences(name,Context.MODE_PRIVATE) }
    private val options by lazy { ViewOptions(settings) }
    private var stops = 0
    private var requested: ScanExit? = null
    private var green by mutableStateOf(false)
    private var font by mutableFloatStateOf(1f)
    private var dimensions by mutableStateOf(640 to 720)
    private lateinit var rig: AimingRig

    @After fun finish() { context.deleteSharedPreferences(name) }

    private fun draw() {
        ui.mainClock.advanceTimeBy(64)
        ui.waitForIdle()
    }

    private fun setup(empty: Boolean = false) {
        rig = AimingRig(empty)
        rig.ready()
        rig.scene.recording = true
        ui.mainClock.autoAdvance = false
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f,font)) {
                CueContourTheme(if (green) Skin.Felt else Skin.Graphite) {
                    Box(Modifier.fillMaxSize(),contentAlignment = Alignment.Center) {
                        Box(Modifier.requiredSize(dimensions.first.dp,dimensions.second.dp)
                            .background(Color(0xff093c30)).testTag("window")) {
                            val view = rig.session.observed
                            Canvas(Modifier.matchParentSize()) {
                                if (view != null && view.valid(rig.scene.now)) {
                                    for (ball in rig.layout.balls) {
                                        val at = rig.screen(ball)
                                        drawBall(ball.kind,Offset(at.xPx.toFloat(),at.yPx.toFloat()),6f,ball.id)
                                    }
                                }
                            }
                            val active = RecordControls(true,false,false,true,"相机原画 · 无声",null) { stops++ }
                            AimingHud(rig.session,active,{ requested = it },Modifier.matchParentSize(),options)
                        }
                    }
                }
            }
        }
        draw()
    }

    private fun click(label: String) {
        ui.onNodeWithText(label).performClick()
        draw()
    }

    private fun menu(label: String) {
        val option = ui.onNodeWithText(label)
        // 时钟由用例驱动。先显式滚动并推进动画，避免 performScrollTo 等待自身尚未放行的下一帧。
        val scroller = ui.onNode(hasScrollAction())
        val clip = scroller.fetchSemanticsNode().boundsInRoot
        val node = option.fetchSemanticsNode()
        val y = node.positionInRoot.y + node.size.height/2f
        if (y < clip.top+20 || y > clip.bottom-20) {
            scroller.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f,y-clip.center.y) }
            ui.mainClock.advanceTimeBy(720)
            draw()
        }
        option.assertIsDisplayed().performTouchInput { click(center) }
        draw()
    }

    private fun tap(point: ImagePoint) {
        ui.onNodeWithTag("aimPreview").performTouchInput {
            click(Offset(point.xPx.toFloat(),point.yPx.toFloat()))
        }
        draw()
    }

    private fun solved() {
        ui.waitUntil(10000) {
            ui.mainClock.advanceTimeBy(32)
            rig.session.analysis != null
        }
        draw()
    }

    private fun stop() {
        ui.onNodeWithTag("recordStatus").assertIsDisplayed()
        ui.onNodeWithTag("record").assertIsDisplayed().performTouchInput { click(center) }
        draw()
    }

    @Test
    fun unmarkedBallSwitchesGroupAndAnOverlappingTouchRequiresConfirmationEvenWhileRecording() {
        setup()
        with(rig) {
            val first = session.request
            tap(screen(white))
            ui.onNodeWithText("母球 · 点全色球或花色球换组").assertExists()
            tap(screen(eight))
            tap(ImagePoint(100.0,95.0))
            click("视图")
            tap(screen(blue))
            assertSame(first,session.request)
            if (ui.onAllNodesWithTag("aimMenu").fetchSemanticsNodes().isNotEmpty()) click("收起")
            tap(screen(blue))
            solved()
            assertEquals(BallGroup.STRIPE,session.request.group)
            tap(screen(blue))
            assertEquals(2L,session.request.number)
            tap(ImagePoint(256.0,264.0))
            ui.onNodeWithTag("aimMagnifier").assertIsDisplayed()
            assertEquals(BallGroup.STRIPE,session.request.group)
            stop()
            assertEquals(1,stops)
            click("选全色球")
            solved()
            assertEquals(BallGroup.SOLID,session.request.group)
            assertEquals(3L,session.request.number)
            tap(ImagePoint(256.0,264.0))
            scene.registration.stop()
            draw()
            ui.onNodeWithTag("aimMagnifier").assertDoesNotExist()
            click("收起")
            tap(screen(blue))
            assertEquals(3L,session.request.number)
            ui.onNodeWithText("请重新对齐").assertExists()
            click(session.profile.title)
            assertEquals(ScanExit.SWITCH,requested)
            assertTrue(scene.recording)
        }
    }

    @Test
    fun stylesPersistWithGuideHiddenAndCurrentRouteSurvivesMenusAndGroupControls() {
        settings.edit().putInt("guide",2).putString("automaticAim","bad").apply()
        setup()
        val session = rig.session
        val plan = requireNotNull(session.currentPlan)
        assertEquals(LineStyle.RIBBON,options.style)
        assertTrue(options.automaticAim && options.contact)
        click("视图")
        menu("球路")
        assertEquals(HudMode.ROUTE,session.mode)
        click("视图")
        menu("显示击球点")
        menu("球心虚线")
        assertFalse(options.contact)
        menu("自动瞄准示意")
        stop()
        assertEquals(1,stops)
        menu("击球点")
        assertEquals(HudMode.CONTACT,session.mode)
        val restored = ViewOptions(settings)
        assertFalse(restored.contact || restored.automaticAim)
        assertEquals(LineStyle.DASH,restored.style)
        click("视图")
        menu("显示击球点")
        menu("目标球")
        assertEquals(HudMode.TARGET,session.mode)
        assertTrue(ViewOptions(settings).contact)
        assertEquals(LineStyle.DASH,options.style)
        assertSame(plan,session.currentPlan)
        ui.onNodeWithTag("aimPlan").performClick()
        draw()
        ui.onNodeWithText("当前方案").assertExists()
        stop()
        assertEquals(2,stops)
        click("收起")
        assertSame(plan,session.currentPlan)
    }

    @Test
    fun upperHalfIsTransparentAndKeepsThicknessAcrossTurnsThenMovementRevokesWithoutStoppingVideo() {
        setup()
        with(rig) {
            val analysis = requireNotNull(session.analysis)
            val route = analysis.plans.indexOfFirst { it.pocketId == PocketId.TOP_LEFT }
            ui.runOnIdle { session.route(analysis,route) }
            click("视图")
            menu("瞄准")
            assertEquals(HudMode.AIM,session.mode)
            fun advance(frames: Int) {
                ui.runOnIdle { repeat(frames) { requireNotNull(next()) } }
                draw()
            }
            fun verifyOverlap() {
                val box = ui.onNodeWithTag("aimOverlap").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                val window = ui.onNodeWithTag("window").fetchSemanticsNode().boundsInRoot
                assertTrue(box.bottom <= window.center.y+.5f && box.top >= window.top+47f)
                val image = ui.onNodeWithTag("window").captureToImage().toPixelMap()
                assertEquals(width,image.width)
                assertEquals(height,image.height)
                assertEquals(image[10,60],image[width-20,70])
                val lit = (55 until height/2).sumOf { y ->
                    (width/2-80 until width/2+80).count { x -> image[x,y].red > .75f }
                }
                assertTrue("aim pixels $lit",lit > 80)
                ui.onNodeWithText("厚度",substring=true).assertIsDisplayed()
            }
            advance(1)
            advance(13)
            verifyOverlap()
            val before = session.currentPlan
            for (rotation in listOf(90,270,180)) {
                ui.runOnIdle {
                    width = if (rotation == 180) 320 else 640
                    height = if (rotation == 180) 640 else 320
                    turn = rotation
                    green = !green
                    font = 1.4f
                    dimensions = width to height
                    requireNotNull(next())
                }
                draw()
                verifyOverlap()
                assertSame(before,session.currentPlan)
            }
            click("视图")
            menu("自动瞄准示意")
            click("收起")
            ui.onNodeWithTag("aimOverlap").assertDoesNotExist()
            click("视图")
            menu("自动瞄准示意")
            click("收起")
            advance(1)
            advance(13)
            verifyOverlap()
            ui.runOnIdle { session.observe(witness(true)) }
            draw()
            ui.onNodeWithTag("aimOverlap").assertDoesNotExist()
            ui.onNodeWithText("球已移动",substring=true).assertExists()
            stop()
            assertEquals(1,stops)
            assertNull(session.analysis)
            click("重扫")
            assertEquals(ScanExit.RESCAN,requested)
        }
    }

    @Test
    fun emptyGroupNeedsExplicitConfirmationAndTrackingLossEvenAtFrozenTimeClearsTheOverlay() {
        setup(empty = true)
        assertNull(rig.session.currentPlan)
        click("视图")
        ui.onNodeWithText("球路").assertIsNotEnabled()
        click("收起")
        ui.onNodeWithTag("aimPlan").performClick()
        draw()
        click("确认已清组")
        solved()
        assertTrue(requireNotNull(rig.session.analysis).clearConfirmed)
        click("花色")
        solved()
        assertFalse(rig.session.request.clear)
        click("全色")
        solved()
        assertNull(rig.session.currentPlan)
        rig.scene.registration.stop()
        draw()
        ui.onNodeWithText("请重新对齐").assertExists()
        ui.onNodeWithTag("aimPlan").assertIsNotEnabled()
        stop()
        assertEquals(1,stops)
    }
}
