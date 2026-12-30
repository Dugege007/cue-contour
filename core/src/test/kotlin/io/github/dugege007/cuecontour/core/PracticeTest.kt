package io.github.dugege007.cuecontour.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PracticeTest {
    private val table = Practice.table
    private val original = Practice.generate(17).getOrThrow().balls
    private val draft = LayoutDraft(table, original)

    @Test
    fun bothSeedsMatchIndependentNumbersIncludingIdentifiers() {
        val rows = requireNotNull(javaClass.getResource("/practice-v1.csv")).readText()
            .lineSequence().filterNot { it.isBlank() || it.startsWith('#') }.drop(1)
            .map { it.split(',') }.groupBy { it[0].toInt() }
        assertEquals(setOf(17, 6412), rows.keys)
        rows.forEach { (seed, records) ->
            val expected = records.map { (_, id, kind, x, y) ->
                Ball(id, BallKind.valueOf(kind), TablePoint(x.toDouble(), y.toDouble()))
            }
            repeat(2) {
                assertEquals(expected, Practice.generate(seed, table, 2, 2).getOrThrow().balls)
            }
        }
    }

    @Test
    fun fullTablesArePhysicallySeparatedAndFailuresAreBounded() {
        repeat(500) { seed ->
            val balls = Practice.generate(seed, table, 7, 7).getOrThrow().balls
            assertEquals(16, balls.size)
            assertEquals(1, balls.count { it.kind == BallKind.CUE })
            for ((i, b) in balls.withIndex()) {
                assertTrue(b.center.xMm in 57.1..1202.9 && b.center.yMm in 57.1..2482.9)
                assertTrue(balls.take(i).all { it.center.distanceTo(b.center) >= 57.15 })
            }
        }
        val tiny = TableSpec(121.0, 121.0, 57.15, table.pockets)
        assertTrue(Practice.generate(10, tiny).isFailure)
        assertTrue(Practice.generate(17, stripes = 8).isFailure)
        assertNull(draft.issue)
    }

    @Test
    fun rejectsInvalidDraftsWithoutChangingSnapshot() {
        val cue = original.first().center
        val invalid = listOf(
            draft.edit("1", cue), draft.remove("cue"), draft.edit("2", kind = BallKind.CUE),
            draft.edit("1", kind = BallKind.EIGHT), draft.edit("3", kind = BallKind.UNKNOWN),
            draft.edit("cue", TablePoint(33.0, 1270.0)), draft.edit("cue", TablePoint(29.0, 29.0)),
            draft.edit("cue", TablePoint(28.574, 660.0)),
            LayoutDraft(table, original + original.first()),
        )
        invalid.forEach {
            assertNotNull(it.issue)
            assertFailsWith<IllegalArgumentException> { it.confirm() }
        }
        assertEquals(original, draft.confirm().balls)
        assertNull(draft.edit("cue", TablePoint(28.575, 660.0)).issue)
    }

    @Test
    fun undoRestoresExactIdsAndCorrectedPosition() {
        val point = TablePoint(240.0, 350.0)
        val edited = draft.edit("1", point, BallKind.STRIPE)
        val validated = edited.confirm().balls.first { it.id == "1" }
        assertEquals(point, validated.center)
        assertEquals(BallKind.STRIPE, validated.kind)
        val overlap = edited.add(point, BallKind.SOLID)
        assertNotNull(overlap.issue)
        assertEquals(edited.balls, overlap.undo().balls)
        assertEquals(draft.balls, overlap.undo().undo().balls)
        assertEquals(original, draft.undo().balls)
    }
}
