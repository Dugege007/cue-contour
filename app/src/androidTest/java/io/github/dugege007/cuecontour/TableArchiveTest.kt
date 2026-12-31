package io.github.dugege007.cuecontour

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dugege007.cuecontour.capture.Origin
import io.github.dugege007.cuecontour.core.*
import io.github.dugege007.cuecontour.history.*
import io.github.dugege007.cuecontour.ui.TrainingSession
import java.io.File
import java.io.IOException
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TableArchiveTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val root by lazy { File(context.cacheDir, "test-tables-${newId()}") }
    private val store by lazy { TableArchive(root) }
    private val first = TableShape.template(TableProfiles.STUDY.table)
    private val second = TableShape.template(TableProfiles.HUACAI.table)

    @After fun cleanTestOnly() { root.deleteRecursively() }

    @Test
    fun sameNameSurvivesReopenAndUndoRejectsTheOldGeneration() {
        val one = store.create("练习桌", first)
        val two = store.create("练习桌", second)
        val reopened = TableArchive(root)
        assertEquals(setOf(one.head.id, two.head.id), reopened.catalog().entries.map { it.head.id }.toSet())
        val v2 = reopened.revise(one.head, "短边窗旁", second)
        assertEquals(1270.0, store.open(v2.head).current.shape.width.mm, .0)
        assertEquals("练习桌", store.previous(v2.head)?.name)
        assertTrue(runCatching { store.revise(one.head, "过期", first) }.isFailure)
        val back = store.undo(v2.head)
        assertEquals(one.current.id, back.current.id)
        assertEquals(1260.0, store.open(back.head).current.shape.width.mm, .0)
        assertNotEquals(one.head.generation, back.head.generation)
        assertTrue(runCatching { store.forget(one.head) }.isFailure)
        assertEquals(3, store.revise(back.head, "重新采纳", first).current.number)
        assertEquals(two.current.id, store.open(two.head).current.id)
        assertFalse(root.walkTopDown().filter { it.isFile }.any {
            val words = it.readText()
            listOf("frame", "bitmap", "uri", "camera", "balls", "landscape", "mp4").any { word ->
                words.contains("\"$word\"")
            }
        })
    }

    @Test
    fun fullDiskFailedMeshOrInterruptedUpdateCannotReplaceAnActiveVersion() {
        val base = store.create("甲", first)
        fun same() = assertEquals(base.head, TableArchive(root).catalog().entries.single().head)
        for (failure in listOf(
            TableArchive(root, available = { 0 }),
            TableArchive(root, available = { if (it.name == "heads") 0 else Long.MAX_VALUE }),
            TableArchive(root, validate = { throw IOException("模型失败") }),
        )) {
            assertTrue(runCatching { failure.revise(base.head, "乙", second) }.isFailure)
            same()
        }
        File(root, "heads/${base.head.id}.json.new").writeText("truncated")
        same()
        assertEquals(2, store.revise(base.head, "下一版", second).current.number)
    }

    @Test
    fun corruptAndFutureRecordsAreIsolatedAndNeverBecomeAnEmptyValidVersion() {
        val old = store.create("旧", first)
        val fresh = store.create("新", second)
        File(root, "heads/${newId()}.json").writeText("{")
        val file = File(root, "versions/${fresh.head.id}/${fresh.head.version}.json")
        val updated = JSONObject(file.readText()).put("v", 2).toString()
        file.writeText(updated)
        val catalog = TableArchive(root).catalog()
        assertEquals(2, catalog.unreadable)
        assertEquals(old.head, catalog.entries.single().head)
        assertTrue(runCatching { store.revise(fresh.head, "覆盖", first) }.isFailure)
        assertEquals(updated, file.readText())
        file.writeText(JSONObject(updated).put("v", 1).put("space", "unknown").toString())
        assertTrue(runCatching { store.open(fresh.head) }.isFailure)
    }

    @Test
    fun interruptedForgetHidesImmediatelyCanRetryAndDoesNotTouchHistory() {
        val a = store.create("甲", first)
        val b = store.create("乙", second)
        val file = File(root, "heads/${a.head.id}.json")
        val previousIndex = file.readText()
        val spec = a.current.forCalibration()!!
        val history = TrainingLibrary(File(root, "training"))
        val snap = TrainingSession(LayoutDraft(spec, Practice.generate(42, spec, 1, 1).getOrThrow().balls),
            null, true, origin = Origin.STILL)
        history.save(snap, null)
        val debris = File(root, "versions/${a.head.id}/incomplete").apply { mkdir() }
        assertFalse(store.forget(a.head))
        assertEquals(1, store.catalog().pendingCleanup)
        assertEquals(b.head, store.catalog().entries.single().head)
        assertTrue(debris.delete())
        file.writeText(previousIndex)
        val restarted = TableArchive(root)
        assertEquals(0, restarted.catalog().pendingCleanup)
        assertFalse(debris.parentFile!!.exists())
        assertFalse(file.exists())
        assertTrue(runCatching { store.open(a.head) }.isFailure)
        assertTrue(runCatching { store.revise(a.head, "迟到", first) }.isFailure)
        assertTrue(runCatching { store.undo(a.head) }.isFailure)
        val saved = history.load().games.single().session
        assertEquals(snap.draft.balls, saved.draft.balls)
        assertEquals(spec.revision, saved.draft.table.revision)
        assertNull(TableProfiles.forTable(saved.draft.table))
    }
}
