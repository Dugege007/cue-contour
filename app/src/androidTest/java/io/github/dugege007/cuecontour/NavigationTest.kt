package io.github.dugege007.cuecontour

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NavigationTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun trainingEntriesShowUnavailableNoticeAndReturnHome() {
        val entries = listOf(
            R.string.scan, R.string.manual, R.string.confirm,
            R.string.analysis, R.string.history,
        )
        val home = compose.activity.getString(R.string.home_title)
        val unavailable = compose.activity.getString(R.string.unavailable)
        val back = compose.activity.getString(R.string.back_home)

        entries.forEach { entry ->
            val title = compose.activity.getString(entry)
            compose.onNodeWithText(title).performScrollTo().performClick()
            compose.onNodeWithText(unavailable).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(title).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(back).performScrollTo().performClick()
            compose.onNodeWithText(home).performScrollTo().assertIsDisplayed()
        }
    }

    @Test
    fun themeChoiceIsExclusiveAndSurvivesRecreation() {
        val settings = compose.activity.getString(R.string.settings)
        val black = compose.activity.getString(R.string.skin_graphite)
        val green = compose.activity.getString(R.string.skin_felt)
        val back = compose.activity.getString(R.string.back_home)
        val home = compose.activity.getString(R.string.home_title)
        compose.onNodeWithText(settings).performScrollTo().performClick()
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
    fun routeSurvivesActivityRecreationAndSystemBack() {
        val analysis = compose.activity.getString(R.string.analysis)
        val description = compose.activity.getString(R.string.analysis_description)
        val home = compose.activity.getString(R.string.home_title)
        compose.onNodeWithText(analysis).performScrollTo().performClick()
        compose.onNodeWithText(description).performScrollTo().assertIsDisplayed()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithText(description).performScrollTo().assertIsDisplayed()
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText(home).performScrollTo().assertIsDisplayed()
    }
}
