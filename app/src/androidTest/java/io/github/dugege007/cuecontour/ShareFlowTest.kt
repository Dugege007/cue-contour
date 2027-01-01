package io.github.dugege007.cuecontour

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.github.dugege007.cuecontour.capture.ScanRound
import io.github.dugege007.cuecontour.history.*
import io.github.dugege007.cuecontour.sharing.*
import io.github.dugege007.cuecontour.ui.*
import java.io.File
import java.util.concurrent.CancellationException
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 系统边界截获请求。默认测试不向设备上的其他应用交接文件。 */
@RunWith(AndroidJUnit4::class)
class ShareFlowTest {
    @get:Rule val ui = createComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val root by lazy { File(context.cacheDir, "share-" + newId()) }
    private val archive by lazy { ClipArchive(TrainingLibrary(root)) }
    private val saved = mutableListOf<SavedExport>()
    private val launches = mutableListOf<Intent>()
    private var nextResult: Intent? = null
    private var unavailable = false
    private var delayResult = false
    private var pendingCode = 0
    private val registry = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                input: I, options: ActivityOptionsCompat?) {
                launches.add(contract.createIntent(context, input))
                if (unavailable) throw android.content.ActivityNotFoundException()
                if (delayResult) {
                    pendingCode = requestCode
                    return
                }
                val data = nextResult
                nextResult = null
                dispatchResult(requestCode, if (data != null) Activity.RESULT_OK else Activity.RESULT_CANCELED, data)
            }
        }
    }

    @After fun clean() {
        if (InstrumentationRegistry.getArguments().getString("keepSynthetic") != "1")
            saved.forEach { context.contentResolver.delete(it.uri, null, null) }
        root.deleteRecursively()
    }

    private fun clip(index: Int): Clip {
        val ticket = archive.prepare(ScanRound(newId(), index))
        syntheticMovie(ticket.file, if (index == 1) 0 else 90)
        return requireNotNull(archive.finish(ticket.clip.id, false))
    }

    @Test fun bothEmptyScreensOfferAFilteredPickerAndHandleCancelAndFailure() {
        val history = mutableStateOf(true)
        val library = TrainingLibrary(root)
        ui.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides registry, LocalLibrary provides library) {
                if (history.value) HistoryScreen {} else ExportScreen({}, developer = true)
            }
        }
        ui.onNodeWithTag("shareFiles").performClick()
        ui.waitUntil(5000) { launches.isNotEmpty() }
        val open = launches.single()
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, open.action)
        assertTrue(open.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
        assertTrue(requireNotNull(open.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)).toList()
            .containsAll(listOf("application/zip", "image/*", "video/*")))
        ui.onNodeWithTag("shareConfirm").assertIsNotEnabled()
        nextResult = Intent().setData(Uri.parse("file:///not-allowed.mp4"))
        ui.onNodeWithText("显示所有文件").performScrollTo().performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithTag("shareItem-0").fetchSemanticsNodes().isNotEmpty() }
        assertArrayEquals(arrayOf("*/*"), launches.last().getStringArrayExtra(Intent.EXTRA_MIME_TYPES))
        ui.onNodeWithTag("shareConfirm").assertIsNotEnabled()
        ui.onNodeWithText("添加文件").performScrollTo().performClick()
        ui.onNodeWithTag("shareItem-0").assertExists()
        ui.onNodeWithText("移除").performScrollTo().performClick()
        ui.onNodeWithTag("shareItem-0").assertDoesNotExist()
        ui.onNodeWithText("返回").performClick()
        ui.runOnIdle { history.value = false; unavailable = true }
        ui.onNodeWithTag("shareFiles").performClick()
        ui.onNodeWithText("无法打开文件选择器", substring = true).assertExists()
        ui.onNodeWithTag("shareConfirm").assertIsNotEnabled()
        assertTrue(launches.all { it.action == Intent.ACTION_OPEN_DOCUMENT })
    }

    @Test fun latePickerResultIsNotAppliedToAnotherVisit() {
        delayResult = true
        ui.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides registry) { ShareFilesButton() }
        }
        ui.onNodeWithTag("shareFiles").performClick()
        ui.waitUntil(5000) { launches.size == 1 }
        val old = pendingCode
        ui.onNodeWithText("返回").performClick()
        ui.runOnIdle { delayResult = false }
        ui.onNodeWithTag("shareFiles").performClick()
        ui.waitUntil(5000) { launches.size == 2 }
        ui.runOnIdle {
            registry.activityResultRegistry.dispatchResult(old, Activity.RESULT_OK,
                Intent().setData(Uri.parse("content://late/forgotten.zip")))
        }
        ui.onNodeWithTag("shareItem-0").assertDoesNotExist()
        ui.onNodeWithTag("shareConfirm").assertIsNotEnabled()
        assertTrue(launches.all { it.action == Intent.ACTION_OPEN_DOCUMENT })
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    fun pauseDuringVerificationCancelsAndDoubleConfirmationOnlyLaunchesOnce() {
        val selection = ExportSelection(listOf(clip(1)), false, false)
        saved.add(ExportDestination(context, archive).save(selection, null) {})
        val sharing = ExportSharing(saved)
        val owner = ui.runOnIdle {
            object : LifecycleOwner {
                override val lifecycle = LifecycleRegistry(this)
            }.apply { lifecycle.currentState = Lifecycle.State.RESUMED }
        }
        ui.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides registry,
                LocalLifecycleOwner provides owner) {
                ShareDialog(sharing.review, "分享本次导出", sharing.summary(), sharing.labels) {}
            }
        }
        val confirm = ui.onNodeWithTag("shareConfirm")
        val tap = requireNotNull(confirm.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        ui.runOnIdle {
            tap()
            owner.lifecycle.currentState = Lifecycle.State.STARTED
        }
        ui.waitUntil(8000) { !sharing.review.busy }
        ui.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        confirm.assertIsEnabled()
        assertTrue(launches.isEmpty())
        ui.runOnIdle { tap(); tap() }
        ui.waitUntil(8000) { !sharing.review.busy }
        assertStreams(sharing.review.files, "application/zip", launches.single())
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    fun oldFilesUseTheSameConfirmationAndDoNotCarryThePickerGrants() {
        val destination = ExportDestination(context, archive)
        val clip = clip(1)
        val archiveFile = destination.save(ExportSelection(listOf(clip), false, false), null) {}.also(saved::add)
        val movie = destination.save(ExportSelection(listOf(clip), false, false, true), null) {}.also(saved::add)
        nextResult = Intent().apply {
            data = archiveFile.uri
            clipData = ClipData.newRawUri("extra", movie.uri).apply { addItem(ClipData.Item(archiveFile.uri)) }
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            putExtra("unrelated", "discard")
        }
        ui.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides registry) { ShareFilesButton() }
        }
        ui.onNodeWithTag("shareFiles").performClick()
        ui.waitUntil(8000) { ui.onAllNodesWithText("只选视频").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("继续混选并分享（2）").assertIsEnabled()
        ui.onNodeWithText("只选视频").performScrollTo().performClick()
        ui.onNodeWithText("查看已选").performClick()
        ui.onNodeWithText(movie.name).assertExists()
        ui.onNodeWithText(archiveFile.name).assertDoesNotExist()
        ui.onNodeWithText("显示全部").performClick()
        ui.onNodeWithText(archiveFile.name).assertExists()
        unavailable = true
        ui.onNodeWithTag("shareConfirm").performClick()
        ui.waitUntil(8000) { ui.onAllNodesWithText("无法打开系统分享", substring = true)
            .fetchSemanticsNodes().isNotEmpty() }
        unavailable = false
        ui.onNodeWithTag("shareConfirm").performClick()
        ui.waitUntil(8000) { launches.size == 3 }
        val video = ShareAttachment.inspect(context.contentResolver, movie.uri)
        for (chooser in launches.drop(1)) assertStreams(listOf(video), "video/mp4", chooser)
        ui.onNodeWithTag("shareConfirm").assertIsEnabled()
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    fun exportThreeCancelSecondRetryAndShareOnlyFirstAndLast() {
        val selection = ExportSelection((1..3).map(::clip), false, false)
        val parts = ExportPlan(selection, ClipExport(archive, root), 1).parts
        val destination = ExportDestination(context, archive)
        saved.add(destination.save(parts.first(), null) {})
        assertThrows(CancellationException::class.java) {
            destination.save(parts[1], null) { if (it > 0) throw CancellationException() }
        }
        assertTrue(ExportSharing(saved).summary().contains("第 2、3 包未完成"))
        for (part in parts.drop(1)) saved.add(destination.save(part, null) {})
        val sharing = ExportSharing(saved)
        for (file in sharing.review.files) assertEquals(file, ShareAttachment.inspect(context.contentResolver, file.uri))
        // 隔离设备可显式选择真实系统面板，便于用独立接收端查验权限和逐件摘要。
        val manual = InstrumentationRegistry.getArguments().getString("manualShare") == "1"
        ui.setContent {
            val owner = if (manual) LocalActivityResultRegistryOwner.current else registry
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides requireNotNull(owner)) {
                ShareDialog(sharing.review, "分享本次导出", sharing.summary(), sharing.labels) {}
            }
        }
        ui.onNodeWithTag("shareItem-1").performScrollTo().performClick()
        ui.onNodeWithText("第 2 包未选", substring = true).assertExists()
        ui.onNodeWithTag("shareConfirm").performClick()
        if (manual) {
            ui.waitUntil(120000) { !sharing.review.busy }
            ui.onNodeWithText("第 2 包未选", substring = true).assertExists()
            ui.onNodeWithText("发送成功", substring = true).assertDoesNotExist()
            return
        }
        ui.waitUntil(8000) { launches.isNotEmpty() }
        val all = sharing.review.files
        assertStreams(listOf(all[0], all[2]), "application/zip", launches.single())
        ui.onNodeWithText("全选已完成").performClick()
        ui.onNodeWithTag("shareConfirm").performClick()
        ui.waitUntil(8000) { launches.size == 2 }
        assertStreams(all, "application/zip", launches.last())
        ui.onNodeWithText("发送成功", substring = true).assertDoesNotExist()
    }

    @Test @SdkSuppress(minSdkVersion = 29)
    fun singleMovieIsReadBackAndCannotBeSharedAfterItGoesMissing() {
        val clip = clip(1)
        val movie = ExportSelection(listOf(clip), true, false, movie = true)
        val export = ExportDestination(context, archive).save(movie, null) {}
        saved.add(export)
        val sharing = ExportSharing(saved)
        assertEquals(clip.spec?.bytes, export.bytes)
        ui.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides registry) {
                ShareDialog(sharing.review, "分享本次导出", sharing.summary(), sharing.labels) {}
            }
        }
        ui.onNodeWithTag("shareConfirm").performClick()
        ui.waitUntil(8000) { launches.isNotEmpty() }
        assertStreams(sharing.review.files, "video/mp4", launches.single())
        assertEquals(1, context.contentResolver.delete(export.uri, null, null))
        saved.clear()
        ui.onNodeWithTag("shareConfirm").performClick()
        ui.waitUntil(8000) { sharing.review.files.single().problem != null }
        ui.onNodeWithTag("shareConfirm").assertIsNotEnabled()
        assertEquals(1, launches.size)
    }
}
