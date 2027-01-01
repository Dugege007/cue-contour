package io.github.dugege007.cuecontour

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dugege007.cuecontour.capture.*
import io.github.dugege007.cuecontour.history.*
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipFile

@RunWith(AndroidJUnit4::class)
class ClipExportTest {
    private val root by lazy { File(ApplicationProvider.getApplicationContext<Context>().cacheDir,newId()) }
    private val archive by lazy { ClipArchive(TrainingLibrary(root)) }
    @After fun clear() { root.deleteRecursively() }

    @Test fun nonAdjacentClipsHaveSeparateManifestsAndCannotIncludeOthersOrExtendTheSelection() {
        val round = ScanRound(newId(),1)
        val source = (1..3).map { i ->
            val ticket = archive.prepare(round.copy(number=i))
            syntheticMovie(ticket.file,rotation=if (i == 1) 0 else 90)
            requireNotNull(archive.finish(ticket.clip.id,false))
        }
        val chosen = listOf(source.first(),source.last())
        val request = ExportSelection(chosen,false,false)
        val file = File(root,request.name)
        val exporter = ClipExport(archive,root)
        file.outputStream().use { exporter.write(request,it) }
        ZipFile(file).use { zip ->
            val all = zip.entries().toList().map { it.name }
            val skipped = source[1].id
            assertTrue(all.none { skipped in it })
            assertEquals(6,all.size)
            fun read(name: String) = zip.getInputStream(zip.getEntry(name)).bufferedReader().use { it.readText() }
            val batch = JSONObject(read("batch.json")).getJSONArray("clips")
            val sums = read("checksums.sha256").lines().filter { it.isNotEmpty() }
            assertEquals(5,sums.size)
            for ((i,clip) in chosen.withIndex()) {
                val path = "clips/${clip.id}/"
                assertEquals(clip.id,batch.getJSONObject(i).getString("clipId"))
                assertEquals(clip.id,JSONObject(read(path+"manifest.json")).getString("clipId"))
                assertTrue("${ClipFiles.sha256(archive.video(clip.id))}  ${path}original.mp4" in sums)
            }
        }
        assertTrue(runCatching { ExportSelection(listOf(chosen[0],chosen[0]),false,false) }.isFailure)
        assertTrue(runCatching { ExportSelection(chosen,false,false,movie=true) }.isFailure)
        archive.remove(chosen.first().id)
        val target = java.io.ByteArrayOutputStream()
        assertTrue(runCatching { exporter.write(request,target) }.isFailure)
        assertEquals(0,target.size())
        assertTrue(archive.video(source[1].id).isFile)
    }

    @Test fun rotationChangesNeverMoveDrawingsToOtherPixels() {
        for (rotation in listOf(0,90,180,270)) {
            val pixels = Yuv420(320,240)
            pixels.y.fill(32)
            pixels.u.fill(128.toByte())
            pixels.v.fill(128.toByte())
            val crop = io.github.dugege007.cuecontour.core.FrameCrop(0,0,320,240,rotation)
            val p = crop.rotate(io.github.dugege007.cuecontour.core.ImagePoint(104.0,64.0))
            val record = JSONObject().put("width",crop.uprightWidth).put("height",crop.uprightHeight)
                .put("rotation",rotation).put("style",1).put("circles16",org.json.JSONArray())
                .put("rack16",org.json.JSONArray())
                .put("rails16",org.json.JSONArray().put(org.json.JSONArray(listOf(
                    (p.xPx-20)*16,p.yPx*16,(p.xPx+20)*16,p.yPx*16))))
            RecordedInk(320,240).use { it.paint(pixels,record,3f) }
            assertTrue((pixels.y[64*320+104].toInt() and 255) > 130)
            assertEquals(32,pixels.y[100*320+85].toInt())
        }
    }
}
