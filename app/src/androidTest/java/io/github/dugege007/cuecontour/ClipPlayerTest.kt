package io.github.dugege007.cuecontour

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dugege007.cuecontour.capture.*
import io.github.dugege007.cuecontour.history.*
import io.github.dugege007.cuecontour.ui.*
import java.io.File
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ClipPlayerTest {
    @get:Rule val ui = createComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val root by lazy { File(context.cacheDir, "test-${newId()}") }
    private val library by lazy { TrainingLibrary(root) }
    private val archive by lazy { ClipArchive(library) }
    private val round = ScanRound(newId(), 1)

    @After fun clearGeneratedInput() { root.deleteRecursively() }

    private fun present(label: String) = ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
    private fun waitFor(tag: String) {
        ui.waitUntil(15000) { ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun open() {
        ui.setContent { CompositionLocalProvider(LocalLibrary provides library) { HistoryScreen {} } }
        waitFor("history")
    }

    @Test
    fun playWithoutCameraPauseSeekFullScreenThenDeleteOnlyOneClip() {
        val a = archive.prepare(round)
        syntheticMovie(a.file)
        val b = archive.prepare(round)
        a.file.copyTo(b.file)
        requireNotNull(archive.finish(a.clip.id, false))
        requireNotNull(archive.finish(b.clip.id, false))
        val game = library.save(TrainingSession(TrainingSession.random(78).getOrThrow().draft, null, true), round)
        open()
        ui.onNodeWithText("录像").performClick()
        ui.onNodeWithTag("preview").assertDoesNotExist()
        ui.onNodeWithTag("clip-${a.clip.id}").performClick()
        ui.waitUntil(15000) { present("暂停") || present("重播") || present("播放") }
        if (present("重播")) ui.onNodeWithText("重播").performClick()
        if (present("播放")) ui.onNodeWithText("播放").performClick()
        ui.onNodeWithText("暂停").performClick()
        ui.onNodeWithTag("timeline").performTouchInput { click(center) }
        val time = ui.onNodeWithTag("playTime").fetchSemanticsNode().config[SemanticsProperties.Text].single().text
        assertTrue(time, time.startsWith("00:01"))
        ui.onNodeWithText("全屏").performClick()
        ui.onNodeWithText("历史录像").assertDoesNotExist()
        ui.onNodeWithText("退出全屏").performClick()
        ui.onNodeWithText("删除录像").performClick()
        ui.onNodeWithText("取消").performClick()
        assertTrue(a.file.exists())
        ui.onNodeWithText("删除录像").performClick()
        ui.onNodeWithText("确认删除").performClick()
        waitFor("clip-${b.clip.id}")
        ui.waitUntil(12000) { ui.onAllNodesWithTag("clip-${a.clip.id}").fetchSemanticsNodes().isEmpty() }
        assertFalse(a.file.exists())
        assertTrue(b.file.isFile)
        assertEquals(game.id, library.load().games.single().id)
        ui.onNodeWithText("查看同局 2 条记录").performClick()
        ui.onNodeWithTag("game-${game.id}").assertExists()
        ui.onNodeWithTag("clip-${b.clip.id}").assertExists()
    }

    @Test
    fun missingRecordingBlockedWithoutTouchingOtherGames() {
        val bad = archive.prepare(round)
        bad.file.writeText("invalid")
        assertNull(archive.finish(bad.clip.id, true))
        library.save(TrainingSession.random(53).getOrThrow(), null)
        open()
        ui.onNodeWithText("1 局 · 0 段").assertExists()
        ui.onNodeWithText("文件不可用").performClick()
        ui.onNodeWithText("这段录像缺失", substring = true).assertExists()
        ui.onNodeWithText("播放").assertDoesNotExist()
        ui.onNodeWithContentDescription("返回历史").performClick()
        ui.onNodeWithText("球局").performClick()
        ui.onNodeWithText("#53", substring = true).assertExists()
    }
}
