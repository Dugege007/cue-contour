package io.github.dugege007.cuecontour

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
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
    fun familyConsentStartsOffRequiresEachVersionAndDoesNotResumeOnReenable() {
        val family = TableFamily(RailMount.BOLTED,NoseDatum.INSIDE_GAUGE,1260,84,86,29,35)
        val rig = RevisionRig(store,76,family=family)
        val current = store.accept(rig.pending(),true)
        ui.setContent {
            CompositionLocalProvider(LocalTables provides store) { TableShelf(TableProfiles.STUDY,back={}) }
        }
        waitFor("训练桌")
        ui.onNodeWithTag("familyCounts").assertDoesNotExist()
        ui.onNodeWithTag("familyOptIn").performScrollTo().assertIsOff().performClick()
        waitFor("尚未选择球桌。手动档案和模板不参与。")
        ui.onNodeWithTag("table-${current.head.id}").performScrollTo().performClick()
        waitFor("对比上一版")
        click("对比上一版")
        ui.onNodeWithTag("contributeDesk").assertDoesNotExist()
        click("查看当前版")
        ui.onNodeWithTag("contributeDesk").performScrollTo().assertIsOff().performClick()
        ui.waitUntil(15000) {
            ui.onAllNodes(hasTestTag("contributeDesk") and isOn() and isEnabled()).fetchSemanticsNodes().size == 1
        }
        ui.onNodeWithContentDescription("返回球桌列表").performClick()
        ui.onNodeWithTag("familyCounts").performScrollTo().assertTextContains("已选 1 张",substring=true)
        ui.onNodeWithTag("familyOptIn").performScrollTo().assertIsOn().performClick()
        ui.waitUntil(15000) {
            ui.onAllNodesWithTag("familyCounts").fetchSemanticsNodes().isEmpty()
        }
        ui.onNodeWithTag("familyOptIn").assertIsOff().performClick()
        waitFor("尚未选择球桌。手动档案和模板不参与。")
        val loaded = TableArchive(root).catalog()
        assertFalse(loaded.families.participating(loaded.entries.single()))
    }

    @Test
    fun restoringEditorKeepsSameRevisionAndDiscardsDraftAfterAnInterveningUndo() {
        val original = store.create("修订",TableShape.template(TableProfiles.STUDY.table))
        val restore = StateRestorationTester(ui)
        restore.setContent {
            CompositionLocalProvider(LocalTables provides store) { TableShelf(TableProfiles.STUDY,back={}) }
        }
        waitFor("修订")
        ui.onNodeWithTag("table-${original.head.id}").performClick()
        click("校对袋肩")
        ui.onNodeWithTag("jawRadius").performScrollTo().performTextReplacement("28")
        restore.emulateSavedInstanceStateRestore()
        waitFor("校对一侧袋肩")
        ui.onNodeWithTag("jawRadius").assertTextContains("28")
        val other = store.revise(original.head,"新名",original.current.shape)
        val restored = store.undo(other.head)
        restore.emulateSavedInstanceStateRestore()
        waitFor("球桌档案已变化，已关闭旧版编辑。请核对当前版。")
        ui.onNodeWithTag("jawRadius").assertDoesNotExist()
        assertEquals(restored.head,store.catalog().entries.single().head)
    }

    @Test
    fun manualJawChecksRangeComparesAndLocksOnlyTheEditedSideBeforeUndo() {
        val original = store.create("手填",TableShape.template(TableProfiles.STUDY.table))
        ui.setContent {
            CompositionLocalProvider(LocalTables provides store) {
                TableShelf(TableProfiles.STUDY,back={})
            }
        }
        waitFor("手填")
        ui.onNodeWithTag("table-${original.head.id}").performClick()
        click("校对袋肩")
        ui.onNodeWithTag("jawRadius").performScrollTo().performTextReplacement("80")
        ui.onNodeWithText("复核变化").assertIsNotEnabled()
        ui.onNodeWithTag("jawRadius").performTextReplacement("28")
        ui.onNodeWithText("复核变化").performClick()
        ui.onNodeWithText("圆弧半径  29 → 28 mm",substring=true).assertExists()
        ui.onNodeWithTag("jawProfile").performScrollTo().assertIsDisplayed()
        click("查看原版")
        ui.onNodeWithText("采纳新版本").assertIsNotEnabled()
        click("查看候选")
        ui.onNodeWithText("暂不采纳").performClick()
        assertEquals(original.head,store.catalog().entries.single().head)
        ui.onNodeWithText("复核变化").performClick()
        ui.onNodeWithText("采纳新版本").performClick()
        waitFor("第 2 版")
        val model = TableArchive(root).catalog().entries.single().current.shape
        val target = ShoulderSite(RailId.RIGHT_TOP,false)
        val changed = requireNotNull(target.jaw(model))
        assertEquals(28.0,changed.radius.mm,.0)
        assertTrue(changed.radius.locked)
        assertEquals(Evidence.MANUAL,changed.radius.source)
        assertFalse(changed.tangent.locked)
        assertEquals(target.neighbour.jaw(original.current.shape),target.neighbour.jaw(model))
        waitFor("撤回到上一版")
        click("撤回到上一版")
        ui.onNodeWithText("确认撤回").performClick()
        waitFor("第 1 版")
        assertEquals(original.current.shape.rails,store.catalog().entries.single().current.shape.rails)
    }

    @Test
    fun lostRegistrationDoesNotOverwriteTheDisplayedRevisionOrReportAStorageError() {
        val rig = RevisionRig(store)
        val proposed = rig.pending()
        ui.setContent {
            CompositionLocalProvider(LocalTables provides store) {
                TableShelf(TableProfiles.STUDY,back={},update=proposed)
            }
        }
        waitFor("训练桌")
        ui.onNodeWithTag("table-${proposed.base.head.id}").performClick()
        click("查看补测建议")
        ui.runOnIdle { rig.rig.active=false }
        ui.onNodeWithText("采纳新版本").performClick()
        waitFor("球桌或取景已变，未采纳。请刷新档案并重新对齐。")
        assertEquals(rig.original.head,store.catalog().entries.single().head)
        ui.onNodeWithText("暂不采纳").performClick()
        ui.onNodeWithText("第 1 版").assertExists()
    }

    @Test
    fun independentReviewListsErrorsAndChangingThePhysicalTableBlocksCalibration() {
        val fixture = RevisionRig(store)
        val candidate = fixture.pending()
        ui.setContent {
            CompositionLocalProvider(LocalTables provides store) {
                TableShelf(TableProfiles.STUDY,back={},pick={},update=candidate)
            }
        }
        waitFor("训练桌")
        ui.onNodeWithTag("table-${candidate.base.head.id}").performClick()
        click("查看补测建议")
        ui.onNodeWithText("圆弧半径  29 → 29",substring=true).assertDoesNotExist()
        ui.onNodeWithText("袋肩误差 P95",substring=true).assertExists()
        ui.onNodeWithText("球心最大误差",substring=true).assertExists()
        ui.onNodeWithText("采纳新版本").performClick()
        waitFor("第 2 版")
        ui.onNodeWithText("查看补测建议").assertDoesNotExist()
        ui.onNodeWithTag("autoDetails").assertIsOff()
        click("已换库或修袋")
        ui.onNodeWithText("取消").performClick()
        ui.onNodeWithText("本局使用当前版").assertIsEnabled()
        click("已换库或修袋")
        ui.onNodeWithText("确认停用").performClick()
        waitFor("已维修 · 请复测后另建球桌，旧档仅供查阅。")
        ui.onNodeWithText("本局使用当前版").assertIsNotEnabled()
        ui.onNodeWithTag("autoDetails").assertDoesNotExist()
        ui.onNodeWithText("校对袋肩").assertDoesNotExist()
    }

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
