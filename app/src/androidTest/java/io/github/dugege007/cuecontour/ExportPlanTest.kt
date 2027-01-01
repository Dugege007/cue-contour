package io.github.dugege007.cuecontour

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dugege007.cuecontour.capture.ScanRound
import io.github.dugege007.cuecontour.history.*
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CancellationException
import java.util.zip.ZipFile

@RunWith(AndroidJUnit4::class)
class ExportPlanTest {
    private val root by lazy { File(ApplicationProvider.getApplicationContext<Context>().cacheDir,newId()) }
    private val archive by lazy { ClipArchive(TrainingLibrary(root)) }
    @After fun clear() { root.deleteRecursively() }

    private fun clips(n: Int) = (1..n).map { i ->
        val ticket = archive.prepare(ScanRound(newId(),i))
        syntheticMovie(ticket.file,rotation=90)
        requireNotNull(archive.finish(ticket.clip.id,false))
    }

    @Test fun partsAreIndependentInOrderAndAnOversizedClipStaysIntact() {
        val all = clips(4)
        val request = ExportSelection(listOf(all[3],all[1],all[0]),true,false)
        val exporter = ClipExport(archive,root)
        val two = exporter.estimate(request.copy(clips=request.clips.take(2)))
        val plan = ExportPlan(request,exporter,two)
        assertEquals(2,plan.parts.size)
        assertFalse(plan.largeSingle)
        assertEquals(request.clips,plan.parts.flatMap { it.clips })
        assertSame(request,ExportPlan(request,exporter,plan.estimated).parts.single())
        val huge = ExportPlan(request,exporter,1)
        assertTrue(huge.largeSingle)
        assertEquals(3,huge.parts.size)
        assertEquals(2,plan.parts.map { it.name }.distinct().size)
        assertEquals(2,plan.parts.map { it.exportId }.distinct().size)
        for ((i,part) in plan.parts.withIndex()) {
            val file = File(root,part.name)
            file.outputStream().use { exporter.write(part,it) }
            if (androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("keepSynthetic") == "1")
                file.copyTo(File(root.parentFile,"synthetic-${file.name}"))
            ZipFile(file).use { zip ->
                val meta = JSONObject(zip.getInputStream(zip.getEntry("batch.json")).bufferedReader().use { it.readText() })
                assertEquals(request.exportId,meta.getString("setId"))
                assertEquals(2,meta.getInt("parts"))
                assertEquals(i+1,meta.getInt("part"))
                assertEquals(3,meta.getInt("totalClips"))
                assertEquals(part.clips.size,meta.getJSONArray("clips").length())
                for (clip in all) assertEquals(clip in part.clips,zip.getEntry("clips/${clip.id}/original.mp4") != null)
            }
        }
        assertTrue(runCatching { ExportPlan(request,exporter,0) }.isFailure)
        assertTrue(runCatching { ExportPlan(plan.parts.first(),exporter) }.isFailure)
    }

    @Test fun digestIsForTheClosedStreamIncludingItsLastByte() {
        val payload = ByteArray(268000) { it.toByte() }
        fun read(data: ByteArray) {
            val receipt = ExportReceipt()
            val out = ByteArrayOutputStream()
            var written = 0L
            receipt.stream(out) { written=it }.use {
                it.write(payload,0,payload.lastIndex)
                it.write(payload.last().toInt())
            }
            assertArrayEquals(payload,out.toByteArray())
            assertEquals(payload.size.toLong(),written)
            var result = 0f
            data.inputStream().use { receipt.verify(it) { value -> result=value } }
            assertEquals(1f,result,0f)
        }
        read(payload)
        for (data in listOf(payload.copyOf(payload.lastIndex),payload+1.toByte(),
            payload.copyOf().apply { this[lastIndex]++ })) {
            assertTrue(runCatching { read(data) }.exceptionOrNull() is ExportReadbackFailed)
        }
    }

    @Test fun cancellationDoesNotInvalidateTheSourceAndTheSamePartCanRetry() {
        val originals = clips(2)
        val request = ExportSelection(originals,false,false)
        val exporter = ClipExport(archive,root)
        val plan = ExportPlan(request,exporter,1)
        val saved = File(root,plan.parts.first().name)
        saved.outputStream().use { exporter.write(plan.parts.first(),it) }
        val hash = ClipFiles.sha256(saved)
        val next = plan.parts.last()
        val failure = runCatching {
            val receipt = ExportReceipt()
            receipt.stream(ByteArrayOutputStream()) { throw CancellationException() }.use { exporter.write(next,it) }
        }
        assertTrue(failure.exceptionOrNull() is CancellationException)
        val copy = ByteArrayOutputStream()
        exporter.write(next,copy)
        assertTrue(copy.size() > 100)
        assertEquals(hash,ClipFiles.sha256(saved))
        assertTrue(archive.load().clips.containsAll(originals))
    }
}
