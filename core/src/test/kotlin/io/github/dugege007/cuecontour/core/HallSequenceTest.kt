package io.github.dugege007.cuecontour.core

import kotlin.test.*

/** 合成事件按同一时钟输入。几何真值只用于验收票和限定允许读到的像素。 */
class HallSequenceTest {
    private var now = 0L
    private fun tick() = (now + 33_333_333).also { now = it }
    private val lost = mutableListOf<Long>()
    private val lifetime = 150_000_000L
    private val gate = NearestTable(3,lifetime,50.0) { lost += it.epoch }
    private val rim = RailStrip(85.0,42.0)
    private val survey = DepthSurvey(gate,rim)

    @Test
    fun clippedCornerTieOvertakeThirdTableOcclusionAndReturn() {
        val w = 768
        val h = 420
        fun observe(xMm: Int, clipped: Boolean = false, third: Boolean = false, blind: Boolean = false): TableDecision {
            val info = FrameInfo(tick(),w,h)
            val rgb = IntArray(w*h) { 0xff3b3232.toInt() }
            val depths = arrayOfNulls<DepthSample>(rgb.size)
            fun desk(left: Int, top: Int, color: Int, hidden: Boolean = false) {
                for (y in maxOf(0,top) until top+254) for (x in maxOf(0,left) until left+126) {
                    val i = y*w+x
                    rgb[i] = color
                    if (!hidden) depths[i] = DepthSample((x+.5)*10-xMm,(y+.5)*10-(if (clipped) 420 else 2070),800.0)
                }
            }
            if (clipped) desk(-78,-172,0xff2059a2.toInt()) else desk(60,80,0xff2059a2.toInt(),blind)
            desk(320,80,0xff247958.toInt())
            if (third) desk(580,80,0xff247958.toInt())
            val raw = TablePhoto(info,rgb)
            assertEquals(if (third) 3 else 2,ClothAssist.regions(raw).size)
            val depth = DepthImage(info,"hall",2.0) { x,y -> depths[y*w+x] }
            val result = survey.observe(raw,depth,now)
            if (result is TableDecision.Selected) {
                val view = assertNotNull(gate.isolate(result,now,raw))
                val expected = when {
                    clipped -> 0..47
                    xMm < 2530 -> 60..185
                    xMm == 3800 -> 320..445
                    else -> 580..705
                }
                assertTrue(view.visible((expected.first+expected.last)/2,if (clipped) 40 else 210))
                for (i in 0 until w) if (i !in expected) {
                    for (j in 0 until h) if (view.visible(i,j)) fail("neighbour leaked at $i/$j")
                }
            }
            return result
        }
        fun lock(x: Int, clipped: Boolean = false, third: Boolean = false): TableDecision.Selected {
            repeat(2) { assertEquals(TableDecision.Paused(PauseReason.STABILIZING),observe(x,clipped,third)) }
            return assertIs<TableDecision.Selected>(observe(x,clipped,third))
        }
        val fragment = lock(270,clipped=true)
        assertFalse(fragment.mask.contains(384,210))
        val a = lock(1180)
        assertFalse(gate.accepts(fragment,now))
        assertEquals(TableDecision.Paused(PauseReason.AMBIGUOUS),observe(2530))
        assertFalse(gate.accepts(a,now))
        val b = lock(3800)
        assertEquals(Acquisition.CHANGED,b.acquisition)
        val shared = assertIs<TableDecision.Selected>(observe(3800,third=true))
        assertEquals(b.epoch,shared.epoch)
        val c = lock(6350,third=true)
        assertFalse(gate.accepts(shared,now))
        val back = lock(1180,third=true)
        assertEquals(a.track,back.track)
        assertNotEquals(a.epoch,back.epoch)
        assertEquals(TableDecision.Paused(PauseReason.UNRELIABLE),observe(1180,third=true,blind=true))
        val restored = lock(1180,third=true)
        assertEquals(Acquisition.RECOVERED,restored.acquisition)
        gate.expire(now+lifetime+1)
        assertEquals(listOf(fragment,a,b,c,back,restored).map { it.epoch },lost)
    }

    @Test
    fun withdrawalClosesBothPoseAndCompletionBeforeReacquisition() {
        val key = ScanKey("live",1,4)
        val reader = LandmarkReader(key,gate,surveyedShape(),rim)
        val table = reader.table
        val tracker = SpatialTracker(key,table,gate,lifetime)
        val completion = ScanCompletion()
        val scan = ScanSurvey.first(key,table,completion)
        var hint: SurveyFrame? = null
        var events = 0
        var old: TableDecision.Selected? = null
        val far = VisitFixture().save("stored",62)
        val path = listOf(-780 to -200,-780 to -200,-780 to -200,-520 to 210,-310 to 270,
            -100 to 230,110 to 160,320 to 150,550 to 190)
        for ((index,place) in path.withIndex()) {
            val raw = HallFrame(tick(),place.first.toDouble(),across=place.second.toDouble())
            val d = survey.observe(raw.photo,raw.depth,now)
            if (index < 2) {
                assertIs<TableDecision.Paused>(d)
                continue
            }
            val ticket = assertIs<TableDecision.Selected>(d)
            old = ticket
            if (index == 2) {
                val view = assertNotNull(raw.read(reader,ticket))
                assertNull(TableRecognizer(reader).compare(listOf(far),null,view,now).distinct)
            }
            val f = tracker.observe(key,ticket,assertNotNull(raw.fit(table,ticket)),raw.preview,now,true) ?: continue
            val checks = ScanChecks(key,raw.photo.info,true,true,RailId.entries.toSet(),PocketId.entries.toSet())
            val cue = BallObservation(raw.at(645.0,1490.0,28.575),BallKind.CUE,.92)
            scan.observe(f,now,raw.photo.info,listOf(cue),TableZone.entries.toSet(),1.0,checks=checks)
            val progress = assertNotNull(scan.current(f,now))
            assertFalse(progress.frame.owns(raw.b))
            if (progress.completedNs == now) events++
            hint = progress
        }
        val last = assertNotNull(hint)
        assertTrue(last.ready)
        assertEquals(1,events)
        val ink = FrameInk(last.frame)
        fun lines() = ink.projected(ModelPoint(150.0,900.0,.0),ModelPoint(990.0,900.0,.0),2.0,now)
        assertTrue(lines().isNotEmpty())
        fun move(shift: Double): Pair<HallFrame,TableDecision> {
            val raw = HallFrame(tick(),shift)
            return raw to survey.observe(raw.photo,raw.depth,now)
        }
        assertEquals(TableDecision.Paused(PauseReason.AMBIGUOUS),move(1450.0).second)
        assertFalse(last.valid(now))
        assertTrue(lines().isEmpty())
        assertNull(scan.current(last.frame,now))
        assertNull(tracker.active(now))
        assertEquals(ViewDecision.STALE,scan.observe(last.frame,now,last.frame.camera.info,emptyList(),emptySet(),1.0))
        repeat(2) { assertIs<TableDecision.Paused>(move(2110.0).second) }
        val (b,choice) = move(2110.0)
        val other = assertIs<TableDecision.Selected>(choice)
        assertEquals(Acquisition.CHANGED,other.acquisition)
        assertTrue(other.mask.contains(b.b))
        assertFalse(other.mask.contains(b.a))
        assertNull(b.read(reader,other))
        assertNull(gate.isolate(assertNotNull(old),now,b.photo))
        assertNull(tracker.observe(key,other,null,b.preview,now,true))
        val next = ScanSurvey.first(ScanKey(key.session,other.epoch,key.layout+1),table,completion)
        assertTrue(next.report().estimate.balls.isEmpty())
        assertFalse(completion.consume())
        scan.stop()
        assertTrue(scan.report().invalidated)
    }
}
