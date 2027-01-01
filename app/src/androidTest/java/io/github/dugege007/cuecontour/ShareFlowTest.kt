package io.github.dugege007.cuecontour

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.core.app.ActivityOptionsCompat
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
    private val registry = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                input: I, options: ActivityOptionsCompat?) {
                launches.add(contract.createIntent(context, input))
                dispatchResult(requestCode, Activity.RESULT_CANCELED, null)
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
