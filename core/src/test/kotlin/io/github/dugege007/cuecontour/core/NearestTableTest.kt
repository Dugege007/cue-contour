package io.github.dugege007.cuecontour.core

import kotlin.test.*

class NearestTableTest {
    private val lost = mutableListOf<Long>()
    private val picker = NearestTable(3, 150, 50.0) { lost += it.epoch }
    private fun info(t: Long) = FrameInfo(t, 80, 60)
    private val a = DistanceBand(980.0, 1070.0)
    private val b = DistanceBand(1650.0, 1750.0)
    private val tie = DistanceBand(1050.0, 1140.0)
    private fun mask(frame: FrameInfo, left: Double, right: Double) = TableMask.polygon(frame, listOf(
        ImagePoint(left, 1.0), ImagePoint(right, 1.0), ImagePoint(right, 59.0), ImagePoint(left + 3, 59.0),
    ))
    private fun sightings(t: Long, near: DistanceBand? = a, far: DistanceBand? = b) = listOf(
        TableSight(11, "m1", near, true, mask(info(t), 0.0, 15.0)),
        TableSight(22, "m1", far, true, mask(info(t), 12.0, 78.0)),
        TableSight(33, "m1", DistanceBand(1800.0, 2000.0), true, mask(info(t), 8.0, 50.0)),
    )
    private fun scan(t: Long, tables: List<TableSight> = sightings(t)) = picker.observe(info(t), tables, t)
    private fun lock(t: Long = 1): TableDecision.Selected {
        for (n in t..t + 1) assertIs<TableDecision.Paused>(scan(n))
        return assertIs<TableDecision.Selected>(scan(t + 2))
    }

    @Test
    fun distanceUsesFiniteEdgesCornersAndHeight() {
        fun range(x: Double, y: Double, h: Double = 800.0) =
            DistanceBand.fromCamera(1260.0, 2540.0, TablePoint(x, y), h, 0.0)
        assertEquals(DistanceBand(1000.0, 1000.0), range(-600.0, 0.0))
        assertEquals(DistanceBand(1700.0, 1700.0), range(500.0, 4040.0))
        assertEquals(800.0, range(1259.0, 120.0, -800.0).lowMm)
        assertEquals(500.0, range(1560.0, -400.0, 0.0).highMm)
        assertFailsWith<IllegalArgumentException> { range(.0, .0, Double.NaN) }
        assertFailsWith<IllegalArgumentException> { DistanceBand(.0, Double.POSITIVE_INFINITY) }
        assertFailsWith<IllegalArgumentException> { DistanceBand(5.0, 4.0) }
    }

    @Test
    fun narrowNearestWinsAndAllConsumersSeeOnlyItsVisiblePixels() {
        val selected = lock()
        assertEquals(11, selected.track)
        assertEquals(Acquisition.FIRST, selected.acquisition)
        val pixels = IntArray(80 * 60) { i -> if (i % 80 in 3..7) 123 else 456 }
        val image = TablePhoto(info(3), pixels)
        val masked = assertNotNull(picker.isolate(selected, 3, image))
        assertFalse(selected.mask.contains(1, 58)) // 包围框内、台面外
        assertFalse(selected.mask.contains(13, 3)) // 三桌重叠
        assertFalse(selected.mask.contains(9, 3))  // 与第三桌交叠
        assertTrue(selected.mask.contains(6, 3))
        assertEquals(123, masked.pixel(6, 3))
        assertEquals(0, masked.pixel(13, 3))
        assertEquals(0, masked.masked(mask(info(3), 0.0, 80.0)).pixel(65, 8))
        assertNull(picker.isolate(selected, 3, TablePhoto(info(4), pixels)))
        val later = assertIs<TableDecision.Selected>(scan(4, sightings(4).reversed()))
        assertEquals(selected.epoch, later.epoch)
        assertFalse(picker.accepts(selected, 4))
        assertFalse(picker.accepts(selected, 3))
        assertTrue(picker.accepts(later, 4))
        assertTrue(lost.isEmpty())
    }

    @Test
    fun holesInTheAdjacentDepthMapDoNotRevealOverlappingPixels() {
        var ticket: TableDecision? = null
        for (i in 1L..3L) {
            val tracks = sightings(i)
            ticket = scan(i, listOf(tracks.first(), tracks[1].copy(visible = mask(info(i), 45.0, 65.0))))
        }
        val selected = assertIs<TableDecision.Selected>(ticket)
        assertFalse(selected.mask.contains(13, 4))
        assertTrue(selected.mask.contains(8, 4))
    }

    @Test
    fun firstTieRevokesAllCallbacksEvenIfTheSameTableReturns() {
        val old = lock()
        assertEquals(TableDecision.Paused(PauseReason.AMBIGUOUS), scan(4, sightings(4, a, tie)))
        assertEquals(listOf(old.epoch), lost)
        val back = lock(5)
        assertEquals(Acquisition.RECOVERED, back.acquisition)
        assertTrue(back.epoch > old.epoch)
        val calls = mutableListOf<String>()
        fun dispatch(ticket: TableDecision.Selected, now: Long) {
            for (stage in listOf("检测", "匹配", "缓存", "写档", "优化", "显示", "完成")) {
                if (picker.accepts(ticket, now)) calls += stage
            }
        }
        dispatch(old, 7)
        assertTrue(calls.isEmpty())
        dispatch(back, 7)
        assertEquals(7, calls.size)
        assertFalse(picker.accepts(back, 158))
        assertEquals(listOf(old.epoch, back.epoch), lost)
    }

    @Test
    fun switchingRequiresConsecutiveSamplesAndDoesNotLetTheOldTicketSurviveJitter() {
        val old = lock()
        for (n in 4L..13L) {
            assertIs<TableDecision.Paused>(scan(n, if (n % 2 == 0L) sightings(n, b, a) else sightings(n)))
            assertFalse(picker.accepts(old, n))
        }
        for (n in 14L..15L) assertIs<TableDecision.Paused>(scan(n, sightings(n, b, a)))
        val changed = assertIs<TableDecision.Selected>(scan(16, sightings(16, b, a)))
        assertEquals(Acquisition.CHANGED, changed.acquisition)
        assertEquals(22, changed.track)
        assertEquals(listOf(old.epoch), lost)
        assertIs<TableDecision.Paused>(scan(17, emptyList()))
        assertEquals(2, lost.size)
    }

    @Test
    fun scaleChangeWithAReusedNumberIndicatesChangeNotRecovery() {
        val old = lock()
        fun moved(t: Long) = scan(t,sightings(t).map { it.copy(scale = "relocated") })
        assertIs<TableDecision.Paused>(moved(4))
        assertFalse(picker.accepts(old,4))
        assertIs<TableDecision.Paused>(moved(5))
        assertEquals(Acquisition.CHANGED,assertIs<TableDecision.Selected>(moved(6)).acquisition)
    }

    @Test
    fun missingScaleStaleFramesAndUnresolvedFragmentsCannotBeDiscarded() {
        fun rejected(at: Long, tables: List<TableSight>, reason: PauseReason) {
            assertEquals(TableDecision.Paused(reason), scan(at, tables))
        }
        rejected(1, sightings(1, null), PauseReason.UNRELIABLE)
        rejected(2, sightings(2).map { it.copy(scale = it.track.toString()) }, PauseReason.SCALE)
        rejected(3, sightings(3, a, a), PauseReason.AMBIGUOUS)
        rejected(4, sightings(4, a, DistanceBand(1120.0, 1500.0)), PauseReason.AMBIGUOUS)
        rejected(5, listOf(sightings(5).first().copy(reliable = false)), PauseReason.UNRELIABLE)
        rejected(6, sightings(5), PauseReason.UNRELIABLE)
        rejected(7, sightings(7).map { it.copy(region = mask(info(7), 0.0, 80.0)) }, PauseReason.OCCLUDED)
        val ticket = lock(8)
        rejected(10, sightings(10), PauseReason.STALE)
        assertFalse(picker.accepts(ticket, 10))
        assertIs<TableDecision.Paused>(picker.observe(info(11), sightings(11), 200))
        for (n in listOf(201L, 202L, 500L, 501L)) assertIs<TableDecision.Paused>(scan(n, sightings(n).take(1)))
        assertIs<TableDecision.Selected>(scan(502, sightings(502).take(1)))
        assertFalse(NearestTable(3, 150, 50.0).accepts(ticket, 10))
    }
}
