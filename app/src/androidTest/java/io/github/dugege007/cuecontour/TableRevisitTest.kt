package io.github.dugege007.cuecontour

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dugege007.cuecontour.capture.ScanState
import io.github.dugege007.cuecontour.core.*
import io.github.dugege007.cuecontour.history.*
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class TableRevisitTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val folder by lazy { File(context.cacheDir,"visit-" + newId()) }
    private val archive by lazy { TableArchive(folder) }
    private val zones = TableZone.entries.toSet()

    @After fun cleanTestFiles() { folder.deleteRecursively() }

    @Test
    fun reopensSameNamedTablesResolvesFreshPoseAndStartsWithAnEmptyRound() {
        val a = RevisitRig(archive).enroll(18)
        RevisitRig(archive).enroll(43)
        val reopened = TableArchive(folder)
        with(RevisitRig(reopened,ScanKey("new",1,3))) {
            val visit = visit()
            val missing = probe(visit,820,18,emptySet())
            assertEquals(RevisitStatus.NEED_VIEW,missing.result.status)
            assertNull(visit.review(missing))
            val first = probe(visit,820,18)
            assertNull(visit.review(first))
            val actual = probe(visit,-820,18)
            assertEquals(RevisitStatus.DISTINCT,actual.result.status)
            val review = requireNotNull(visit.review(actual))
            assertEquals(a.head,review.entry.head)
            assertEquals(a.current.landmarks!!.cells,review.entry.current.landmarks!!.cells)
            assertNull(visit.review(actual))
            val fresh = requireNotNull(review.follow(requireNotNull(frame(-700,110))))
            assertEquals(-70.0,fresh.camera.eye.x,.001)
            assertEquals(1380.0,fresh.camera.eye.y,.001)
            assertEquals("local-" + a.head.version,fresh.table.revision)
            assertTrue(review.report(fresh)!!.estimate.balls.isEmpty())
            assertEquals(ViewDecision.UNRELIABLE,review.offer(fresh,fresh.camera.info,emptyList(),zones,1.0))
            assertTrue(review.report(fresh)!!.estimate.balls.isEmpty())
            fun add(side: Int): TrackedFrame {
                val tracked = requireNotNull(review.follow(requireNotNull(frame(side,230))))
                val detected = BallObservation(point(430.0,239.0,57.15/2),BallKind.CUE,.98)
                assertEquals(ViewDecision.STALE,review.offer(tracked,fresh.camera.info,listOf(detected),zones,1.0))
                assertEquals(ViewDecision.ACCEPTED,review.offer(tracked,tracked.camera.info,listOf(detected),zones,1.0))
                return tracked
            }
            val one = add(-820)
            val two = add(820)
            assertNull(review.report(one))
            val hit = requireNotNull(review.report(two)).evidence.single()
            assertEquals(2,hit.views)
            assertEquals(430.0,hit.ball.center.xMm,1e-5)
            assertEquals(239.0,hit.ball.center.yMm,1e-5)
            val last = requireNotNull(review.follow(requireNotNull(frame(390))))
            assertEquals(ViewDecision.MOVED,review.offer(last,last.camera.info,emptyList(),zones,1.0,moved=true))
            assertFalse(last.valid(now))
            assertNull(review.report(last))
        }
        with(RevisitRig(reopened,ScanKey("new",1,4))) {
            val review = review(18)
            val fresh = requireNotNull(review.follow(requireNotNull(frame(810))))
            assertTrue(review.report(fresh)!!.estimate.balls.isEmpty())
        }
    }

    @Test
    fun consecutiveMeasurementsAllowOnlyTheCurrentlyRegisteredPicture() {
        RevisitRig(archive).enroll(29)
        with(RevisitRig(archive)) {
            val review = review(29)
            val valid = requireNotNull(review.registered())
            assertEquals(now,valid.stampNs)
            assertEquals(-190.0,valid.camera.eye.x,.001)
            assertTrue(review.report(valid)!!.estimate.balls.isEmpty())
            assertNull(review.progress(valid))
            val reading = BallObservation(point(435.0,1270.0,57.15/2),BallKind.SOLID,.92)
            assertEquals(ViewDecision.ACCEPTED,
                review.offer(valid,valid.camera.info,listOf(reading),zones,1.0))
            assertEquals(1,review.report(valid)!!.evidence.single().views)
            requireNotNull(frame(840))
            assertNull(review.registered())
            assertFalse(valid.valid(now))
        }
        with(RevisitRig(archive)) {
            val visit = visit()
            probe(visit,820,29)
            frame(650)
            val review = requireNotNull(visit.review(probe(visit,-820,29)))
            assertNull(review.registered())
            val next = requireNotNull(review.follow(requireNotNull(frame(-690))))
            assertSame(next,review.registered())
            review.realign()
            assertNull(review.registered())
            assertNull(review.follow(requireNotNull(frame(-610))))
        }
    }

    @Test
    fun corruptedHeldPointsManualLockAndExpiredNearestTargetStopTheResult() {
        RevisitRig(archive).enroll(18)
        with(RevisitRig(archive)) {
            val unknown = visit()
            probe(unknown,-800,36)
            val absent = probe(unknown,800,36)
            assertEquals(RevisitStatus.MODEL_ONLY,absent.result.status)
            assertNull(unknown.review(absent))
            unknown.close()
            val visit = visit()
            probe(visit,-800,18)
            val expired = probe(visit,800,18)
            frame(720)
            assertNull(visit.review(expired))
            val review = review(18)
            val ready = requireNotNull(review.follow(requireNotNull(frame(810))))
            assertNull(review.follow(requireNotNull(frame(800,fail=true))))
            assertFalse(ready.valid(now))
            assertNull(review.follow(requireNotNull(frame(780))))
            val again = requireNotNull(review.follow(requireNotNull(frame(770))))
            active = false
            assertFalse(again.valid(now))
            assertNull(review.report(again))
        }
    }

    @Test
    fun newVersionUndoOrForgetPermanentlyRetireOldCatalogAndProjectedFrame() {
        val a = RevisitRig(archive).enroll(22)
        val opened = archive.catalog()
        with(RevisitRig(TableArchive(folder))) {
            val review = review(22)
            val active = requireNotNull(review.follow(requireNotNull(frame(780))))
            val update = archive.revise(a.head,"另一名字",a.current.shape)
            assertEquals(a.current.landmarks!!.cells,update.current.landmarks!!.cells)
            val back = archive.undo(update.head)
            assertFalse(opened.current())
            assertFalse(active.valid(now))
            assertNull(review.follow(requireNotNull(frame(-780))))
            val changed = archive.revise(back.head,"换库",TableShape.template(TableProfiles.HUACAI.table))
            assertNull(changed.current.landmarks)
            val restored = archive.undo(changed.head)
            val next = RevisitRig(archive)
            val fresh = next.review(22)
            val frame = requireNotNull(fresh.follow(requireNotNull(next.frame(750))))
            assertTrue(archive.forget(restored.head))
            assertFalse(frame.valid(next.now))
            assertNull(fresh.report(frame))
            assertTrue(archive.catalog().entries.isEmpty())
        }
    }

    @Test
    fun scanScopePausesRealignsAndRejectsManualOverridesAndOldRoundResults() {
        val saved = RevisitRig(archive).enroll(16)
        val scan = ScanState()
        with(RevisitRig(archive)) {
            val visit = requireNotNull(begin(scan))
            probe(visit,-750,16)
            val choice = probe(visit,780,16)
            val current = requireNotNull(visit.review(choice))
            val first = requireNotNull(current.follow(requireNotNull(frame(780))))
            val ball = BallObservation(point(630.0,722.0,57.15/2),BallKind.CUE,1.0)
            assertEquals(ViewDecision.ACCEPTED,current.offer(first,first.camera.info,listOf(ball),zones,1.0))
            current.realign()
            assertFalse(first.valid(now))
            assertNull(current.follow(requireNotNull(frame(780))))
            val newPose = requireNotNull(current.follow(requireNotNull(frame(785))))
            assertEquals(1,current.report(newPose)!!.evidence.size)
            scan.pause()
            assertFalse(newPose.valid(now))
            assertNull(current.report(newPose))
            val next = requireNotNull(begin(scan))
            probe(next,750,16)
            val late = probe(next,-750,16)
            scan.useReference(saved)
            assertNull(next.review(late))
            assertNull(begin(scan))
            scan.setProfile(TableProfiles.HUACAI)
            assertNull(begin(scan))
            scan.setProfile(null)
            val final = requireNotNull(begin(scan))
            probe(final,-750,16)
            val pending = probe(final,750,16)
            scan.nextRound()
            assertNull(final.review(pending))
        }
    }

    @Test
    fun landmarksContainNoPhotoAndDuplicateOrUnknownCellsFailClosed() {
        val a = RevisitRig(archive).enroll(12)
        val json = a.current.toJson(a.head.id)
        val mark = json.getJSONObject("marks")
        assertEquals(setOf("v","sectors","setback","height","cells"),mark.keys().asSequence().toSet())
        val cells = mark.getJSONArray("cells")
        assertEquals(18,cells.length())
        val unsupported = JSONObject(json.toString())
        unsupported.getJSONObject("marks").put("v",2)
        assertTrue(runCatching { unsupported.readVersion(a.head.id,a.head.version) }.isFailure)
        cells.put(1,cells.get(0))
        assertTrue(runCatching { json.readVersion(a.head.id,a.head.version) }.isFailure)
        assertTrue(runCatching { archive.create("无尺度",TableShape.template(TableProfiles.STUDY.table),
            a.current.landmarks) }.isFailure)
    }
}
