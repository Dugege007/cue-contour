package io.github.dugege007.cuecontour

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dugege007.cuecontour.capture.*
import io.github.dugege007.cuecontour.core.*
import io.github.dugege007.cuecontour.ui.CameraPreviewSurface
import io.github.dugege007.cuecontour.ui.PhotoReviewPanel
import io.github.dugege007.cuecontour.ui.ScanScreen
import io.github.dugege007.cuecontour.ui.previewTimedOut
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.*

@RunWith(AndroidJUnit4::class)
class PhotoReviewTest {
    @get:Rule val ui = createComposeRule()
    private val scan = ScanState()
    private val profile = TableProfiles.STUDY

    // 用独立针孔相机画四边形和球，补图端只接收像素。
    private fun render(
        time: Long, degrees: Double, multiple: Boolean = false,
        spill: Boolean = false, corners: MutableList<ImagePoint>? = null,
    ): FrozenFrame {
        val theta = degrees * PI / 180
        val bitmap = Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        fun project(u: Double, v: Double, z: Double): Triple<Float, Float, Float> {
            val x = u * cos(theta) - v * sin(theta)
            val y = u * sin(theta) + v * cos(theta)
            val scale = 1350 / (3800 - y * .8 - z * .6)
            return Triple((800 + x * scale).toFloat(), (600 + (y * .6 - z * .8) * scale).toFloat(),
                (28.575 * scale).toFloat())
        }
        val path = Path()
        for ((i, corner) in listOf(-630 to -1270, 630 to -1270, 630 to 1270, -630 to 1270).withIndex()) {
            val (x,y) = project(corner.first.toDouble(), corner.second.toDouble(), .0)
            corners?.add(ImagePoint(x.toDouble(),y.toDouble()))
            if (i == 0) path.moveTo(x,y) else path.lineTo(x,y)
        }
        path.close()
        paint.color = 0xff228757.toInt()
        canvas.drawPath(path, paint)
        // 相邻同色横幅接触图像边缘，令外轮廓无法代表仍清晰可见的四个内沿交点。
        if (spill) canvas.drawRect(.0f,535f,800f,575f,paint)
        if (multiple) {
            paint.color = 0xff2268a2.toInt()
            canvas.drawRect(10f, 40f, 190f, 1120f, paint)
        }
        for ((u,v,rgb) in listOf(
            Triple(-410, -830, 0xffeeeeee), Triple(240, 804, 0xff1a1a1a),
            Triple(370, -550, 0xffcf3546), Triple(-215, 219, 0xffe79a13),
        )) {
            val (x,y,r) = project(u.toDouble(), v.toDouble(), 28.575)
            paint.color = rgb.toInt()
            canvas.drawCircle(x,y,r,paint)
        }
        return FrozenFrame(bitmap, FrameInfo(time, 1600, 1200), Origin.IMPORT)
    }

    private fun FrozenFrame.asStill() = FrozenFrame(bitmap, info, Origin.STILL)

    private fun start(still: Boolean = false) {
        val frame = render(1, .0)
        ui.setContent { ScanScreen(profile, {}, scan) }
        ui.runOnIdle {
            if (still) {
                val stream = PreviewStream()
                scan.accept(scan.askForFrame(stream),frame.asStill(),profile,stream)
            } else scan.load(profile) { frame }
        }
        ui.waitUntil(12000) { scan.status == null }
        assertEquals(4, scan.points.size)
        ui.onNodeWithText("核对四角与球位").assertExists()
        ui.onNodeWithText("金线为短边", substring = true).assertExists()
        assertFalse(requireNotNull(scan.session).confirmed)
        assertEquals(4, scan.session?.initialCandidates)
        assertEquals(1, scan.review?.count)
    }

    private fun offer(frame: FrozenFrame, manual: Boolean = false) {
        ui.runOnIdle { scan.compare(requireNotNull(scan.requestComparison(manual))) { frame } }
        ui.waitUntil(15000) { scan.status == null }
    }

    private fun click(label: String) = ui.onNodeWithText(label).performScrollTo().performClick()

    @Test
    fun retryAttachesTheReplacementPreviewButMinimizingKeepsTheSameSurface() {
        val stream = mutableStateOf(PreviewStream())
        val small = mutableStateOf(false)
        lateinit var view: PreviewView
        ui.setContent {
            val context = LocalContext.current
            view = remember(stream.value) { PreviewView(context) }
            CameraPreviewSurface(view, Modifier.size(if (small.value) 64.dp else 160.dp))
        }
        val original = ui.runOnIdle {
            assertTrue(view.isAttachedToWindow)
            small.value = true
            view
        }
        ui.runOnIdle {
            assertSame(original, view)
            assertTrue(view.isAttachedToWindow)
            stream.value = PreviewStream()
        }
        ui.runOnIdle {
            assertNotSame(original, view)
            assertTrue("重连后新的相机预览没有挂到窗口", view.isAttachedToWindow)
            assertFalse(original.isAttachedToWindow)
        }
    }

    @Test
    fun previewWaitIsLimitedToOneStreamAndAFrameOrReconnectClearsIt() {
        val source = mutableStateOf<PreviewStream?>(PreviewStream())
        ui.mainClock.autoAdvance = false
        ui.setContent { Text(if (previewTimedOut(source.value)) "timeout" else "ok") }
        ui.mainClock.advanceTimeBy(11_800)
        ui.onNodeWithText("ok").assertExists()
        source.value = PreviewStream()
        ui.mainClock.advanceTimeBy(500)
        ui.onNodeWithText("ok").assertExists()
        ui.mainClock.advanceTimeBy(12_000)
        ui.onNodeWithText("timeout").assertExists()
        source.value = PreviewStream()
        ui.mainClock.advanceTimeBy(64)
        ui.onNodeWithText("ok").assertExists()
        source.value = null
        ui.mainClock.advanceTimeBy(13_000)
        ui.onNodeWithText("ok").assertExists()
    }

    @Test
    fun oneTapBurstFeedsOneObservationAndPreservesTheOriginalEvenWhenTheUserRetries() {
        start(still = true)
        val initial = scan.frame
        val session = scan.session
        val round = scan.round
        val stream = PreviewStream()
        val frames = (2L..4L).map { time ->
            val other = render(time, 34.0).asStill()
            other to FrameClarity.measure(other.photo())
        }
        assertTrue(frames.all { it.second is FrameClarity.Measured })
        click("换角度补拍")
        ui.onNodeWithText("开始补拍").assertDoesNotExist()
        ui.onNodeWithText("补拍同一局").assertExists()
        ui.runOnIdle {
            assertTrue(scan.choosingFrame)
            val ticket = requireNotNull(scan.askForSupplement(stream))
            for ((frame, grade) in frames) {
                assertNull(scan.takeRequest(PreviewStream()))
                val request = requireNotNull(scan.takeRequest(stream))
                assertEquals(ticket,request.ticket)
                assertNull(scan.takeRequest(stream))
                scan.accept(ticket,frame,profile,stream,grade)
            }
            assertNull(scan.takeRequest(stream))
        }
        ui.waitUntil(15_000) { scan.status == null }
        assertNull(scan.problem)
        assertEquals(2,scan.review?.count)
        assertSame(initial,scan.frame)
        assertSame(session,scan.session)
        assertSame(round,scan.round)
        ui.onNodeWithTag("lastFrameChoice").assertTextContains("从 3 帧中选 1 张",substring = true)
        click("再补拍")
        assertTrue(scan.choosingFrame)
        ui.onNodeWithText("取消补拍").performClick()
        click("补拍选项")
        ui.onNodeWithTag("chooseFrame").performScrollTo().assertIsOn().performClick().assertIsOff()
        ui.onNodeWithText("取消").performClick()
        click("补拍选项")
        ui.onNodeWithTag("chooseFrame").performScrollTo().assertIsOn()
        ui.onNodeWithText("取消").performClick()
        val known = scan.review
        ui.runOnIdle {
            assertTrue(scan.beginSupplementCapture(manual = false, choose = true))
            val late = requireNotNull(scan.askForSupplement(stream))
            assertNotNull(scan.takeRequest(stream))
            scan.pause()
            assertNull(scan.takeRequest(stream))
            scan.accept(late,frames[0].first,profile,stream,frames[0].second)
            assertSame(known,scan.review)
            assertFalse(scan.supplementLive)
            assertNull(scan.status)
        }
    }

    @Test
    fun slowCameraFinishesWithOneUsableFrameAndManualCornersRemainIndependent() {
        start(still = true)
        val first = scan.frame
        val stream = PreviewStream()
        val other = render(2,34.0).asStill()
        val grade = FrameClarity.measure(other.photo())
        ui.runOnIdle {
            assertTrue(scan.beginSupplementCapture(manual = true, choose = true))
            val ticket = requireNotNull(scan.askForSupplement(stream))
            assertNotNull(scan.takeRequest(stream))
            scan.accept(ticket,other,profile,stream,grade)
            assertTrue(scan.choosingFrame)
            assertNotNull(scan.status)
            assertNull(scan.supplement)
        }
        ui.waitUntil(15_000) { scan.status == null && (scan.supplement != null || scan.problem != null) }
        assertNull(scan.problem)
        assertSame(other.bitmap,scan.supplement?.image?.bitmap)
        assertEquals(CaptureRequest.Selection(1,1),scan.supplement?.image?.selection)
        ui.onNodeWithText("补图标定").assertExists()
        assertSame(first,scan.frame)
        assertEquals(1,scan.review?.count)
        assertNull(scan.takeRequest(stream))
        click("加入对照")
        ui.waitUntil(15_000) { scan.status == null }
        assertEquals(1,scan.review?.manualSupplements)
        assertEquals(2,scan.review?.count)
        ui.onNodeWithTag("lastFrameChoice").assertTextContains("仅 1 帧可用",substring = true)
    }

    @Test
    fun cameraAddsOneViewFromTheCurrentStreamAndRetainsTheOriginalAndUndo() {
        start(still = true)
        ui.runOnIdle {
            val session = requireNotNull(scan.session)
            val first = session.draft.balls.first()
            scan.session = session.withEdit(session.draft.edit(first.id,first.center + Vec(32.0,.0)))
            assertNull(scan.requestComparison())
        }
        val original = scan.frame
        val session = scan.session
        val camera = scan.camera
        val corners = scan.points
        val round = scan.round
        val phase = ClipRecorder.phase
        ui.onNodeWithText("补一张照片").assertDoesNotExist()
        click("换角度补拍")
        ui.onNodeWithText("补拍同一局").assertExists()
        ui.onNodeWithText("选择照片").assertDoesNotExist()
        ui.onNodeWithText("取消补拍").performClick()
        assertSame(session,scan.session)
        assertFalse(scan.supplementLive)
        click("补拍选项")
        ui.onNodeWithTag("chooseFrame").performScrollTo().assertIsOn().performClick().assertIsOff()
        ui.onNodeWithText("开始补拍").performClick()
        assertFalse(scan.choosingFrame)
        val shot = render(2,34.0).asStill()
        ui.runOnIdle {
            val stream = PreviewStream()
            val ticket = requireNotNull(scan.askForSupplement(stream))
            assertNull(scan.askForSupplement(stream))
            scan.accept(ticket,shot,profile,PreviewStream())
            assertEquals("正在补拍",scan.status)
            scan.accept(ticket,shot,profile,stream)
            scan.accept(ticket,null,profile,stream)
        }
        ui.waitUntil(15000) { scan.status == null }
        assertNull(scan.problem)
        assertEquals(Origin.STILL,scan.review?.origin)
        assertEquals(2,scan.review?.count)
        assertSame(original,scan.frame)
        assertSame(camera,scan.camera)
        assertEquals(corners,scan.points)
        assertSame(round,scan.round)
        assertEquals(phase,ClipRecorder.phase)
        click("查看多图对照")
        ui.onNodeWithText("确认球位").assertDoesNotExist()
        click("返回当前球位")
        assertSame(session,scan.session)
        click("撤销")
        assertNotEquals(session?.draft?.balls,scan.session?.draft?.balls)
    }

    @Test
    fun interruptedCameraReviewIgnoresLateMixedAndStaleFramesAndCanRetryManually() {
        start(still = true)
        val session = scan.session
        val original = scan.review
        val shot = render(2,34.0)
        val stream = PreviewStream()
        fun request(manual: Boolean = false): Long {
            assertTrue(scan.beginSupplementCapture(manual))
            assertFalse(scan.beginSupplementCapture(manual))
            return requireNotNull(scan.askForSupplement(stream))
        }
        ui.runOnIdle {
            val old = request()
            scan.pause()
            assertFalse(scan.supplementLive)
            val next = request()
            scan.accept(old,shot.asStill(),profile,stream)
            assertEquals("正在补拍",scan.status)
            scan.accept(next,shot,profile,stream)
            assertTrue(scan.problem.orEmpty().contains("重新拍摄"))
            assertFalse(scan.supplementLive)
            scan.accept(request(),null,profile,stream)
            assertNull(scan.status)
            scan.accept(request(),render(1,34.0).asStill(),profile,stream)
        }
        ui.waitUntil(15000) { scan.status == null }
        assertTrue(scan.problem.orEmpty().contains("过期"))
        assertSame(original,scan.review)
        assertSame(session,scan.session)
        ui.runOnIdle { scan.accept(request(manual = true),shot.asStill(),profile,stream) }
        ui.waitUntil(15000) { scan.status == null }
        ui.onNodeWithText("补图标定").assertExists()
        click("加入对照")
        ui.waitUntil(15000) { scan.status == null }
        assertEquals(1,scan.review?.manualSupplements)
        assertSame(session,scan.session)
        ui.runOnIdle {
            val late = request()
            scan.nextRound()
            scan.accept(late,shot.asStill(),profile,stream)
            assertNull(scan.frame)
            assertNull(scan.review)
            assertNull(scan.session)
            assertNull(scan.status)
        }
    }

    @Test
    fun failedOutlineCanUseFourTapsWithoutReplacingTheInitialEditOrItsUndo() {
        start()
        ui.runOnIdle {
            val session = requireNotNull(scan.session)
            val first = session.draft.balls.first()
            scan.session = session.withEdit(session.draft.edit(first.id,first.center + Vec(28.0,.0)))
        }
        val first = scan.frame
        val session = scan.session
        val camera = scan.camera
        val original = scan.points
        val expected = mutableListOf<ImagePoint>()
        val other = render(2,34.0,spill=true,corners=expected)
        offer(other)
        ui.onNodeWithText("补图标定").assertExists()
        ui.onNodeWithText("加入对照").assertIsNotEnabled()
        ui.onNodeWithText("确认球位").assertDoesNotExist()
        assertSame(other,scan.supplement?.image)
        assertTrue(scan.supplement!!.points.isEmpty())
        for (corner in expected) {
            ui.onNodeWithTag("corners").performTouchInput {
                val pt = FitFrame(1600,1200,width,height).screen(corner)
                click(Offset(pt.xPx.toFloat(),pt.yPx.toFloat()))
            }
            ui.waitForIdle()
        }
        ui.onNodeWithText("加入对照").assertIsEnabled()
        click("加入对照")
        ui.waitUntil(15000) { scan.status == null }
        assertNull(scan.problem)
        assertNull(scan.supplement)
        ui.onNodeWithText("共 2 张 · 1 张补图经手动标定").assertExists()
        assertEquals(2,scan.review?.count)
        assertSame(session,scan.session)
        assertSame(first,scan.frame)
        assertSame(camera,scan.camera)
        assertEquals(original,scan.points)
        click("撤销")
        assertNotEquals(session?.draft?.balls,scan.session?.draft?.balls)
    }

    @Test
    fun oneTapImportAndOptionalCornerReviewRequestOnePhotoWithoutBurst() {
        val frame = render(1, .0)
        ui.runOnIdle { scan.load(profile) { frame } }
        ui.waitUntil(12000) { scan.status == null }
        val first = requireNotNull(scan.review)
        val actions = mutableListOf<Pair<Boolean, Boolean>>()
        ui.setContent {
            Column {
                PhotoReviewPanel(first, false, {}, { manual, choose -> actions.add(manual to choose) })
            }
        }
        ui.onNodeWithText("补一张照片").performClick()
        ui.onNodeWithText("选择同一局的照片").assertDoesNotExist()
        assertEquals(listOf(false to false), actions)
        ui.onNodeWithText("补图选项").performClick()
        ui.onNodeWithTag("chooseFrame").assertDoesNotExist()
        ui.onNodeWithTag("manualSupplement").performScrollTo().performClick()
        ui.onNodeWithText("选择对照图").performClick()
        assertEquals(listOf(false to false, true to false), actions)
    }

    @Test
    fun manualReviewCanRetryOrCancelButCannotTakeANeighbourOrOverwriteAnotherRound() {
        start()
        click("补图选项")
        ui.onNodeWithTag("manualSupplement").assertIsOff().performClick().assertIsOn()
        ui.onNodeWithText("取消").performClick()
        val prior = scan.review
        val session = scan.session
        offer(render(2,34.0,multiple=true),manual=true)
        assertNull(scan.supplement)
        assertTrue(scan.problem.orEmpty().contains("多张桌"))
        val frame = render(3,34.0)
        offer(frame,manual=true)
        val old = requireNotNull(scan.supplement)
        assertEquals(4,old.points.size)
        ui.runOnIdle { scan.pause() }
        assertSame(old,scan.supplement)
        click("撤回")
        assertEquals(3,scan.supplement?.points?.size)
        ui.runOnIdle {
            scan.submitSupplement(old)
            assertNull(scan.status)
            scan.supplementCorners(frame,old.points.reversed())
        }
        click("加入对照")
        ui.waitUntil(15000) { scan.status == null }
        assertTrue(scan.problem.orEmpty().contains("顺时针"))
        assertSame(session,scan.session)
        assertSame(prior,scan.review)
        click("取消补图")
        assertNull(scan.supplement)
        assertNull(scan.problem)
        assertSame(prior,scan.review)
        offer(render(4,34.0),manual=true)
        ui.runOnIdle {
            val attempt = requireNotNull(scan.supplement)
            scan.nextRound()
            scan.supplementCorners(attempt.image,old.points)
            scan.submitSupplement(attempt)
        }
        assertNull(scan.supplement)
        assertNull(scan.status)
        assertNull(scan.review)
        assertNull(scan.session)
    }

    @Test
    fun supplementalPictureIsReadOnlyAndLeavesTheEditedDraftAndUndoHistoryIntact() {
        start()
        click("补图选项")
        ui.onNodeWithText("选择同一局的照片").assertExists()
        ui.onNodeWithTag("chooseFrame").assertDoesNotExist()
        ui.onNodeWithText("取消").performClick()
        ui.runOnIdle {
            val session = requireNotNull(scan.session)
            val first = session.draft.balls.first()
            scan.session = session.withEdit(session.draft.edit(first.id, first.center + Vec(61.0, .0)))
        }
        val before = scan.session
        offer(render(2, 34.0))
        assertNull(scan.problem)
        assertEquals(2, scan.review?.count)
        ui.onNodeWithTag("photoCoverage").assertExists()
        val covered = requireNotNull(scan.review).report.zoneViews.values.count { it >= 2 }
        assertTrue(covered > 0)
        ui.onNodeWithText("多角度覆盖 $covered/6 区").assertExists()
        ui.onNodeWithText("扫描完成", substring = true).assertDoesNotExist()
        click("查看多图对照")
        ui.onNodeWithTag("readOnlyComparison").assertExists()
        ui.onNodeWithText("确认球位").assertDoesNotExist()
        ui.onNodeWithTag("photoBalls").performTouchInput { click(center) }
        click("看球位")
        ui.onNodeWithTag("table").performTouchInput { click(center) }
        assertSame(before, scan.session)
        click("返回当前球位")
        ui.onNodeWithTag("readOnlyComparison").assertDoesNotExist()
        assertSame(before, scan.session)
        click("撤销")
        assertNotEquals(before?.draft?.balls, scan.session?.draft?.balls)
        ui.runOnIdle { scan.nextRound() }
        assertNull(scan.review)
    }

    @Test
    fun cancelWhileReadingASupplementNeverReplacesTheCurrentReview() {
        start()
        val original = scan.review
        val frame = render(2, 35.0)
        val started = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val finished = CountDownLatch(1)
        try {
            ui.runOnIdle {
                scan.compare(requireNotNull(scan.requestComparison())) {
                    started.countDown()
                    try {
                        check(resume.await(12, TimeUnit.SECONDS))
                        frame
                    } finally { finished.countDown() }
                }
            }
            assertTrue(started.await(10, TimeUnit.SECONDS))
            ui.onNodeWithText("取消").performClick()
            assertNull(scan.status)
        } finally {
            resume.countDown()
        }
        assertTrue(finished.await(10, TimeUnit.SECONDS))
        ui.waitForIdle()
        assertSame(original, scan.review)
        assertNull(scan.problem)
    }

    @Test
    fun duplicatesMultipleTablesAndObsoleteFilePickerResultsDoNotChangeCandidates() {
        start()
        ui.runOnIdle { assertFalse(scan.beginSupplementCapture(false)) }
        val before = scan.review
        offer(render(2, .0))
        assertSame(before, scan.review)
        assertTrue(scan.problem.orEmpty().contains("角度"))
        offer(render(3, 25.0, multiple = true))
        assertSame(before, scan.review)
        assertTrue(scan.problem.orEmpty().contains("多张桌"))
        val opened = AtomicBoolean()
        ui.runOnIdle {
            val dismissed = requireNotNull(scan.requestComparison(manual=true))
            assertNull(scan.requestComparison())
            scan.cancelComparison(dismissed)
            scan.compare(dismissed) { opened.set(true); render(4, 35.0) }
            val old = requireNotNull(scan.requestComparison())
            scan.cancel()
            scan.compare(old) { opened.set(true); render(4, 35.0) }
            val another = requireNotNull(scan.requestComparison())
            scan.setProfile(null)
            scan.compare(another) { opened.set(true); render(5, 55.0) }
        }
        assertFalse(opened.get())
        assertNull(scan.review)
        assertNull(scan.session)
    }
}
