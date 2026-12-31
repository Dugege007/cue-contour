package io.github.dugege007.cuecontour

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.dugege007.cuecontour.capture.ScanRound
import io.github.dugege007.cuecontour.core.*
import io.github.dugege007.cuecontour.history.*
import io.github.dugege007.cuecontour.ui.TrainingSession
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException

/** 默认做同进程重开。测试计划中的两次独立调用用于验证跨进程和未完成录像重建。 */
@RunWith(AndroidJUnit4::class)
class ReturnProcessTest {
    private companion object {
        val instance = newId()
    }

    @Test
    fun reopenInReverseOrderWithNewBallsAndAnInterruptedClip() {
        val args = InstrumentationRegistry.getArguments()
        val phase = args.getString("hallPhase") ?: "single"
        require(phase in setOf("single","enroll","reopen"))
        val token = if (phase == "single") newId() else requireNotNull(args.getString("hallToken"))
        require(token.validId())
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = File(context.cacheDir,"hall-$token")
        val receipt = File(root,"ready")
        if (phase != "reopen") {
            check(root.mkdir())
            val store = TableArchive(File(root,"tables"))
            val first = RevisitRig(store).enroll(18)
            RevisitRig(store).enroll(43)
            val table = requireNotNull(first.current.forCalibration())
            val draft = LayoutDraft(table,listOf(
                Ball("cue",BallKind.CUE,TablePoint(801.0,1090.0)),
                Ball("red",BallKind.SOLID,TablePoint(401.0,550.0)),
            ))
            val history = TrainingLibrary(File(root,"training"))
            val round = ScanRound(token,2)
            history.save(TrainingSession(draft,null,true),round)
            val clips = ClipArchive(history)
            val ticket = clips.prepare(round)
            syntheticMovie(ticket.file,rotation=90)
            assertTrue(clips.load().clips.isEmpty())
            if (phase == "single") assertNotNull(clips.finish(ticket.clip.id,true))
            receipt.writeText(listOf(instance,first.head.id,first.head.version,ticket.clip.id).joinToString("\n"))
            if (phase == "enroll") return
        }

        val (previous,id,version,clipId) = receipt.readLines().also { require(it.size == 4 && it.all(String::validId)) }
        if (phase == "reopen") assertNotEquals(previous,instance)
        val tables = File(root,"tables")
        val store = TableArchive(tables)
        val history = TrainingLibrary(File(root,"training"))
        val clips = ClipArchive(history)
        val prior = history.load().games.single()
        val interrupted = clips.load().clips.single()
        assertEquals(ScanRound(token,2),prior.round)
        assertEquals(prior.round,interrupted.round)
        assertEquals(clipId,interrupted.id)
        assertTrue(interrupted.interrupted)
        assertEquals(90,requireNotNull(interrupted.spec).rotation)
        val known = store.catalog().entries
        assertEquals(2,known.size)
        assertEquals(1,known.map { it.current.name }.distinct().size)
        val original = known.single { it.head.id == id }
        assertEquals(version,original.head.version)
        val low = TableArchive(tables,available={ 0L })
        val error = runCatching { low.revise(original.head,"缺空间",original.current.shape) }.exceptionOrNull()
        assertTrue(error is IOException)
        assertEquals(original.head,store.open(original.head).head)

        with(RevisitRig(store,ScanKey(token,1,3))) {
            val review = review(18)
            assertEquals(original.head,review.entry.head)
            val start = requireNotNull(review.registered())
            assertTrue(review.report(start)!!.estimate.balls.isEmpty())
            var events = 0
            fun receive(f: TrackedFrame): SurveyFrame {
                val detected = BallObservation(point(348.0,1320.0,28.575),BallKind.CUE,.98)
                val checks = ScanChecks(key,f.camera.info,true,true)
                val result = review.offer(f,f.camera.info,listOf(detected),TableZone.entries.toSet(),1.0,checks=checks)
                assertTrue(result == ViewDecision.ACCEPTED || result == ViewDecision.REPEATED)
                val progress = requireNotNull(review.progress(f))
                if (progress.completedNs == now) events++
                return progress
            }
            assertFalse(receive(start).ready)
            fun step(x: Int, y: Int) = receive(requireNotNull(review.follow(requireNotNull(frame(x,y)))))
            assertFalse(step(0,560).ready)
            val done = step(820,-140)
            assertTrue(done.ready)
            assertTrue(done.returning)
            val current = done.fusion.estimate.balls.single()
            assertEquals(BallKind.CUE,current.kind)
            assertEquals(348.0,current.center.xMm,.001)
            assertEquals(1320.0,current.center.yMm,.001)
            assertTrue(step(820,-140).ready)
            assertEquals(1,events)
            assertNull(review.report(start))
            val updated = store.revise(original.head,"更名",original.current.shape)
            assertNull(review.registered())
            val restored = store.undo(updated.head)
            assertEquals(version,restored.head.version)
            assertNotEquals(original.head.generation,restored.head.generation)
            assertNull(review.registered())
            assertTrue(runCatching { store.open(original.head) }.exceptionOrNull() is IllegalStateException)
            val stale = runCatching { store.revise(original.head,"迟到",original.current.shape) }
            assertTrue(stale.exceptionOrNull() is IllegalStateException)
            assertEquals(restored.head,store.open(restored.head).head)
            val again = RevisitRig(store,ScanKey(token,1,4)).review(18)
            val empty = requireNotNull(again.registered())
            assertTrue(again.report(empty)!!.estimate.balls.isEmpty())
            assertTrue(store.forget(restored.head))
            assertNull(again.registered())
        }
        assertNotEquals(id,store.catalog().entries.single().head.id)
        val game = history.load().games.single()
        assertEquals(prior.id,game.id)
        assertEquals(prior.session.draft.balls,game.session.draft.balls)
        assertEquals(interrupted,clips.load().clips.single())
        assertTrue(root.deleteRecursively())
    }
}
