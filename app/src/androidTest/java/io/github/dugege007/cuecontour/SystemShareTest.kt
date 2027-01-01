package io.github.dugege007.cuecontour

import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dugege007.cuecontour.history.*
import io.github.dugege007.cuecontour.sharing.*
import io.github.dugege007.cuecontour.ui.ExportSharing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SystemShareTest {
    private fun file(id: Int, type: String = "application/zip") = ShareAttachment(
        Uri.parse("content://test.files/items/$id"), "same", type, 150L,
    )

    @Test fun oneItemOrSeveralUseTheNarrowestTypeAndReadOnlyGrants() {
        val a = file(1)
        val b = file(2)
        val video = file(3, "video/mp4")
        val png = file(4, "image/png")
        val jpeg = file(5, "image/jpeg")
        val other = file(6, "video/webm")
        for (item in listOf(a, video, png)) assertStreams(listOf(item), item.mimeType)
        assertStreams(listOf(b, a), "application/zip")
        assertStreams(listOf(video, other.copy(mimeType = "video/mp4")), "video/mp4")
        assertStreams(listOf(other, video), "video/*")
        assertStreams(listOf(png, jpeg), "image/*")
        assertStreams(listOf(png, a, video), "*/*")
    }

    @Test fun mixedSelectionCanNarrowWithoutRestoringUncheckedItems() = runBlocking {
        val zip = file(1)
        val video = file(2, "video/mp4")
        val other = file(3, "image/png")
        val png = file(4, "image/png").copy(sizeBytes = null)
        val all = listOf(zip, video, other, png)
        val review = ShareReview(emptyList())
        val byUri = all.associateBy { it.uri }
        review.add(listOf(zip.uri, video.uri, other.uri, zip.uri), byUri::getValue)
        review.select(review.selected - other.uri)
        review.add(listOf(other.uri, png.uri), byUri::getValue)
        review.add(emptyList()) { error("取消不读取") }
        assertEquals(all, review.files)
        assertEquals(listOf(zip, video, png), review.chosen)
        assertTrue(selectionLabel(review.chosen).contains("另有 1 件大小未知"))
        assertStreams(review.chosen, "*/*")
        review.keepOnly(ShareKind.IMAGE)
        assertEquals(listOf(png), review.chosen)
        assertStreams(review.chosen, "image/png")
        review.remove(png.uri)
        assertFalse(review.ready)
        assertEquals(listOf(zip, video, other), review.files)
        review.add(listOf(other.uri)) { error("重复项不再访问") }
        assertTrue(review.chosen.isEmpty())
    }

    @Test fun cancelingAnAddDiscardsItsPartialResultsAndReleasesTheLock() = runBlocking {
        val review = ShareReview(listOf(file(1)))
        try {
            review.add(listOf(file(2).uri, file(3).uri)) {
                if (it == file(3).uri) throw CancellationException()
                file(2)
            }
            fail("应当取消")
        } catch (_: CancellationException) {
            assertTrue(review.ready)
            assertEquals(listOf(file(1)), review.chosen)
        }
    }

    @Test fun typeAliasesGenericFallbackAndConflicts() {
        assertEquals("application/zip", ShareAttachment.resolveType("archive.ZIP", "application/octet-stream"))
        assertEquals("application/zip", ShareAttachment.resolveType("archive.zip", "application/x-zip-compressed"))
        assertEquals("image/jpeg", ShareAttachment.resolveType("photo.jpg", "image/jpg"))
        assertEquals("image/png", ShareAttachment.resolveType("screen.png", null))
        assertEquals("video/mp4", ShareAttachment.resolveType("angle.mp4", "video/*"))
        assertNull(ShareAttachment.resolveType("report.zip", "image/png"))
        assertNull(ShareAttachment.resolveType("name", "application/octet-stream"))
        assertFalse(file(1, "application/pdf").usable)
        val huge = file(2).copy(sizeBytes = Long.MAX_VALUE)
        assertTrue(selectionLabel(listOf(huge, file(3))).contains("总大小未知"))
    }

    @Test fun emptyDuplicateInvalidOrUnreadableFilesCannotBecomeRequests() {
        val valid = file(1)
        for (invalid in listOf(
            valid.copy(uri = Uri.parse("file:///private/movie.mp4")),
            valid.copy(uri = Uri.parse("content:///missing")),
            valid.copy(uri = Uri.parse("https://example.invalid/item")),
            valid.copy(sizeBytes = 0), valid.copy(problem = "失效"),
            file(2, "application/pdf"), file(3, "image/*"), file(4, "video/"),
        )) assertThrows(IllegalArgumentException::class.java) { ShareRequest(listOf(valid, invalid)) }
        assertThrows(IllegalArgumentException::class.java) { ShareRequest(emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { ShareRequest(listOf(valid, valid)) }
    }

    @Test fun interruptedExportKeepsTheOriginalCountEvenAfterEndingOrRetrying() {
        val group = newId()
        val saved = (1..3).map {
            SavedExport(file(it).uri, "模拟重命名", "重名 ($it).zip", "application/zip", 150L,
                ExportPart(group, it, 3, 3), false, false, if (it == 3) 1 else 0)
        }
        val completed = mutableListOf(saved.first())
        val partial = ExportSharing(completed)
        assertTrue(partial.summary().contains("已导出 1 / 3 包"))
        assertTrue(partial.summary().contains("第 2、3 包未完成"))
        completed.addAll(saved.drop(1))
        assertEquals(listOf(saved.first().uri), partial.review.chosen.map { it.uri })
        val retried = ExportSharing(completed, saved.last())
        assertTrue(retried.summary().contains("第 1、2 包未选"))
        assertTrue(retried.summary().contains("1 段资料残缺"))
        assertStreams(retried.review.chosen, "application/zip")
        val full = ExportSharing(completed)
        assertFalse(full.summary().contains("未完成"))
        full.review.select(setOf(saved[0].uri, saved[2].uri))
        assertTrue(full.summary().contains("第 2 包未选"))
        assertEquals(listOf(saved[0].uri, saved[2].uri), full.review.chosen.map { it.uri })
    }

    @Test fun changesAfterApprovalRequireAnotherDecisionAndSkippedFilesAreNeverOpened() = runBlocking {
        val items = listOf(file(1), file(2), file(3))
        for (modified in listOf(items[0].copy(sizeBytes = 1), items[0].copy(displayName = "changed"),
            items[0].copy(mimeType = "video/mp4"), items[0].copy(problem = "失效"))) {
            val review = ShareReview(items)
            review.select(setOf(items[0].uri, items[2].uri))
            val seen = mutableListOf<Uri>()
            assertNull(review.verify { seen.add(it); if (it == modified.uri) modified else items[2] })
            assertEquals(listOf(items[0].uri, items[2].uri), seen)
            assertFalse(review.ready)
            review.select(setOf(items[2].uri))
            val request = requireNotNull(review.verify { items[2] })
            review.select(emptySet())
            assertFalse(review.ready)
            assertEquals(listOf(items[2]), request.files)
        }
    }
}

internal fun assertStreams(files: List<ShareAttachment>, mime: String, chooser: Intent =
    SystemShare.chooser(ShareRequest(files))) {
    val uris = files.map { it.uri }
    assertEquals(Intent.ACTION_CHOOSER, chooser.action)
    val intent = requireNotNull(IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java))
    assertNull(intent.component)
    assertNull(intent.`package`)
    assertNull(intent.data)
    assertEquals(mime, intent.type)
    if (uris.size == 1) {
        assertEquals(Intent.ACTION_SEND, intent.action)
        assertEquals(uris.single(), IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
    } else {
        assertEquals(Intent.ACTION_SEND_MULTIPLE, intent.action)
        assertEquals(uris, IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
    }
    for (carrier in listOf(intent, chooser)) {
        val data = requireNotNull(carrier.clipData)
        assertEquals(uris, (0 until data.itemCount).map { data.getItemAt(it).uri })
        val mask = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, carrier.flags and mask)
    }
}
