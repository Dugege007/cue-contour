package io.github.dugege007.cuecontour

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import io.github.dugege007.cuecontour.core.*
import io.github.dugege007.cuecontour.ui.*
import org.junit.Assert.*
import org.junit.Test

class CastScriptTest {
    private fun solid(id: String, y: Double) = Ball(id, BallKind.SOLID, TablePoint(400.0, y))
    private val balls = listOf(
        Ball("white", BallKind.CUE, TablePoint(850.0, 1600.0)),
        solid("a", 300.0), solid("b", 600.0), solid("c", 900.0),
        Ball("dark", BallKind.EIGHT, TablePoint(650.0, 1080.0)),
        Ball("x", BallKind.STRIPE, TablePoint(840.0, 600.0)),
        Ball("y", BallKind.STRIPE, TablePoint(40.0, 1500.0)),
    )

    private fun CastScript.at(
        now: Long, mode: CastMode = CastMode.FUN, chat: Boolean = true,
        visible: Set<String> = roles.keys, room: Boolean = true,
    ): CastLine? {
        var speech: CastLine? = null
        advance(now, mode, chat, visible) {
            assertNull(speech)
            if (room) speech = it
            room
        }
        return speech
    }

    @Test
    fun fullCastIsUniqueAndDoesNotGuessNumbersOrDuplicateIdentities() {
        for (seed in listOf(178, 422205)) {
            val full = Practice.generate(seed, solids = 7, stripes = 7).getOrThrow().balls
            val cast = assignCast(full)
            assertEquals((0..15).toSet(), cast.values.toSet())
            assertEquals(cast, assignCast(full.reversed()))
        }
        val odd = balls + balls[1].copy(id = "unconfirmed", kind = BallKind.UNKNOWN) +
            balls[2].copy(id = "dark")
        assertFalse("dark" in assignCast(odd))
        assertFalse("unconfirmed" in assignCast(odd))
        assertEquals(1, assignCast(listOf(solid("14", 500.0)))["14"])
        assertTrue(assignCast((1..8).map { solid("id$it", it * 80.0) }).isEmpty())
    }

    @Test
    fun stableTargetIsTheOnlyActorAndARecalculationDoesNotRestartDialogue() {
        val cast = CastScript(balls, Practice.table)
        cast.select(1, 0, "a", 0)
        assertNull(cast.at(350))
        cast.select(null, -1, null, 400)
        cast.select(2, 0, "b", 410)
        assertNull(cast.at(610))
        cast.select(3, 0, "a", 620)
        assertNull(cast.at(970))
        assertNull(cast.previous)
        cast.select(3, 1, "a", 980)
        assertNull(cast.at(1330))
        cast.select(4, 0, "b", 2000)
        cast.select(5, 0, "c", 2200)
        assertNull(cast.at(2549))
        assertEquals(CastLine("a", "换班！"), cast.at(2550))
        assertEquals("a", cast.previous)
        cast.select(5, 0, "c", 2850)
        assertEquals(CastLine("a", "换班！"), cast.at(3749))
        assertNull(cast.at(3750))
        assertNull(cast.at(3949))
        assertEquals(CastLine("c", "我？"), cast.at(3950))
        assertNull(cast.at(5150))
        for (now in 5200L..17199L step 100) assertNull(cast.at(now))
        assertEquals(CastLine("c", "还打吗？"), cast.at(17200))
        assertEquals(CastLine("b", "吃早饭了？"), cast.at(18600))
        assertNull(cast.at(33000))
    }

    @Test
    fun reopeningSameRequestDoesNotReplayTheFirstLine() {
        val cast = CastScript(balls, Practice.table)
        cast.select(1, 0, "c", 0)
        assertEquals(CastLine("white", "准备好没？"), cast.at(350))
        cast.interrupt()
        cast.select(1, 0, "c", 400)
        assertNull(cast.at(750))
        assertNull(cast.at(1750))
    }

    @Test
    fun incompleteAndCancelledConversationsNeverResumeAtReply() {
        repeat(7) { failure ->
            val cast = CastScript(balls, Practice.table)
            cast.select(1, 0, "c", 0)
            val first = cast.at(350, room = failure != 0)
            if (failure == 0) assertNull(first) else assertEquals(CastLine("white", "准备好没？"), first)
            when (failure) {
                1 -> cast.interrupt()
                2 -> cast.select(1, 1, "c", 400)
                3 -> cast.select(null, 0, null, 400)
                4 -> assertNull(cast.at(460, visible = cast.roles.keys - "white"))
                5 -> assertNull(cast.at(460, chat = false))
                6 -> assertNull(cast.at(460, mode = CastMode.OFF))
            }
            assertNull(cast.at(1750))
        }
    }

    @Test
    fun eventsPrioritizeConfirmedGeometryAndHonorBothCooldowns() {
        val touch = balls + solid("d", 960.0)
        val cast = CastScript(touch, Practice.table)
        cast.select(1, 0, "c", 0)
        assertEquals(CastLine("c", "说好一起走"), cast.at(350))
        assertEquals(CastLine("d", "精神上。"), cast.at(1750))
        cast.select(2, 0, "y", 12000)
        assertEquals(CastLine("y", "我有靠山。"), cast.at(12350))
        cast.select(3, 1, "dark", 24000)
        assertEquals(CastLine("dark", "都别慌。"), cast.at(24350))
        for (mode in listOf(CastMode.FUN, CastMode.PARTY)) {
            val other = CastScript(balls, Practice.table)
            other.select(1, 0, "c", 0)
            assertNotNull(other.at(350, mode))
            other.select(2, 0, "x", mode.restMs - 1)
            assertNull(other.at(mode.restMs + 349, mode))
            assertNull(other.at(mode.restMs + 350, mode))
            other.select(3, 0, "a", mode.restMs + 400)
            assertEquals(CastLine("x", "换班！"), other.at(mode.restMs + 750, mode))
        }
    }

    @Test
    fun tailAndPanelAvoidPathsAndDoNotCrossOtherActors() {
        val center = Offset(200f, 240f)
        val clip = Rect(0f, 0f, 400f, 480f)
        fun fit(others: List<Rect>, routes: List<ReservedLine>) =
            placeSpeech(center, 15f, Size(160f, 52f), clip, others, routes, 12f)
        assertTrue(fit(emptyList(), emptyList())!!.panel.bottom < center.y)
        val vertical = ReservedLine(Offset(200f, 0f), Offset(200f, 480f), 12f)
        val horizontal = ReservedLine(Offset(0f, 240f), Offset(400f, 240f), 12f)
        assertTrue(fit(emptyList(), listOf(vertical))!!.panel.right < center.x)
        assertNull(fit(emptyList(), listOf(vertical, horizontal)))
        assertNull(fit(listOf(Rect(Offset(200f, 205f), 18f)), listOf(horizontal,
            ReservedLine(Offset(200f, 245f), Offset(200f, 480f), 12f))))
    }
}
