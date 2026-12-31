package io.github.dugege007.cuecontour.core

import kotlin.math.*
import kotlin.test.*

class BallMotionTrackerTest {
    private val key = ScanKey("synthetic-motion", 1, 1)
    private val table = TableProfiles.STUDY.table
    private val radius = table.ballDiameterMm / 2
    private val ms = 1_000_000L

    /** 预先给定的桌面真值。投影独立按针孔公式生成，检测器只读像素与当前验位帧。 */
    private inner class Shot(
        time: Int, previous: Int = time - 25, context: ScanKey = key, val angle: Double = .0,
        val x: Double = 630.0, val y: Double = 1270.0, val z: Double = 3100.0,
        val f: Double = 156.0, mirror: Boolean = false, rotate: Int = 0,
    ) {
        private val info = FrameInfo(time * ms, 320, 240)
        private val mask = TableMask.polygon(info, listOf(
            ImagePoint(.0, .0), ImagePoint(320.0, .0), ImagePoint(320.0, 240.0), ImagePoint(.0, 240.0),
        ))
        private val camera = PoseCamera.known(
            CameraIntrinsics(info, f, f, 160.0, 120.0), ModelPoint(x, y, z),
            Vec3(cos(angle), sin(angle), .0), Vec3(-sin(angle), cos(angle), .0),
        )
        val frame = TrackedFrame(
            context, table, camera,
            PreviewTransform(info, FrameCrop(0, 0, 320, 240, rotate), 320, 240, mirror = mirror),
            mask, previous * ms,
        ) { now -> now - info.timestampNs in 0..80 * ms }

        fun read(id: String, at: TablePoint, error: Double = .0): MotionReading {
            val dx = at.xMm - x
            val dy = at.yMm - y
            val scale = f / (z - radius)
            val pixel = ImagePoint(
                160 + (dx * cos(angle) + dy * sin(angle)) * scale,
                120 + (-dx * sin(angle) + dy * cos(angle)) * scale,
            )
            return MotionReading(frame, id, pixel, error, "object-$id")
        }

        fun offer(tracker: BallMotionTracker, points: List<MotionReading>) =
            tracker.observe(frame, points, info.timestampNs)
    }

    private val rack = (0..15).associate { i ->
        "ball$i" to TablePoint(220.0 + (i % 4) * 250, 620.0 + (i / 4) * 400)
    }

    @Test
    fun stationaryOrbitZoomMirrorAndRotationHaveNoMissingObservationsOrFalseStarts() {
        val tracker = BallMotionTracker(key, table, rack.keys)
        var total = 0
        var warm = 0
        for (i in 0 until 360) {
            val a = i * PI / 180
            val shot = Shot(i * 25, angle = a, x = 630 + 250 * cos(a), y = 1270 + 250 * sin(a),
                z = 3100 + 400 * cos(3 * a), f = 150 + 20 * sin(a), mirror = i >= 180, rotate = i / 90 * 90)
            val events = shot.offer(tracker, rack.map { (id, at) -> shot.read(id, at) })
            assertEquals(rack.keys, events.map { it.id }.toSet())
            for (event in events) {
                assertEquals(key, event.source)
                assertEquals(if (i < 3) MotionPhase.WARMING else MotionPhase.STILL, event.phase)
                assertTrue(event.points.last().center.distanceTo(rack.getValue(event.id)) < 1e-7)
                assertTrue(event.points.last().stampNs - event.points.first().stampNs <= 400 * ms)
                if (event.phase == MotionPhase.WARMING) warm++
                total++
            }
        }
        assertEquals(5760, total)
        assertEquals(48, warm)
    }

    @Test
    fun fourDiametersHaveTheSameLengthAndOneStartAndStopEvenWhenLockedOnScreen() {
        val distance = table.ballDiameterMm * 4
        for (follow in listOf(false, true)) {
            val tracker = BallMotionTracker(key, table, rack.keys)
            val phases = mutableListOf<MotionPhase>()
            var length = .0
            var prior: TablePoint? = null
            for (time in 0..3000 step 25) {
                val target = TablePoint(350.0 + distance * ((time - 1000) / 1000.0).coerceIn(.0, 1.0), 400.0)
                val shot = if (follow) Shot(time, x = target.xMm, y = target.yMm) else Shot(time)
                val readings = rack.map { (id, at) -> shot.read(id, if (id == "ball0") target else at) }
                if (follow) assertEquals(ImagePoint(160.0, 120.0), readings.first().pixel)
                val events = shot.offer(tracker, readings)
                val moving = events.single { it.id == "ball0" }
                phases.add(moving.phase)
                val current = moving.points.last().center
                assertTrue(current.distanceTo(target) < 1e-7)
                prior?.let { length += it.distanceTo(current) }
                prior = current
                assertTrue(events.filter { it.id != "ball0" }.all {
                    it.phase == MotionPhase.WARMING || it.phase == MotionPhase.STILL
                })
            }
            assertTrue(abs(length - distance) / distance < .05)
            assertEquals(1, phases.count { it == MotionPhase.STARTED })
            assertEquals(1, phases.count { it == MotionPhase.STOPPED })
            assertEquals(1050, phases.indexOf(MotionPhase.STARTED) * 25)
            assertEquals(2200, phases.indexOf(MotionPhase.STOPPING) * 25)
            assertEquals(2350, phases.indexOf(MotionPhase.STOPPED) * 25)
            val rest = phases.drop(phases.indexOf(MotionPhase.STOPPED) + 1)
            assertTrue(rest.size >= 3 && rest.all { it == MotionPhase.STILL })
            assertEquals(MotionPhase.STILL, phases.last())
        }
    }

    @Test
    fun slowRollingStartsAtTwelveButNoiseAJumpAndTheExactTwoMillimetreFloorDoNot() {
        fun phases(times: List<Int>, error: Double = .0, dx: (Int) -> Double): List<MotionPhase> {
            val tracker = BallMotionTracker(key, table, setOf("a"))
            return times.mapIndexed { i, time ->
                val shot = Shot(time, times.getOrNull(i - 1) ?: -1)
                val point = TablePoint(500.0 + dx(time), 710.0)
                shot.offer(tracker, listOf(shot.read("a", point, error))).single().phase
            }
        }
        val times = (0..40).map { 25 * it + (it % 3) * 4 }
        assertEquals(1, phases(times) { it * .012 }.count { it == MotionPhase.STARTED })
        assertFalse(MotionPhase.STARTED in phases(times) { it * .01199 })
        assertFalse(MotionPhase.STARTED in phases(times, 1.0) { if (it % 2 == 0) 1.0 else -1.0 })
        assertFalse(MotionPhase.STARTED in phases(times) { if (it == times[10]) 15.0 else .0 })
        val steps = listOf(0, 50, 100)
        assertEquals(MotionPhase.STILL, phases(steps) { it * .02 }.last())
        assertEquals(MotionPhase.STARTED, phases(steps) { it * .02001 }.last())
    }

    @Test
    fun stoppingRequiresTheLowerSpeedForTheFullWindowAndIsNotALoss() {
        for (speed in listOf(6.0, 6.01)) {
            val tracker = BallMotionTracker(key, table, setOf("a"))
            for (time in 0..425 step 25) {
                val shot = Shot(time)
                val dx = min(time, 75) * .1 + max(0, time - 75) * speed / 1000
                val sample = shot.read("a", TablePoint(400.0 + dx, 600.0))
                val state = shot.offer(tracker, listOf(sample)).single()
                val expected = when {
                    time < 75 -> MotionPhase.WARMING
                    time == 75 -> MotionPhase.STARTED
                    time < 275 || speed > 6 -> MotionPhase.MOVING
                    time < 425 -> MotionPhase.STOPPING
                    else -> MotionPhase.STOPPED
                }
                assertEquals(expected, state.phase, "speed=$speed time=$time")
            }
        }
    }

    @Test
    fun twoSimultaneousMotionsAndASixFrameGapNeverJoinOrBreakTheOtherPath() {
        val tracker = BallMotionTracker(key, table, setOf("a", "b"))
        var first = 0L
        for (i in 0..25) {
            val shot = Shot(i * 25)
            val a = shot.read("a", TablePoint(350.0 + 4 * i, 700.0))
            val b = shot.read("b", TablePoint(750.0 - 4 * i, 900.0))
            val events = shot.offer(tracker, if (i in 6..11) listOf(b) else listOf(a, b))
            val left = events.first()
            val right = events.last()
            if (i == 0) first = left.segment
            if (i == 3) assertTrue(events.all { it.phase == MotionPhase.STARTED })
            if (i > 3) assertEquals(MotionPhase.MOVING, right.phase)
            if (i in 6..11) {
                assertEquals(MotionFault.MISSING, left.reason)
                assertTrue(left.points.isEmpty())
            }
            if (i == 12) {
                assertNotEquals(first, left.segment)
                assertEquals(MotionPhase.WARMING, left.phase)
                assertEquals(1, left.points.size)
            }
            if (i == 15) assertEquals(MotionPhase.STARTED, left.phase)
        }
    }

    @Test
    fun swappedCrossingDuplicateAndUnmeasuredIdentitiesDoNotProduceTrajectories() {
        fun check(reason: MotionFault, change: (MotionReading, MotionReading) -> List<MotionReading>) {
            val tracker = BallMotionTracker(key, table, setOf("a", "b", "c"))
            fun send(t: Int): List<BallMotion> {
                val shot = Shot(t)
                val a = shot.read("a", TablePoint(420.0, 700.0))
                val b = shot.read("b", TablePoint(500.0, 700.0))
                return shot.offer(tracker, (if (t == 100) change(a, b) else listOf(a, b)) +
                    shot.read("c", TablePoint(700.0, 950.0)))
            }
            for (t in 0..75 step 25) send(t)
            val events = send(100)
            assertEquals(reason, events.first().reason)
            assertTrue(events.first().points.isEmpty())
            if (reason == MotionFault.IDENTITY) assertEquals(reason, events[1].reason)
            assertEquals(MotionPhase.STILL, events.last().phase)
        }
        check(MotionFault.IDENTITY) { a, b -> listOf(a.copy(pixel = b.pixel), b.copy(pixel = a.pixel)) }
        check(MotionFault.IDENTITY) { a, b -> listOf(a.copy(id = b.id), b.copy(id = a.id)) }
        check(MotionFault.IDENTITY) { a, b -> listOf(a, b.copy(identity = a.identity)) }
        check(MotionFault.IDENTITY) { a, b -> listOf(a, b.copy(pixel = a.pixel)) }
        check(MotionFault.OUTSIDE) { a, b -> listOf(a.copy(pixel = ImagePoint(-1.0, 60.0)), b) }
        check(MotionFault.UNRELIABLE) { a, b -> listOf(a.copy(reliable = false), b) }
        check(MotionFault.UNRELIABLE) { a, b -> listOf(a.copy(errorMm = 1.01), b) }
        check(MotionFault.JUMP) { a, b -> listOf(a.copy(pixel = ImagePoint(180.0, 120.0)), b) }
        check(MotionFault.SOURCE) { a, b -> listOf(a.copy(frame = Shot(100).frame), b) }
    }

    @Test
    fun absentExpiredRepeatedOrDiscontinuousFramesCannotResumeTheOldSegment() {
        val tracker = BallMotionTracker(key, table, setOf("a"))
        fun offer(shot: Shot, lag: Long = 0): BallMotion =
            tracker.observe(shot.frame, listOf(shot.read("a", TablePoint(500.0, 800.0))),
                shot.frame.stampNs + lag).single()
        val original = offer(Shot(0))
        assertEquals(MotionFault.STALE, offer(Shot(0)).reason)
        assertNotEquals(original.segment, offer(Shot(25)).segment)
        assertEquals(MotionFault.GAP, offer(Shot(50, -1, rotate = 90)).reason)
        assertEquals(MotionPhase.WARMING, offer(Shot(75)).phase)
        assertNull(offer(Shot(175, 75)).reason)
        assertEquals(MotionFault.GAP, offer(Shot(276, 175)).reason)
        assertEquals(MotionFault.STALE, offer(Shot(301), 80 * ms + 1).reason)
        assertEquals(MotionFault.SOURCE, offer(Shot(326, context = key.copy(layout = 2))).reason)
        assertEquals(MotionFault.REGISTRATION, tracker.observe(null, emptyList(), 351 * ms).single().reason)
        assertEquals(1, offer(Shot(376)).points.size)
    }
}
