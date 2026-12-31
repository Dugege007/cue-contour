package io.github.dugege007.cuecontour

import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dugege007.cuecontour.core.*
import io.github.dugege007.cuecontour.ui.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SessionTest {
    @Test
    fun bothSeedsRetainEditsAndUndoAcrossSerialization() {
        for (seed in listOf(17, 6412)) {
            val session = TrainingSession.random(seed).getOrThrow()
            val draft = session.draft.edit("1", kind = BallKind.STRIPE)
            val encoded = with(TrainingSession.saver) { SaverScope { true }.save(session.withEdit(draft)) }
            val actual = requireNotNull(TrainingSession.saver.restore(requireNotNull(encoded)))
            assertFalse(actual.confirmed)
            assertEquals(seed, actual.seed)
            assertEquals(draft.confirm().balls, actual.draft.confirm().balls)
            assertEquals(session.draft.balls, actual.draft.undo().balls)
        }
    }

    @Test
    fun trainingExamplesAreRecomputedOnEachSupportedTable() {
        for (profile in listOf(TableProfiles.STUDY, TableProfiles.HUACAI)) {
            for (example in Drill.entries) {
                val session = TrainingSession.random(example.seed, profile.table, 3).getOrThrow()
                val layout = session.draft.confirm()
                assertEquals(8, layout.balls.size)
                val first = DirectPlanner.analyze(layout, BallGroup.SOLID)
                val statuses = first.reports.filter { it.id in listOf("1", "2", "3") }.map { it.status }
                when (example) {
                    Drill.BANK, Drill.SCRATCH -> {
                        val plan = first.plans.first()
                        val aim = requireNotNull(CueAim.solve(
                            layout.balls.single { it.kind == BallKind.CUE }.center,
                            layout.balls.single { it.id == plan.targetBallId }.center,
                            plan.dropPoint, layout.table.ballDiameterMm,
                        ))
                        val trace = requireNotNull(aim.travel(layout, CueMotion.STUN))
                        if (example == Drill.BANK) {
                            assertEquals("定杆 90° · 碰库", trace.caption)
                            assertEquals(2, trace.legs.size)
                            assertEquals(trace.budgetMm, trace.legs.sumOf { it.lengthMm }, 1e-6)
                            assertNull(trace.scratch)
                        } else {
                            assertEquals("定杆 90° · 自落风险", trace.caption)
                            assertEquals(PocketId.MIDDLE_RIGHT, trace.scratch)
                            assertEquals(TravelEnd.POCKET, trace.end)
                            assertNull(requireNotNull(aim.travel(layout, CueMotion.ROLL)).scratch)
                        }
                    }
                    Drill.STRAIGHT -> assertTrue(first.plans.first().cutAngleDeg < 1.0)
                    Drill.HALF -> with(first.plans.first()) {
                        assertEquals(30.0, cutAngleDeg, .2)
                        assertEquals(.5, thickness, .003)
                        assertEquals(CutDirection.RIGHT, direction)
                        assertEquals(PocketId.TOP_RIGHT, pocketId)
                    }
                    Drill.THIN -> assertTrue(first.plans.first().thickness in 0.08..0.12)
                    Drill.OBSTACLE -> assertEquals(
                        listOf(BallStatus.CONTACT_ONLY, BallStatus.UNREACHABLE, BallStatus.DIRECT), statuses,
                    )
                    Drill.CONTACT -> {
                        assertTrue(first.plans.isEmpty())
                        assertTrue(statuses.all { it == BallStatus.CONTACT_ONLY })
                    }
                    Drill.BLOCKED -> {
                        assertTrue(first.plans.isEmpty())
                        assertTrue(statuses.all { it == BallStatus.UNREACHABLE })
                    }
                }
                assertTrue(DirectPlanner.analyze(layout, BallGroup.STRIPE).plans.isNotEmpty())
            }
        }
    }

    @Test
    fun followingProblemsAtHighZoomRevealsEvenFarCushionsWithoutLosingScale() {
        val t = Practice.table
        for (wide in listOf(true, false)) {
            val size = if (wide) Size(1400f, 650f) else Size(700f, 1500f)
            var map = TableMap(t, size, wide, 4f, Offset(50f, -42f))
            for (point in listOf(
                TablePoint(30.0, 140.0), TablePoint(1230.0, 2350.0), TablePoint(630.0, 1270.0),
            )) {
                val next = TableMap(t, size, wide, 4f, map.focusPan(point))
                assertEquals(map.scale, next.scale)
                val p = next.at(point)
                assertTrue(p.x in next.radius..(size.width - next.radius))
                assertTrue(p.y in next.radius..(size.height - next.radius))
                assertTrue(next.toTable(p).distanceTo(point) < .01)
                map = next
            }
        }
    }

    @Test
    fun rotatedOrZoomedViewHasTheSameHitCoordinates() {
        for (wide in listOf(false, true)) {
            val view = TableMap(Practice.table, Size(700f, 1340f), wide, 3f)
            for (ball in Practice.generate(17).getOrThrow().balls) {
                val point = view.toTable(view.at(ball.center))
                assertTrue(point.distanceTo(ball.center) < 0.001)
            }
        }
    }
}
