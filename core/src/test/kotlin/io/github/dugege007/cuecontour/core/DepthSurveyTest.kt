package io.github.dugege007.cuecontour.core

import kotlin.test.*

class DepthSurveyTest {
    private val gate = NearestTable(3, 150_000_000, 50.0)
    private val survey = DepthSurvey(gate)
    private var time = 0L
    private val width = 600
    private val height = 420
    private data class Raw(val rgb: TablePhoto, val depth: DepthImage)

    /** 两张水平九尺桌的正射深度传感器样本。色图和深度是仅有的检测输入。 */
    private fun render(
        cameraX: Double = 1000.0, leftEnd: Int = 40, rightStart: Int = 250,
        lostLeft: Boolean = false, liftedRight: Boolean = false, blue: Boolean = false,
    ): Raw {
        time += 33_333_333
        val info = FrameInfo(time, width, height)
        val rgb = IntArray(width * height) { 0xff444444.toInt() }
        val samples = arrayOfNulls<DepthSample>(width * height)
        for (y in 80 until 334) for (x in 0 until width) {
            val first = x in leftEnd - 126 until leftEnd
            if (!first && x !in rightStart until rightStart + 126) continue
            val i = y * width + x
            rgb[i] = if (first && blue) 0xff2059a2.toInt() else 0xff177b56.toInt()
            if (first && lostLeft) continue
            val down = when {
                x in 14..17 && y in 105..115 -> 500.0
                x in 20..24 && y in 135..140 -> 748.0
                !first && liftedRight -> 300.0
                else -> 800.0 + ((x * 7 + y) % 3 - 1)
            }
            samples[i] = DepthSample((x + .5) * 10 - cameraX, (y + .5) * 10 - 2050, down)
        }
        return Raw(TablePhoto(info, rgb), DepthImage(info, "metric", 6.0) { x, y -> samples[y * width + x] })
    }

    private fun observe(raw: Raw) = survey.observe(raw.rgb, raw.depth, time)

    @Test
    fun rawClippedEdgeWinsWithoutFeedingTruthBoxesOrIdentities() {
        for (blue in listOf(true, false)) {
            gate.pause()
            repeat(2) { assertIs<TableDecision.Paused>(observe(render(blue = blue))) }
            val raw = render(blue = blue)
            val selected = assertIs<TableDecision.Selected>(observe(raw))
            val isolated = assertNotNull(gate.isolate(selected, time, raw.rgb))
            assertEquals(raw.rgb.pixel(22, 137), isolated.pixel(22, 137))
            assertTrue(isolated.visible(25, 200))
            assertFalse(isolated.visible(15, 110))
            assertFalse(isolated.visible(280, 202))
            assertEquals(0, isolated.pixel(280, 202))
        }
    }

    @Test
    fun sameNumberFromAnotherProviderCannotKeepTheOldEpoch() {
        repeat(2) { observe(render()) }
        val before = assertIs<TableDecision.Selected>(observe(render()))
        val replacement = DepthSurvey(gate)
        fun fromNew(): TableDecision {
            val raw = render()
            return replacement.observe(raw.rgb, raw.depth, time)
        }
        assertIs<TableDecision.Paused>(fromNew())
        assertFalse(gate.accepts(before, time))
        assertIs<TableDecision.Paused>(fromNew())
        val after = assertIs<TableDecision.Selected>(fromNew())
        assertEquals(before.track,after.track)
        assertTrue(after.epoch > before.epoch)
        assertEquals(Acquisition.CHANGED,after.acquisition)
    }

    @Test
    fun missingPixelsInTheSourceCannotBecomeValidInTheDepthTicket() {
        repeat(2) { observe(render()) }
        val raw = render()
        val info = raw.rgb.info
        val visible = TableMask.polygon(info, listOf(ImagePoint(.0,.0),ImagePoint(600.0,.0),
            ImagePoint(600.0,420.0),ImagePoint(.0,420.0))).retaining { x,y -> x !in 23..28 || y !in 135..140 }
        val first = assertIs<TableDecision.Selected>(survey.observe(raw.rgb.masked(visible),raw.depth,time))
        assertTrue(first.mask.contains(25,128))
        assertFalse(first.mask.contains(25,138))
    }

    @Test
    fun missingDataAndOverlappingBoundsAreNotVotesForTheBetterExposedTable() {
        repeat(3) { observe(render()) }
        repeat(4) { assertIs<TableDecision.Paused>(observe(render(lostLeft = true))) }
        repeat(4) { assertIs<TableDecision.Paused>(observe(render(cameraX = 1450.0))) }
        val none = render()
        assertEquals(TableDecision.Paused(PauseReason.SCALE), survey.observe(none.rgb, null, time))
        assertEquals(TableDecision.Paused(PauseReason.STALE), survey.observe(render().rgb, none.depth, time))
    }

    @Test
    fun measuredChangeAndTieAreEvaluatedFromBothFullSurfaces() {
        fun pair(x: Double, up: Boolean = false) = observe(render(x, 180, 340, liftedRight = up))
        repeat(2) { assertIs<TableDecision.Paused>(pair(1800.0)) }
        val first = assertIs<TableDecision.Selected>(pair(1800.0))
        assertTrue(first.mask.contains(95, 200))
        assertEquals(TableDecision.Paused(PauseReason.AMBIGUOUS), pair(2600.0))
        assertFalse(gate.accepts(first, time))
        repeat(2) { assertIs<TableDecision.Paused>(pair(3400.0)) }
        val other = assertIs<TableDecision.Selected>(pair(3400.0))
        assertTrue(other.mask.contains(410, 200))
        assertFalse(other.mask.contains(95, 200))
        assertEquals(Acquisition.CHANGED, other.acquisition)
        // 水平距离相同，第二张桌的台面更高，空间上更近。
        assertTrue(assertIs<TableDecision.Selected>(pair(2600.0, true)).mask.contains(410, 200))
    }
}
