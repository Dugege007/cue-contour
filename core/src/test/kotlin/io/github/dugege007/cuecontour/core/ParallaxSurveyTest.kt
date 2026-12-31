package io.github.dugege007.cuecontour.core

import kotlin.test.*

class ParallaxSurveyTest {
    private val lost = mutableListOf<TableDecision.Selected>()
    private val gate = NearestTable(3, 150_000_000, 50.0) { lost += it }
    private val survey = ParallaxSurvey(gate)
    private var time = 0L

    private fun frame() = (time + 33_333_333).also { time = it }
    private fun offer(input: ParallaxScene.Input) = survey.observe(input.rgb,input.motion,input.clear,time)

    private fun sweep(three: Boolean = false, offset: Double = 825.0): TableDecision.Selected {
        val desks = listOf(ParallaxScene.a, ParallaxScene.b, ParallaxScene.c).take(if (three) 3 else 2)
        for ((i, x) in ParallaxScene.path.withIndex()) {
            val input = ParallaxScene.render(frame(), x, 1900 + i * 5.0, desks, .006 * i, offset = offset)
            val decision = offer(input)
            if (i < 4) {
                assertIs<TableDecision.Paused>(decision)
                continue
            }
            val ticket = assertIs<TableDecision.Selected>(decision, "frame $i, $decision")
            val band = assertNotNull(survey.distance(ticket,time))
            assertTrue(input.nearestMm in band.lowMm..band.highMm, "$band, ${input.nearestMm}")
            assertTrue(ticket.mask.contains(input.nearPixel))
            assertFalse(ticket.mask.contains(input.farPixel))
            val isolated = assertNotNull(gate.isolate(ticket,time,input.rgb))
            for (y in 0 until input.rgb.info.heightPx) for (u in 0 until input.rgb.info.widthPx) {
                if (isolated.visible(u,y)) assertEquals(ParallaxScene.a.color,isolated.pixel(u,y))
            }
            return ticket
        }
        error("未产生选择")
    }

    @Test
    fun rawMetricMotionFindsNearSurfaceRegardlessOfTheVerticalOrigin() {
        sweep()
        survey.reset()
        sweep(three = true, offset = 6300.0)
    }

    @Test
    fun rotationRepeatedPositionsContradictoryMotionAndSingleViewsNeverSuffice() {
        repeat(6) { i ->
            assertIs<TableDecision.Paused>(offer(ParallaxScene.render(frame(), .0, yaw = .01 * i)))
        }
        survey.reset()
        repeat(6) { i ->
            assertIs<TableDecision.Paused>(offer(ParallaxScene.render(frame(), if (i%2==0) -350.0 else 150.0)))
        }
        survey.reset()
        for (x in ParallaxScene.path) {
            assertIs<TableDecision.Paused>(offer(ParallaxScene.render(frame(), x, reportedX = -x)))
        }
    }

    @Test
    fun unmeasurableCornerOrInconsistentMetadataRevokesFirstAndNeverRestoresOldResults() {
        val first = sweep()
        val cut = ParallaxScene.render(frame(), 780.0)
        assertTrue(ClothAssist.regions(cut.rgb).any { it.clipped })
        assertEquals(TableDecision.Paused(PauseReason.UNRELIABLE), offer(cut))
        assertNull(survey.distance(first,time))
        assertSame(first,lost.single())
        val restored = sweep()
        assertNotEquals(first.epoch,restored.epoch)
        val other = ParallaxScene.render(frame(), 155.0, scale = "new-map")
        assertIs<TableDecision.Paused>(offer(other))
        assertFalse(gate.accepts(restored,time))
        val input = ParallaxScene.render(frame(), 110.0)
        assertEquals(TableDecision.Paused(PauseReason.STALE),survey.observe(input.rgb,other.motion,input.clear,time))
        val missing = ParallaxScene.render(frame(), .0)
        assertEquals(TableDecision.Paused(PauseReason.SCALE),survey.observe(missing.rgb,null,missing.clear,time))
        val hidden = ParallaxScene.render(frame(), .0)
        assertEquals(TableDecision.Paused(PauseReason.OCCLUDED),survey.observe(hidden.rgb,hidden.motion,null,time))
    }

    @Test
    fun aLongGapCannotTurnStationaryFramesIntoAFreshSweep() {
        val previous = sweep()
        time += 200_000_000L
        repeat(4) {
            val input = ParallaxScene.render(frame(), 215.0, 1920.0, yaw = .024)
            assertIs<TableDecision.Paused>(offer(input))
            assertFalse(gate.accepts(previous, time))
        }
    }

    @Test
    fun staleViewAndUnboundedReadingsCannotBeReusedAsMotionWitnesses() {
        val old = sweep()
        val expired = ParallaxScene.render(frame(), 155.0)
        time += 150_000_001L
        assertEquals(TableDecision.Paused(PauseReason.STALE),offer(expired))
        assertNull(survey.distance(old,time))
        assertIs<TableDecision.Paused>(offer(ParallaxScene.render(frame(),125.0)))
        for (x in ParallaxScene.path) {
            val noisy = ParallaxScene.render(frame(), x)
            val pose = noisy.motion.copy(positionErrorMm = 50.0)
            assertEquals(TableDecision.Paused(PauseReason.UNRELIABLE),survey.observe(noisy.rgb,pose,noisy.clear,time))
        }
        val frame = ParallaxScene.render(frame(),.0)
        assertFailsWith<IllegalArgumentException> { frame.motion.copy(bearingErrorRad = Double.NaN) }
        assertFailsWith<IllegalArgumentException> { frame.motion.copy(scale = " ") }
    }

    @Test
    fun equalityAndOcclusionWithdrawActiveMaskWithoutChoosingTheClearerTable() {
        val ticket = sweep()
        val blocked = ParallaxScene.render(frame(), 180.0, 1920.0, yaw = .022)
        val clipped = blocked.clear.retaining { x,_ -> x >= 540 }
        assertEquals(TableDecision.Paused(PauseReason.OCCLUDED),survey.observe(blocked.rgb,blocked.motion,clipped,time))
        assertFalse(gate.accepts(ticket,time))
        survey.reset()
        val pair = listOf(ParallaxScene.a.copy(x = -1530.0, y = 750.0),
            ParallaxScene.b.copy(x = 270.0, y = 750.0))
        for ((index,x) in listOf(-380.0,-235.0,-80.0,125.0,.0).withIndex()) {
            val result = offer(ParallaxScene.render(frame(), x, desks = pair))
            if (index == 4) assertEquals(TableDecision.Paused(PauseReason.AMBIGUOUS),result)
            else assertIs<TableDecision.Paused>(result)
        }
    }
}
