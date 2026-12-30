package io.github.dugege007.cuecontour

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dugege007.cuecontour.capture.*
import io.github.dugege007.cuecontour.history.*
import io.github.dugege007.cuecontour.ui.TrainingSession
import java.io.File
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ClipArchiveTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val root by lazy { File(context.cacheDir, "test-${newId()}") }
    private val library by lazy { TrainingLibrary(root) }
    private val archive by lazy { ClipArchive(library) }
    private val round = ScanRound(newId(), 1)
    @After fun clearGeneratedInput() { root.deleteRecursively() }

    @Test
    fun repeatedFinishAndSeparateDeletionDoNotChangeTheOriginalRound() {
        val a = archive.prepare(round)
        syntheticMovie(a.file, rotation = 90)
        assertTrue(archive.load().clips.isEmpty())
        val b = archive.prepare(round)
        a.file.copyTo(b.file)
        val c = archive.prepare(round.copy(number = 2))
        a.file.copyTo(c.file)
        val later = requireNotNull(archive.finish(c.clip.id, false))
        val earlier = requireNotNull(archive.finish(a.clip.id, false))
        assertEquals(earlier, archive.finish(a.clip.id, true))
        assertEquals(1, earlier.round.number)
        assertEquals(2, later.round.number)
        val spec = requireNotNull(earlier.spec)
        assertEquals(240, spec.displayWidth)
        assertEquals(320, spec.displayHeight)
        assertTrue(spec.durationMs in 2800L..3200L)
        assertNotNull(archive.finish(b.clip.id, false))
        val index = ClipArchive(TrainingLibrary(root)).load()
        assertEquals(3, index.clips.size)
        assertEquals(2, index.clips.count { it.round == round })
        assertTrue(library.load().games.isEmpty())
        val session = TrainingSession(TrainingSession.random(474).getOrThrow().draft, null, true)
        val game = library.save(session, round)
        archive.remove(a.clip.id)
        assertFalse(a.file.exists())
        assertEquals(2, archive.load().clips.size)
        assertTrue(b.file.isFile && c.file.isFile)
        assertEquals(game.id, library.load().games.single().id)
        assertNull(archive.finish(a.clip.id, false))
    }

    @Test
    fun restartIndexesDecodablePendingClipOnceAndKeepsMissingVideoUnavailable() {
        val id = newId()
        val dir = File(root, "clips").apply { mkdirs() }
        // 模拟上次的进程已写完视频，未收到完成事件。
        val pending = JSONObject().put("id", id).put("v", 1).put("created", 101L).put("interrupted", false)
        pending.putRound(round)
        File(dir, "$id.json").writeText(pending.toString())
        syntheticMovie(archive.video(id))
        val recovered = archive.load().clips.single()
        assertTrue(recovered.interrupted)
        assertNotNull(recovered.spec)
        assertEquals(recovered, archive.load().clips.single())
        assertTrue(archive.video(id).delete())
        assertNull(archive.load().clips.single().spec)
        archive.remove(id)
        assertTrue(archive.load().clips.isEmpty())
    }

    @Test
    fun noSpaceEmptyFileAndBrokenContainerAreNeverSuccess() {
        val small = ClipArchive(TrainingLibrary(root) { 2500 })
        assertTrue(runCatching { small.prepare(round) }.exceptionOrNull() is NoClipSpace)
        assertTrue(runCatching { archive.video("../test") }.isFailure)
        val blank = archive.prepare(round)
        assertNull(archive.finish(blank.clip.id, true))
        assertTrue(archive.load().clips.isEmpty())
        val broken = archive.prepare(round)
        broken.file.writeText("not a movie")
        assertNull(archive.finish(broken.clip.id, false))
        assertNull(archive.load().clips.single().spec)
        assertTrue(broken.file.exists())
        archive.remove(broken.clip.id)
        assertTrue(archive.load().clips.isEmpty())
    }
}
