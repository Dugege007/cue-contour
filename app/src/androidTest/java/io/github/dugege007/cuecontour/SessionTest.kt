package io.github.dugege007.cuecontour

import androidx.compose.runtime.saveable.SaverScope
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
