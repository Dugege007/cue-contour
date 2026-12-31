package io.github.dugege007.cuecontour

import android.content.res.Configuration
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dugege007.cuecontour.core.*
import io.github.dugege007.cuecontour.ui.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ShotBoardTest {
    @get:Rule val rule = createComposeRule()

    private val cue = Ball("cue", BallKind.CUE, TablePoint(630.0, 1400.0))
    private val solid = Ball("1", BallKind.SOLID, TablePoint(330.0, 1290.0))
    private val stripe = Ball("9", BallKind.STRIPE, TablePoint(930.0, 1300.0))
    private val eight = Ball("8", BallKind.EIGHT, TablePoint(630.0, 450.0))
    private val hidden = Ball("2", BallKind.SOLID, TablePoint(630.0, 200.0))
    private var state by mutableStateOf(TrainingSession(
        LayoutDraft(Practice.table, listOf(cue, solid, stripe, eight, hidden)), 17, true,
    ))

    private fun launch() {
        rule.setContent {
            CueContourTheme(Skin.Graphite) {
                TrainingBoard(state, { state = it }, {}, null, "测试", "合成")
            }
        }
    }

    private fun click(text: String) = rule.onNodeWithText(text).performScrollTo().performClick()

    @Test
    fun travelChoiceKeepsTheRouteAndDisappearsWhenEditing() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val prefs = ViewOptions(context)
        val initial = prefs.travelMode
        val contact = prefs.contact
        try {
            if (!contact) prefs.toggleContact()
            prefs.chooseTravel(CueMotion.STUN)
            state = TrainingSession.random(Drill.HALF.seed).getOrThrow()
            launch()
            val original = stats()
            fun choose(tag: String) {
                click("视图")
                rule.onNodeWithTag("travel-$tag").performScrollTo().performClick()
                rule.onNodeWithText("完成").performClick()
                assertEquals(original, stats())
            }
            rule.onNodeWithTag("travelHint").assertTextContains("定杆", substring = true)
            choose("ROLL")
            rule.onNodeWithTag("travelHint").assertTextContains("滚动", substring = true)
            assertEquals(CueMotion.ROLL, ViewOptions(context).travelMode)
            choose("off")
            rule.onNodeWithTag("travelHint").assertDoesNotExist()
            choose("STUN")
            click("调整球位")
            rule.onNodeWithTag("travelHint").assertDoesNotExist()
        } finally {
            prefs.chooseTravel(initial)
            if (!contact) prefs.toggleContact()
        }
    }
    private fun stats(): String {
        rule.waitUntil(timeoutMillis = 6000) { rule.onAllNodesWithTag("shotStats").fetchSemanticsNodes().size == 1 }
        return rule.onNodeWithTag("shotStats").fetchSemanticsNode().config[SemanticsProperties.Text].first().text
    }
    private fun tap(ball: Ball) {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val wide = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        rule.onNodeWithTag("table").performTouchInput {
            val view = TableMap(Practice.table, Size(width.toFloat(), height.toFloat()), wide)
            click(view.at(ball.center))
        }
    }

    @Test
    fun rapidGroupChangesAndTapOnBlockedBallSelectTheGroupNotTheTarget() {
        launch()
        val full = stats()
        assertTrue(DirectPlanner.analyze(state.draft.confirm(), BallGroup.SOLID).reports
            .any { it.id == hidden.id && it.status == BallStatus.UNREACHABLE })
        tap(stripe)
        rule.onNodeWithText("花色").assertIsSelected()
        assertNotEquals(full, stats())
        tap(cue)
        tap(eight)
        rule.onNodeWithText("花色").assertIsSelected()
        tap(hidden)
        rule.onNodeWithText("全色").assertIsSelected()
        assertEquals(full, stats())
        rule.runOnIdle {
            state = state.choose(BallGroup.STRIPE)
            state = state.choose(BallGroup.SOLID)
            state = state.choose(BallGroup.STRIPE)
        }
        click("全色")
        assertEquals(full, stats())
        click("瞄准示意")
        rule.onNodeWithText("收起瞄准").assertExists()
        click("调整球位")
        rule.onNodeWithTag("shotStats").assertDoesNotExist()
    }

    @Test
    fun switchingBlockedGroupKeepsZoomAndTablePosition() {
        state = TrainingSession.random(Drill.BLOCKED.seed).getOrThrow()
        launch()
        fun waitForBlocked() = rule.waitUntil(6000) {
            rule.onAllNodesWithText("被挡住", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        waitForBlocked()
        val table = rule.onNodeWithTag("table")
        table.performTouchInput {
            down(0, center - Offset(18f, 0f))
            down(1, center + Offset(18f, 0f))
            moveTo(0, center - Offset(72f, 0f))
            moveTo(1, center + Offset(72f, 0f))
            up(1)
            up(0)
        }
        rule.onNodeWithText("全桌").assertIsDisplayed()
        val bounds = table.fetchSemanticsNode().boundsInRoot
        click("花色")
        stats()
        assertEquals(bounds, table.fetchSemanticsNode().boundsInRoot)
        rule.onNodeWithText("全桌").assertIsDisplayed()
        click("全色")
        waitForBlocked()
        assertEquals(bounds, table.fetchSemanticsNode().boundsInRoot)
        rule.onNodeWithText("全桌").assertIsDisplayed()
        rule.onNodeWithTag("shotStats").assertDoesNotExist()
    }

    @Test
    fun emptyGroupRequiresConfirmationAndChangingGroupRevokesIt() {
        state = state.copy(draft = LayoutDraft(Practice.table, listOf(cue, stripe, eight)))
        launch()
        rule.waitUntil(6000) { rule.onAllNodesWithText("确认已清组").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("shotStats").assertDoesNotExist()
        click("确认已清组")
        assertTrue(state.clearConfirmed)
        click("花色")
        assertFalse(state.clearConfirmed)
        click("全色")
        rule.waitUntil(6000) { rule.onAllNodesWithText("确认已清组").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("shotStats").assertDoesNotExist()
    }

    @Test
    fun viewOptionsNeverChangeSelectedPath() {
        launch()
        val text = stats()
        click("视图")
        val original = if (rule.onAllNodes(hasText("球心虚线") and isSelected()).fetchSemanticsNodes().isEmpty())
            "台面渐隐带" else "球心虚线"
        try {
            click("球心虚线")
            rule.onNodeWithText("球心虚线").assertIsSelected()
            rule.onNodeWithText("台面渐隐带").assertIsNotSelected()
            rule.onNodeWithText("单次擦肩试验").performScrollTo().performClick()
            rule.onNodeWithText("完成").performClick()
            assertEquals(text, stats())
        } finally {
            if (rule.onAllNodesWithText(original).fetchSemanticsNodes().isEmpty()) click("视图")
            click(original)
            rule.onNodeWithText("完成").performClick()
        }
    }
}
