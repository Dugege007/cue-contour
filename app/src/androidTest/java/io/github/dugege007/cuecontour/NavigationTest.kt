package io.github.dugege007.cuecontour

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NavigationTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun historyCanBeOpenedWithoutStartingTrainingOrRequestingCamera() {
        compose.onNodeWithText("历史记录").performScrollTo().performClick()
        compose.onNodeWithText("仅保存在这台设备").assertIsDisplayed()
        compose.onNodeWithTag("preview").assertDoesNotExist()
        compose.onNodeWithContentDescription("返回首页").performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.home_title)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun themeChoiceIsExclusiveAndSurvivesRecreation() {
        val settings = compose.activity.getString(R.string.settings)
        val black = compose.activity.getString(R.string.skin_graphite)
        val green = compose.activity.getString(R.string.skin_felt)
        val back = compose.activity.getString(R.string.back_home)
        val home = compose.activity.getString(R.string.home_title)
        compose.onNodeWithContentDescription(settings).performScrollTo().performClick()
        compose.onNodeWithText(green).performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithText(black).assertIsNotSelected()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithText(green).assertIsSelected()
        compose.onNodeWithText(black).performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithText(green).assertIsNotSelected()
        compose.onNodeWithText(back).performScrollTo().performClick()
        compose.onNodeWithText(home).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun practiceNumberCanBeReplayedAfterChangingTables() {
        compose.onNodeWithText("随机练习").performScrollTo().performClick()
        val code = detail().substringAfter('#').substringBefore(' ')
        compose.onNodeWithText("换一局").performClick()
        val changed = detail()
        compose.onNodeWithTag("detail").performClick()
        compose.onNodeWithTag("seed").performTextReplacement("")
        compose.onNodeWithText("生成球局").assertIsNotEnabled()
        compose.onNodeWithTag("seed").performTextReplacement(code)
        compose.onNodeWithText("生成球局").performClick()
        assertNotEquals(changed, detail())
        compose.onNodeWithText("#$code", substring = true).assertExists()
    }

    @Test
    fun selectingHalfBallDrillCanBeCancelledAndReplayed() {
        compose.onNodeWithText("随机练习").performScrollTo().performClick()
        val initial = detail()
        compose.onNodeWithTag("detail").performClick()
        compose.onNodeWithText("半球切").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithText("取消").performClick()
        assertEquals(initial, detail())
        compose.onNodeWithTag("detail").performClick()
        compose.onNodeWithText("半球切").performScrollTo().performClick()
        compose.onNodeWithText("生成球局").performClick()
        assertEquals("123", detail().substringAfter('#').substringBefore(' '))
        compose.waitUntil(9000) { compose.onAllNodesWithTag("shotStats").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("厚度 50%", substring = true).assertExists()
        compose.onNodeWithText("全色").assertIsSelected()
        compose.onNodeWithText("花色").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithText("厚度 50%", substring = true).assertDoesNotExist()
    }

    @Test
    fun tableSelectionIsExclusiveAndPinchCanReset() {
        fun settings() = compose.onNodeWithContentDescription("设置").performScrollTo().performClick()
        fun click(text: String) = compose.onNodeWithText(text).performScrollTo().performClick()
        settings()
        val original = if (compose.onAllNodes(isSelected() and hasText("九尺 · 1260"))
                .fetchSemanticsNodes().isEmpty()) "华彩 · 1270" else "九尺 · 1260"
        try {
            click("华彩 · 1270")
            compose.activityRule.scenario.recreate()
            compose.onNodeWithText("华彩 · 1270").assertIsSelected()
            click("返回首页")
            click("随机练习")
            compose.onNodeWithText("1270 mm", substring = true).assertIsDisplayed()
            compose.onNodeWithTag("table").performTouchInput {
                down(0, center - Offset(18f, 0f))
                down(1, center + Offset(18f, 0f))
                moveTo(0, center - Offset(72f, 0f))
                moveTo(1, center + Offset(72f, 0f))
                up(1)
                up(0)
            }
            compose.onNodeWithText("全桌").performClick()
            compose.onNodeWithText("全桌").assertDoesNotExist()
        } finally {
            compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            settings()
            click(original)
        }
    }

    private fun detail() = compose.onNodeWithTag("detail").fetchSemanticsNode()
        .config[SemanticsProperties.Text].single().text

    @Test
    fun practiceCanRecreateWithoutResamplingOrRequiringCamera() {
        listOf("手动摆球", "球局确认", "球路分析").forEach { compose.onNodeWithText(it).assertDoesNotExist() }
        compose.onNodeWithText("随机练习").performScrollTo().performClick()
        val initial = detail()
        compose.onNodeWithText("换一局").performClick()
        val next = detail()
        assertNotEquals(initial, next)
        compose.activityRule.scenario.recreate()
        assertEquals(next, detail())
        compose.onNodeWithTag("table").assertIsDisplayed()
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText("中式八球").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("扫描球桌").performScrollTo().performClick()
        compose.onNodeWithTag("table").assertDoesNotExist()
        compose.onNodeWithText("选择照片").assertIsDisplayed()
        compose.onNodeWithText("随机练习").assertDoesNotExist()
        compose.onNodeWithContentDescription("返回首页").performClick()
        compose.onNodeWithText("中式八球").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun editRejectsMissingCueAndUndoRestoresSnapshot() {
        fun click(text: String) = compose.onNodeWithText(text).performScrollTo().performClick()
        click("随机练习")
        click("调整球位")
        click("下一颗")
        click("移除")
        compose.onNodeWithText("缺少母球").assertIsDisplayed()
        compose.onNodeWithText("确认球位").assertIsNotEnabled()
        compose.activityRule.scenario.recreate()
        click("撤销")
        click("确认球位")
        compose.onNodeWithText("调整球位").assertIsDisplayed()
        compose.onNodeWithText("全色").assertIsSelected()
    }
}
