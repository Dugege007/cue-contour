package io.github.dugege007.cuecontour

import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dugege007.cuecontour.core.*
import io.github.dugege007.cuecontour.ui.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PracticeCastTest {
    @get:Rule val rule = createComposeRule()
    private var session by mutableStateOf(TrainingSession(
        LayoutDraft(Practice.table, listOf(
            Ball("w", BallKind.CUE, TablePoint(630.0, 1400.0)),
            Ball("a", BallKind.SOLID, TablePoint(330.0, 1290.0)),
            Ball("b", BallKind.STRIPE, TablePoint(930.0, 1300.0)),
            Ball("e", BallKind.EIGHT, TablePoint(630.0, 450.0)),
        )), 17, true,
    ))

    private fun click(text: String) = rule.onNodeWithText(text).performScrollTo().performClick()

    private fun stats(): String {
        rule.waitUntil(6000) { rule.onAllNodesWithTag("shotStats").fetchSemanticsNodes().size == 1 }
        return rule.onNodeWithTag("shotStats").fetchSemanticsNode().config[SemanticsProperties.Text].first().text
    }

    @Test
    fun optionalEffectsKeepTheOriginalPlanAndEditingControls() {
        rule.setContent {
            CueContourTheme(Skin.Felt) {
                TrainingBoard(session, { session = it }, {}, null, "练习局", "合成")
            }
        }
        val original = session
        val text = stats()
        val bounds = rule.onNodeWithTag("table").fetchSemanticsNode().boundsInRoot
        click("视图")
        rule.onNodeWithText("关闭").assertIsSelected()
        click("趣味")
        rule.onNodeWithText("对话气泡").assertIsOn()
        click("对话气泡")
        rule.onNodeWithText("对话气泡").assertIsOff()
        click("16 球角色图鉴")
        rule.onNodeWithText("收起图鉴").assertExists()
        rule.onNodeWithText("完成").performClick()
        assertEquals(text, stats())
        assertEquals(original, session)
        click("视图")
        rule.onNodeWithText("趣味").assertIsSelected()
        click("整活")
        click("对话气泡")
        rule.onNodeWithText("完成").performClick()
        assertEquals(text, stats())
        assertEquals(bounds, rule.onNodeWithTag("table").fetchSemanticsNode().boundsInRoot)
        click("花色")
        assertEquals(BallGroup.STRIPE, session.group)
        assertNotEquals(text, stats())
        click("瞄准示意")
        rule.onNodeWithText("收起瞄准").assertExists()
        click("收起瞄准")
        click("全色")
        assertEquals(text, stats())
        click("视图")
        click("关闭")
        rule.onNodeWithText("对话气泡").assertDoesNotExist()
        rule.onNodeWithText("完成").performClick()
        assertEquals(text, stats())
        click("调整球位")
        rule.onNodeWithText("视图").assertDoesNotExist()
        rule.onNodeWithText("确认球位").assertExists()
    }
}
