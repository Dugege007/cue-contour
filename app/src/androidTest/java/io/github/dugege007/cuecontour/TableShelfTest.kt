package io.github.dugege007.cuecontour

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dugege007.cuecontour.core.*
import io.github.dugege007.cuecontour.history.*
import io.github.dugege007.cuecontour.ui.*
import java.io.File
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TableShelfTest {
    @get:Rule val ui = createComposeRule()
    private val root by lazy {
        File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "shelf-${newId()}")
    }
    private val store by lazy { TableArchive(root) }
    private fun click(label: String) = ui.onNodeWithText(label).performScrollTo().performClick()
    private fun waitFor(label: String) = ui.waitUntil(15000) {
        ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
    }
    @After fun cleanTestOnly() { root.deleteRecursively() }

    @Test
    fun createRotateEditCompareUndoAndForgetOneReferenceWithoutCamera() {
        ui.setContent {
            CompositionLocalProvider(LocalTables provides store) {
                TableShelf(TableProfiles.STUDY, back = {})
            }
        }
        waitFor("还没有保存球桌")
        ui.onNodeWithText("添加球桌").performClick()
        ui.onNodeWithTag("tableName").performTextInput("三号")
        ui.onNodeWithTag("tableWidth").performTextReplacement("8")
        ui.onNodeWithText("保存到本机").assertIsNotEnabled()
        ui.onNodeWithTag("tableWidth").performTextReplacement("1264")
        ui.onNodeWithText("保存到本机").performClick()
        waitFor("第 1 版")
        ui.onNodeWithText("1264 mm").assertExists()
        ui.onNodeWithText("手动指定 · 已锁定").assertExists()
        click("转 90°")
        ui.onNodeWithTag("tablePreview").assertContentDescriptionEquals("球桌预览，已旋转 153 度")
        ui.onNodeWithText("修改").performClick()
        ui.onNodeWithTag("tableName").performTextReplacement("窗旁")
        ui.onNodeWithTag("tableWidth").performTextReplacement("1270")
        ui.onNodeWithText("保存新版本").performClick()
        waitFor("第 2 版")
        waitFor("对比上一版")
        click("对比上一版")
        ui.onNodeWithText("上一版 · 三号").assertExists()
        ui.onNodeWithText("1264 mm").assertExists()
        click("查看当前版")
        ui.onNodeWithText("1270 mm").assertExists()
        click("撤回到上一版")
        ui.onNodeWithText("确认撤回").performClick()
        waitFor("第 1 版")
        assertEquals("三号", TableArchive(root).catalog().entries.single().current.name)
        click("忘记这张桌")
        ui.onNodeWithText("取消").performClick()
        assertEquals(1, store.catalog().entries.size)
        click("忘记这张桌")
        ui.onNodeWithText("确认忘记").performClick()
        waitFor("还没有保存球桌")
        assertTrue(TableArchive(root).catalog().entries.isEmpty())
    }
}
