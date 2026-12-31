package io.github.dugege007.cuecontour

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.core.app.ApplicationProvider
import io.github.dugege007.cuecontour.capture.*
import io.github.dugege007.cuecontour.core.*
import io.github.dugege007.cuecontour.history.TableArchive
import io.github.dugege007.cuecontour.history.newId
import io.github.dugege007.cuecontour.ui.BallTally
import io.github.dugege007.cuecontour.ui.LocalTables
import io.github.dugege007.cuecontour.ui.RecordControls
import io.github.dugege007.cuecontour.ui.ScanExit
import io.github.dugege007.cuecontour.ui.ScanExitDialog
import io.github.dugege007.cuecontour.ui.ScanScreen
import io.github.dugege007.cuecontour.ui.TrainingBoard
import io.github.dugege007.cuecontour.ui.TrainingSession
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ScanScreenTest {
    @get:Rule val ui = createComposeRule()
    private val scan = ScanState()
    private val profile = TableProfiles.STUDY

    private fun testImage(): FrozenFrame {
        val bitmap = Bitmap.createBitmap(720, 1280, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint()
        paint.color = 0xff228757.toInt()
        canvas.drawRect(80f, 80f, 640f, 1200f, paint)
        for ((x, y, color) in listOf(
            Triple(190f, 420f, 0xfffafafa), Triple(480f, 640f, 0xff151515),
            Triple(320f, 870f, 0xffe33b39), Triple(375f, 230f, 0xfff09d1c),
        )) {
            paint.color = color.toInt()
            canvas.drawCircle(x, y, 13f, paint)
        }
        return FrozenFrame(bitmap, FrameInfo(91L, 720, 1280), Origin.IMPORT)
    }

    private fun click(text: String) = ui.onNodeWithText(text).performScrollTo().performClick()

    @Test
    fun narrowReviewWrapsOnlyBetweenCompleteCategoryCounts() {
        val layout = Practice.generate(123, solids = 1, stripes = 1).getOrThrow()
        ui.setContent { Box(Modifier.width(124.dp)) { BallTally(layout.balls) } }
        val labels = listOf("全色 1","花色 1","母球 1","黑八 1","待定 0")
        val area = ui.onNodeWithTag("ballTally").fetchSemanticsNode().boundsInRoot
        val items = labels.map { ui.onNodeWithText(it,useUnmergedTree = true).fetchSemanticsNode().boundsInRoot }
        assertTrue(items.last().top >= items.first().bottom)
        for (item in items) {
            assertTrue(item.height > 0 && item.width > 0)
            assertEquals(items.first().height,item.height,1f)
            assertTrue(item.left >= area.left && item.right <= area.right && item.bottom <= area.bottom)
        }
    }

    @Test
    fun sameTotalDoesNotHideIncorrectGroupsAndProblemSelectionCycles() {
        val layout = Practice.generate(123, solids = 1, stripes = 1).getOrThrow()
        val draft = LayoutDraft(layout.table, layout.balls)
            .edit("1", kind = BallKind.UNKNOWN).edit("9", kind = BallKind.UNKNOWN)
        val current = mutableStateOf(
            TrainingSession(draft, null, false, origin = Origin.IMPORT, initialCandidates = 4),
        )
        ui.setContent {
            TrainingBoard(current.value, { current.value = it }, {}, null, "复核", "")
        }
        fun tally(solid: Int, stripe: Int, unknown: Int) {
            ui.onNodeWithTag("ballTally").assertTextEquals(
                "全色 $solid","花色 $stripe","母球 1","黑八 1","待定 $unknown",
            )
            ui.onNodeWithText("初检 4 颗 · 当前 4 颗").assertExists()
        }
        tally(0, 0, 2)
        ui.onNodeWithText("确认球位").assertIsNotEnabled()
        for (i in listOf(3, 4, 3)) {
            click("找问题")
            ui.onNodeWithText("第 $i 颗", substring = true).assertExists()
        }
        click("全色")
        tally(1, 0, 1)
        click("撤销")
        tally(0, 0, 2)
        click("找问题")
        click("全色")
        click("找问题")
        click("花色")
        tally(1, 1, 0)
        ui.onNodeWithText("找问题").assertDoesNotExist()
        click("确认球位")
        tally(1, 1, 0)
        ui.onNodeWithTag("shotStats").assertDoesNotExist()
        assertEquals(layout.balls, current.value.draft.balls)
    }

    @Test
    fun stillAndPhotoRequireAnExplicitSingleTableCropBeforeDetection() {
        val near = listOf(
            ImagePoint(80.0, 80.0), ImagePoint(640.0, 80.0),
            ImagePoint(640.0, 1200.0), ImagePoint(80.0, 1200.0),
        )
        ui.setContent { ScanScreen(profile, {}, scan) }
        for (source in listOf(Origin.STILL, Origin.IMPORT)) {
            val frame = testImage()
            val paint = Paint()
            val surface = Canvas(frame.bitmap)
            paint.color = 0xff2268a2.toInt()
            surface.drawRect(660f, 80f, 720f, 920f, paint)
            paint.color = 0xFFFFFFFF.toInt()
            surface.drawCircle(690f, 320f, 13f, paint)
            ui.runOnIdle {
                val shot = FrozenFrame(frame.bitmap, frame.info, source)
                if (source == Origin.STILL) scan.accept(scan.askForFrame(), shot, profile)
                else scan.load(profile) { shot }
            }
            ui.waitUntil(12000) { scan.status == null }
            assertTrue(scan.ambiguous)
            assertTrue(scan.points.isEmpty())
            ui.onNodeWithText("单图无法判断远近", substring = true).assertExists()
            val check = "已框选最近桌，检查球位"
            ui.onNodeWithText(check).assertIsNotEnabled()
            ui.runOnIdle {
                scan.corners(near)
                scan.locate(profile)
                assertNotNull(scan.problem)
                assertNull(scan.session)
                scan.corners(near.map { if (it.xPx > 600) it.copy(xPx = 715.0) else it })
            }
            click(check)
            ui.waitUntil(12000) { scan.status == null }
            ui.onNodeWithText("框内无法分出", substring = true).assertExists()
            assertNull(scan.session)
            ui.runOnIdle { scan.corners(near) }
            click(check)
            ui.waitUntil(12000) { scan.status == null }
            assertEquals(4, scan.session?.initialCandidates)
            assertEquals(source, scan.session?.origin)
            ui.onNodeWithText("手动框选 · 定格分析").assertExists()
            ui.runOnIdle { scan.nextRound() }
            assertFalse(scan.ambiguous)
        }
    }

    @Test
    fun aClothTapSuggestsOnlyTheChosenCornersAndStillRequiresManualConfirmation() {
        ui.setContent { ScanScreen(profile, {}, scan) }
        for (source in listOf(Origin.IMPORT,Origin.STILL)) {
            val frame = testImage()
            val paint = Paint().apply { color = 0xff2055a4.toInt() }
            val surface = Canvas(frame.bitmap)
            surface.drawRect(0f,0f,720f,55f,paint)
            surface.drawRect(0f,0f,55f,1280f,paint)
            surface.drawRect(665f,0f,720f,1280f,paint)
            surface.drawRect(0f,1225f,720f,1280f,paint)
            val shot = FrozenFrame(frame.bitmap,frame.info,source)
            ui.runOnIdle { scan.load(profile) { shot } }
            ui.waitUntil(15_000) { scan.status == null }
            assertTrue(scan.ambiguous)
            assertTrue(scan.points.isEmpty())
            ui.runOnIdle {
                scan.markTable(frame,profile,ImagePoint(335.0,352.0))
                assertNull(scan.status)
                scan.markTable(shot,profile,ImagePoint(190.0,420.0))
            }
            ui.waitUntil(15_000) { scan.status == null }
            assertTrue(scan.points.isEmpty())
            ui.onNodeWithText("未找到完整台面",substring = true).assertExists()
            click("点选台布找四角")
            ui.onNodeWithText("请点最近桌",substring = true).assertExists()
            click("改用手标四角")
            ui.onNodeWithText("单图无法判断远近",substring = true).assertExists()
            click("点选台布找四角")
            ui.onNodeWithTag("corners").performTouchInput { click(center) }
            ui.waitUntil(15_000) { scan.status == null && scan.points.size == 4 }
            assertTrue(scan.suggested && scan.ambiguous)
            assertNull(scan.session)
            ui.runOnIdle {
                scan.locate(profile)
                assertNotNull(scan.problem)
                assertNull(scan.session)
            }
            click("已框选最近桌，检查球位")
            ui.waitUntil(15_000) { scan.status == null }
            assertEquals(4,scan.session?.initialCandidates)
            assertEquals(source,scan.session?.origin)
            assertNull(scan.review)
            ui.onNodeWithText("手动框选 · 定格分析").assertExists()
            ui.runOnIdle { scan.nextRound() }
        }
    }

    @Test
    fun tappingThenEditingOrLeavingKeepsLateCornersOutOfTheNextSelection() {
        val shot = testImage()
        Canvas(shot.bitmap).drawRect(660f,80f,720f,920f,Paint().apply { color = 0xff2055a4.toInt() })
        ui.runOnIdle { scan.load(profile) { shot } }
        ui.waitUntil(15_000) { scan.status == null }
        val point = ImagePoint(350.0,640.0)
        val edited = listOf(ImagePoint(80.0,80.0))
        ui.runOnIdle {
            scan.markTable(shot,profile,point)
            assertNotNull(scan.status)
            scan.corners(edited)
            assertNull(scan.status)
            scan.markTable(shot,profile,point)
            assertNull(scan.status)
            assertEquals(edited,scan.points)
            scan.corners(emptyList())
            scan.markTable(shot,profile,point)
            scan.nextRound()
            scan.markTable(shot,profile,point)
        }
        ui.waitForIdle()
        assertNull(scan.status)
        assertNull(scan.frame)
        assertTrue(scan.points.isEmpty())
        assertNull(scan.review)
    }

    @Test
    fun confirmingAStillDoesNotCreateATableAndManualChoiceOnlyChangesTheNextCalibration() {
        val root = File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "scan-${newId()}")
        val store = TableArchive(root)
        fun waitFor(label: String) = ui.waitUntil(15000) {
            ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
        }
        fun confirm() {
            ui.runOnIdle { scan.load(profile) { testImage() } }
            ui.waitUntil(12000) { scan.status == null }
            assertEquals(4, scan.session?.initialCandidates)
            assertFalse(requireNotNull(scan.session).confirmed)
            click("确认球位")
        }
        try {
            ui.setContent { CompositionLocalProvider(LocalTables provides store) { ScanScreen(profile, {}, scan) } }
            confirm()
            click("仅本次")
            assertTrue(store.catalog().entries.isEmpty())
            ui.runOnIdle { scan.nextRound() }
            confirm()
            click("记住这张桌")
            ui.onNodeWithTag("tableName").performTextInput("练习室")
            ui.onNodeWithTag("tableWidth").performTextReplacement("1263")
            ui.onNodeWithText("保存到本机").performClick()
            waitFor("已保存手动参考 · 练习室")
            assertEquals(1260.0, scan.session!!.draft.table.widthMm, .0)
            ui.runOnIdle { scan.nextRound() }
            ui.onNodeWithText(profile.title).performClick()
            click("我的球桌")
            waitFor("练习室")
            click("练习室")
            click("本局使用当前版")
            ui.waitUntil(12000) { scan.reference != null }
            ui.runOnIdle { scan.nextRound(keepSelection = true) }
            confirm()
            assertEquals(1263.0, scan.session!!.draft.table.widthMm, .0)
            assertNull(TableProfiles.forTable(scan.session!!.draft.table))
            ui.onNodeWithTag("shotStats").assertDoesNotExist()
            assertEquals(1, store.catalog().entries.size)
            ui.runOnIdle { scan.nextRound() }
            assertNull(scan.reference)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun changingTheSelectedRevisionInvalidatesTheScanUntilItIsChosenAgain() {
        val root = File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "scan-${newId()}")
        val store = TableArchive(root)
        val original = store.create("窗口", TableShape.template(profile.table))
        try {
            scan.useReference(original)
            ui.setContent { CompositionLocalProvider(LocalTables provides store) { ScanScreen(profile, {}, scan) } }
            ui.onNodeWithText("手选 · 1260").performClick()
            click("我的球桌")
            ui.waitUntil(12000) { ui.onAllNodesWithText("窗口").fetchSemanticsNodes().isNotEmpty() }
            click("窗口")
            assertEquals(original.head, scan.reference?.head)
            ui.onNodeWithText("修改").performClick()
            ui.onNodeWithTag("tableWidth").performTextReplacement("1265")
            ui.onNodeWithText("保存新版本").performClick()
            ui.waitUntil(12000) { scan.reference == null }
            assertNull(scan.camera)
            click("本局使用当前版")
            ui.waitUntil(12000) { scan.reference?.current?.number == 2 }
            assertEquals(1265.0, scan.table(profile).widthMm, 0.0)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rescanKeepsOnlyTheChosenReferenceAndSwitchOrRebuildLeavesTheArchiveIntact() {
        val root = File(ApplicationProvider.getApplicationContext<Context>().cacheDir,"rescan-${newId()}")
        val store = TableArchive(root)
        try {
            val original = store.create("二号桌",TableShape.template(profile.table))
            scan.useReference(original)
            ui.setContent { CompositionLocalProvider(LocalTables provides store) { ScanScreen(profile,{},scan) } }
            ui.runOnIdle { scan.load(profile) { testImage() } }
            ui.waitUntil(12000) { scan.status == null }
            assertEquals(4, scan.session?.initialCandidates)
            assertFalse(requireNotNull(scan.session).confirmed)
            click("下一颗")
            click("移除")
            val edited = requireNotNull(scan.session)
            val oldRound = scan.round
            ui.onNodeWithText("重扫").performClick()
            ui.onNodeWithText("二号桌 · 第 1 版").assertExists()
            ui.onNodeWithText("取消").performClick()
            assertSame(edited,scan.session)
            assertEquals(oldRound,scan.round)
            ui.onNodeWithText("重扫").performClick()
            ui.onNodeWithText("重扫本局").performClick()
            ui.waitForIdle()
            assertEquals(original.head,scan.reference?.head)
            assertEquals(oldRound.number+1,scan.round.number)
            assertNull(scan.session)
            assertNull(scan.review)
            assertNull(scan.camera)
            assertNull(scan.frame)
            ui.onNodeWithText("手选 · 1260").performClick()
            click("重新建桌")
            ui.onNodeWithText("继续").performClick()
            ui.waitForIdle()
            assertTrue(scan.rebuilding)
            assertNull(scan.reference)
            assertEquals(original.head,store.open(original.head).head)
            ui.onNodeWithText("新桌 · 1260").assertExists()
            ui.runOnIdle { scan.useReference(original); scan.load(profile) { testImage() } }
            ui.waitUntil(12000) { scan.status == null && scan.session != null }
            ui.onNodeWithText("重扫").performClick()
            click("换一张桌")
            ui.waitForIdle()
            assertNull(scan.reference)
            assertNull(scan.frame)
            assertNull(scan.custom)
            assertFalse(scan.rebuilding)
            ui.onNodeWithText("当前球桌").assertExists()
            assertEquals(listOf(original.head),store.catalog().entries.map { it.head })
        } finally { root.deleteRecursively() }
    }

    @Test
    fun cameraSelectionCannotBeOverwrittenByALatePhotoAndPickerPauseDoesNotLoseNewInput() {
        ui.runOnIdle {
            val stale = requireNotNull(scan.requestImport())
            scan.setProfile(TableProfiles.HUACAI)
            scan.importPhoto(stale,profile) { fail("不应读取过期图片"); testImage() }
            assertNull(scan.status)
            val next = requireNotNull(scan.requestImport())
            scan.newTable(rebuild=false)
            scan.importPhoto(next,profile) { fail("不应跨局读取"); testImage() }
            assertNull(scan.custom)
            assertNull(scan.status)
            val current = requireNotNull(scan.requestImport())
            scan.pause()
            scan.importPhoto(current,profile) { testImage() }
            scan.importPhoto(current,profile) { fail("不能重复交回"); testImage() }
        }
        ui.waitUntil(12000) { scan.status == null }
        assertNotNull(scan.frame)
        assertNull(scan.requestImport())
    }

    @Test
    fun activeRecordingAndFinalizingBlockBothRescanChoicesUntilTheClipIsClosed() {
        val phase = mutableStateOf(RecordingPhase.RECORDING)
        var chosen: ScanExit? = null
        var stopped = 0
        ui.setContent {
            val saving = phase.value == RecordingPhase.SAVING
            val busy = phase.value != RecordingPhase.IDLE
            val record = RecordControls(busy,false,saving,!saving,if (busy) "当前片段" else "无声录像",
                if (busy) null else "本局录像已保存") {
                stopped++
                phase.value = RecordingPhase.SAVING
            }
            ScanExitDialog(ScanExit.RESCAN,record,"一号桌",true,{}, { chosen = it })
        }
        ui.onNodeWithText("重扫本局").assertIsNotEnabled()
        ui.onNodeWithText("换一张桌").assertIsNotEnabled()
        ui.onNodeWithText("停止").performClick()
        ui.onNodeWithText("保存中").assertIsNotEnabled()
        ui.onNodeWithText("重扫本局").assertIsNotEnabled()
        ui.onNodeWithText("换一张桌").assertIsNotEnabled()
        assertEquals(1,stopped)
        assertNull(chosen)
        ui.runOnIdle { phase.value = RecordingPhase.IDLE }
        ui.onNodeWithText("本局录像已保存").assertExists()
        ui.onNodeWithText("无声录像").assertDoesNotExist()
        ui.onNodeWithText("重扫本局").performClick()
        assertEquals(ScanExit.RESCAN,chosen)
    }

    @Test
    fun staleFramesCannotCrossCancelTableChangeOrRound() {
        val frame = testImage()
        ui.runOnIdle {
            val initial = scan.round
            val a = scan.askForFrame()
            scan.cancel()
            scan.accept(a, frame, profile)
            val b = scan.askForFrame()
            scan.setProfile(TableProfiles.HUACAI)
            scan.accept(b, frame, profile)
            val c = scan.askForFrame()
            scan.nextRound()
            scan.accept(c, frame, profile)
            assertNull(scan.status)
            assertNull(scan.frame)
            assertNull(scan.camera)
            assertNull(scan.session)
            assertEquals(initial.copy(number = initial.number + 1), scan.round)
            assertEquals(TableProfiles.HUACAI, scan.custom)
            scan.accept(scan.askForFrame(), null, profile)
            assertNotNull(scan.problem)
            scan.setProfile(null)
            assertNull(scan.custom)
            scan.load(profile) { error("模拟读取失败") }
        }
        ui.waitUntil(6000) { scan.status == null }
        assertNotNull(scan.problem)
        assertNull(scan.frame)
    }

    @Test
    fun precheckKeepsAnEmptyOrDistortedTableAtCalibrationAndStillAllowsManualReview() {
        ui.setContent { ScanScreen(profile, {}, scan) }
        for (distorted in listOf(false, true)) {
            val shot = testImage()
            val canvas = Canvas(shot.bitmap)
            canvas.drawColor(android.graphics.Color.BLACK)
            val felt = Paint().apply { color = 0xff228757.toInt() }
            canvas.drawRect(80f, 80f, 640f, if (distorted) 980f else 1200f, felt)
            ui.runOnIdle { scan.load(profile) { shot } }
            ui.waitUntil(12000) { scan.status == null }
            assertNull(scan.session)
            assertNull(scan.camera)
            assertNull(scan.review)
            assertSame(shot, scan.frame)
            assertEquals(4, scan.points.size)
            ui.onNodeWithText(if (distorted) "四角比例偏差较大" else "未找到球", substring = true).assertExists()
            click("检查球位")
            ui.waitUntil(12000) { scan.status == null }
            assertEquals(0, scan.session?.initialCandidates)
            assertFalse(requireNotNull(scan.session).confirmed)
            ui.onNodeWithTag("photoBalls").assertIsDisplayed()
            ui.runOnIdle { scan.nextRound() }
        }
    }

    @Test
    fun fourCornersEditChooseGroupThenInvalidateCalibrationWithoutOverwritingSnapshot() {
        ui.runOnIdle { scan.load(profile) { testImage() } }
        ui.waitUntil(12000) { scan.status == null }
        assertEquals(4, scan.points.size)
        val corners = scan.points
        ui.setContent { ScanScreen(profile, {}, scan) }
        ui.onNodeWithText("核对四角与球位").assertExists()
        ui.onNodeWithTag("photoBalls").assertIsDisplayed()
        ui.onNodeWithText("检查球位").assertDoesNotExist()
        ui.onNodeWithText("标定").performClick()
        assertNull(scan.session)
        assertEquals(corners, scan.points)
        ui.onNodeWithText("放大").performClick()
        ui.onNodeWithText("全图").performClick()
        click("换短边")
        click("检查球位")
        ui.onNodeWithText("比例", substring = true).assertExists()
        ui.runOnIdle { scan.corners(corners) }
        click("检查球位")
        ui.waitUntil(12000) { scan.session != null }
        ui.onNodeWithTag("photoBalls").assertIsDisplayed().performTouchInput {
            down(0, center - Offset(18f, 0f))
            down(1, center + Offset(18f, 0f))
            moveTo(0, center - Offset(72f, 0f))
            moveTo(1, center + Offset(72f, 0f))
            up(1)
            up(0)
        }
        ui.onNodeWithText("全图").performClick()
        val initial = requireNotNull(scan.session)
        assertEquals(4, initial.initialCandidates)
        ui.onNodeWithTag("ballTally").assertTextContains("母球 1", substring = true)
        assertEquals(Origin.IMPORT, initial.origin)
        click("下一颗")
        click("移除")
        assertEquals(3, scan.session!!.draft.balls.size)
        ui.runOnIdle {
            val edited = scan.session
            scan.load(profile) { fail("不应覆盖正在核对的首图"); testImage() }
            scan.locate(profile)
            assertNull(scan.status)
            assertSame(edited, scan.session)
        }
        click("撤销")
        click("看球位")
        ui.onNodeWithTag("table").assertIsDisplayed()
        click("确认球位")
        click("花色")
        val snapshot = requireNotNull(scan.session)
        assertEquals(BallGroup.STRIPE, snapshot.group)
        assertTrue(snapshot.confirmed)
        assertEquals(initial.draft.balls, snapshot.draft.balls)
        ui.onNodeWithText("定格球位已确认", substring = true).assertExists()
        ui.onNodeWithTag("shotStats").assertDoesNotExist()
        ui.onNodeWithText("标定").performClick()
        ui.onNodeWithText("取消").performClick()
        assertSame(snapshot, scan.session)
        ui.onNodeWithText("标定").performClick()
        ui.onNodeWithText("继续").performClick()
        ui.onNodeWithText(profile.title).performClick()
        click(TableProfiles.HUACAI.title)
        ui.onNodeWithText("应用").performClick()
        assertNull(scan.camera)
        assertNull(scan.session)
        click("检查球位")
        ui.waitUntil(12000) { scan.session != null }
        assertEquals(TableProfiles.HUACAI.table, scan.session!!.draft.table)
        assertEquals(profile.table, snapshot.draft.table)
        assertFalse(scan.session!!.confirmed)
    }
}
