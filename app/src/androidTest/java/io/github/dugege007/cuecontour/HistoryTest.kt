package io.github.dugege007.cuecontour

import android.content.Context
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dugege007.cuecontour.capture.*
import io.github.dugege007.cuecontour.core.*
import io.github.dugege007.cuecontour.history.*
import io.github.dugege007.cuecontour.ui.*
import java.io.File
import java.io.IOException
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HistoryTest {
    @get:Rule val ui = createComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val root by lazy { File(context.cacheDir, "test-${newId()}") }
    private val store by lazy { TrainingLibrary(root) }
    private val sample = TrainingSession.random(17001).getOrThrow()

    @After fun cleanTestOnly() { root.deleteRecursively() }

    @Test
    fun sameSeedKeepsTwoIndependentLayoutsAndNoTemporaryState() {
        assertTrue(store.load().games.isEmpty())
        val a = store.save(sample, null)
        val p = sample.draft.balls.first().center
        val moved = sample.draft.edit("cue", p.copy(xMm = p.xMm + .35))
        val edited = sample.withEdit(moved).copy(confirmed = true, planIndex = 2).choose(BallGroup.STRIPE)
        val b = store.save(edited, null)
        val loaded = TrainingLibrary(root).load()
        assertEquals(2, loaded.games.size)
        assertEquals(0, loaded.unreadable)
        val restored = loaded.games.single { it.id == b.id }.session
        assertTrue(restored.groupChosen)
        assertEquals(BallGroup.STRIPE, restored.group)
        assertEquals(moved.balls, restored.draft.balls)
        assertEquals(1, restored.editCount)
        assertEquals(0, restored.planIndex)
        assertTrue(restored.draft.previous.isEmpty())
        assertEquals(sample.draft.balls, loaded.games.single { it.id == a.id }.session.draft.balls)
        assertNotEquals(sample.draft.balls, restored.draft.balls)
        val content = File(root, "games/${b.id}.json").readText()
        for (field in listOf("undo", "plan", "uri", "bitmap", "pose")) assertFalse(content.contains("\"$field\""))
        assertTrue(runCatching { store.save(edited.withEdit(moved), null) }.isFailure)
        store.removeGame(b.id)
        assertEquals(a.id, store.load().games.single().id)
    }

    @Test
    fun malformedRecordUnsupportedVersionAndShortWriteAreIsolated() {
        val ok = store.save(sample, null)
        val version = store.save(sample, null)
        val bad = File(root, "games/${newId()}.json").apply { writeText("{") }
        val file = File(root, "games/${version.id}.json")
        file.writeText(JSONObject(file.readText()).put("v", 2).toString())
        File(root, "games/${ok.id}.json.new").writeText("truncated")
        val emptyDisk = TrainingLibrary(root) { 0 }
        assertTrue(runCatching { emptyDisk.save(sample, null) }.exceptionOrNull() is IOException)
        assertTrue(runCatching { store.removeGame("../${ok.id}") }.isFailure)
        val loaded = TrainingLibrary(root).load()
        assertEquals(ok.id, loaded.games.single().id)
        assertEquals(2, loaded.unreadable)
        assertEquals("{", bad.readText())
        assertEquals(2, JSONObject(file.readText()).getInt("v"))
        val blocked = File(root, "blocked").apply { writeText("file") }
        assertTrue(runCatching { TrainingLibrary(blocked).save(sample, null) }.isFailure)
    }

    @Test
    fun realCaptureRetainsRoundAndOldProfileCannotBorrowTheDefaultGeometry() {
        val t = sample.draft.table
        val old = TableSpec(1262.5, t.heightMm, t.ballDiameterMm, t.pockets, t.revision)
        val round = ScanRound(newId(), 3)
        val snap = TrainingSession(LayoutDraft(old, sample.draft.balls), null, true,
            origin = Origin.STILL, initialCandidates = 6, editCount = 2)
        store.save(snap, round)
        val game = store.load().games.single()
        assertEquals(round, game.round)
        val saved = game.session
        assertEquals(6, saved.initialCandidates)
        assertEquals(2, saved.editCount)
        assertEquals(1262.5, saved.draft.table.widthMm, 0.0)
        assertEquals(t.pockets, saved.draft.table.pockets)
        assertNull(TableProfiles.forTable(saved.draft.table))
        ui.setContent { CompositionLocalProvider(LocalLibrary provides store) { HistoryScreen {} } }
        ui.waitUntil(8000) { ui.onAllNodesWithText("相机定格").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("相机定格").performClick()
        ui.onNodeWithText("缺少原桌型轮廓", substring = true).assertExists()
        ui.onNodeWithTag("shotStats").assertDoesNotExist()
    }

    @Test
    fun emptySaveReopenSaveCopyAndDeleteOnlyTheChosenRecord() {
        var first by mutableStateOf(true)
        ui.setContent {
            CompositionLocalProvider(LocalLibrary provides store) {
                if (first) TrainingBoard(sample, {}, { first = false }, null, "练习", "#17001")
                else HistoryScreen {}
            }
        }
        ui.onNodeWithText("保存").performClick()
        ui.waitUntil(8000) { ui.onAllNodesWithText("已保存").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithTag("saveGame").assertIsNotEnabled()
        val id = store.load().games.single().id
        ui.onNodeWithContentDescription("返回首页").performClick()
        ui.waitUntil(8000) { ui.onAllNodesWithTag("game-$id").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithTag("game-$id").performClick()
        ui.onNodeWithText("花色").performScrollTo().performClick()
        ui.onNodeWithText("另存").performClick()
        ui.waitUntil(8000) { ui.onAllNodesWithText("已保存").fetchSemanticsNodes().isNotEmpty() }
        val copy = store.load().games.single { it.id != id }
        assertEquals(BallGroup.STRIPE, copy.session.group)
        assertEquals(BallGroup.SOLID, store.load().games.single { it.id == id }.session.group)
        ui.onNodeWithText("删除").performClick()
        ui.onNodeWithText("取消").performClick()
        assertEquals(2, store.load().games.size)
        ui.onNodeWithText("删除").performClick()
        ui.onNodeWithText("确认删除").performClick()
        ui.waitUntil(8000) { ui.onAllNodesWithTag("game-${copy.id}").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(copy.id, store.load().games.single().id)
    }
}
