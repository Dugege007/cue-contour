package io.github.dugege007.cuecontour.core

import kotlin.test.*

class DepthRailTest {
    private val gate = NearestTable(3,150_000_000,50.0)
    private val strip = RailStrip(85.0,42.0)
    private val survey = DepthSurvey(gate,strip)
    private val reader = LandmarkReader(ScanKey("hall",1,1),gate,surveyedShape(),strip)
    private var now = 0L
    private fun next() = (now + 33_333_333).also { now = it }
    private fun take(image: HallFrame) = survey.observe(image.photo,image.depth,now)
    private fun begin() {
        repeat(2) { assertIs<TableDecision.Paused>(take(HallFrame(next(),-780.0))) }
    }

    @Test
    fun measuredBodyConnectsToTheRealReaderAndRejectsTheIdenticalFarModel() {
        compare(19,62,430.0)
    }

    @Test
    fun reversingTextureOrderAndChangingTheBallDoesNotBindTheOtherTable() {
        compare(62,19,812.0)
    }

    private fun compare(nearSeed: Int, farSeed: Int, ballX: Double) {
        val a = VisitFixture().save("A",nearSeed)
        val b = VisitFixture().save("B",farSeed)
        repeat(2) { assertIs<TableDecision.Paused>(take(HallFrame(next(),-780.0,nearSeed,farSeed,ballX=ballX))) }
        var first: LandmarkReader.View? = null
        for (step in -3..3) {
            val frame = HallFrame(next(),step*260.0,nearSeed,farSeed,ballX=ballX)
            val target = assertIs<TableDecision.Selected>(take(frame))
            assertTrue(target.mask.contains(frame.a))
            assertFalse(target.mask.contains(frame.b))
            assertEquals(0,frame.foreign(target.mask))
            assertTrue(target.mask.contains(frame.rim),"本桌扶手采样带被挡住")
            if (step != -3 && step != 3) continue
            val view = assertNotNull(frame.read(reader,target),"固定特征或控制点未通过")
            assertTrue(view.dispersed)
            if (first == null) first = view else {
                val result = TableRecognizer(reader).compare(listOf(b,a),first,view,now)
                assertEquals(RevisitStatus.DISTINCT,result.status)
                assertEquals("A",result.distinct?.id)
                assertNull(TableRecognizer(reader).compare(listOf(b),first,view,now).distinct)
            }
            val corners = listOf(PocketId.TOP_LEFT,PocketId.TOP_RIGHT,PocketId.BOTTOM_RIGHT,PocketId.BOTTOM_LEFT)
                .map { requireNotNull(view.fit.camera.project(reader.table.pockets.getValue(it).entry.atHeight(.0))) }
            val camera = CameraCalibration.fit(reader.table,frame.photo.info,corners,frame.optics.fxPx)
            val isolated = assertNotNull(gate.isolate(target,now,frame.photo))
            val hit = ClothAssist.locate(isolated,camera).single()
            assertTrue(hit.center.distanceTo(TablePoint(frame.ballX,1110.0)) < 8)
            assertEquals(BallKind.SOLID,hit.observation.kind)
        }
    }

    @Test
    fun crossTableMotionKeepsTheVisibleFootOfTheRail() {
        repeat(2) { assertIs<TableDecision.Paused>(take(HallFrame(next(),780.0,across=-200.0))) }
        for ((x,y) in listOf(780.0 to -200.0,520.0 to 210.0,310.0 to 270.0)) {
            val frame = HallFrame(next(),x,across=y)
            val ticket = assertIs<TableDecision.Selected>(take(frame))
            assertEquals(0,frame.foreign(ticket.mask))
            assertNotNull(frame.read(reader,ticket),"missing measured rail at $x/$y")
        }
    }

    @Test
    fun clothHeightAloneCannotFillTheGapUnderARail() {
        val w = 200
        val h = 360
        val rgb = IntArray(w*h) { 0xff805030.toInt() }
        for (y in 50..303) for (x in 40..165) rgb[y*w+x] = 0xff247958.toInt()
        repeat(3) { n ->
            val info = FrameInfo(next(),w,h)
            val depth = DepthImage(info,"measured",2.0) { x,y ->
                val z = when {
                    x in 40..165 && y in 50..303 -> .0
                    x == 39 && y in 110..210 -> 1.0
                    x == 38 && y in 110..130 -> 42.0
                    x == 38 && y in 140..160 -> 185.0
                    x == 38 && y in 170..190 -> .0
                    else -> return@DepthImage null
                }
                DepthSample(x*10.0,y*10.0,900.0-z)
            }
            val result = survey.observe(TablePhoto(info,rgb),depth,now)
            if (n == 2) {
                val mask = assertIs<TableDecision.Selected>(result).mask
                assertTrue(mask.contains(39,120))
                for (row in listOf(150,180,200)) assertFalse(mask.contains(39,row))
            }
        }
    }

    @Test
    fun optionalSupportCannotForceAnUnmeasuredOrMaskedRim() {
        for (profile in listOf(null,RailStrip(85.0,75.0),strip)) {
            val session = DepthSurvey(gate,profile)
            repeat(3) { i ->
                val frame = HallFrame(next(),-780.0)
                val source = if (profile == strip) {
                    val info = frame.photo.info
                    val limit = TableMask.polygon(info,listOf(ImagePoint(.0,frame.rim.yPx+8),
                        ImagePoint(2304.0,frame.rim.yPx+8),ImagePoint(2304.0,848.0),ImagePoint(.0,848.0)))
                    frame.photo.masked(limit)
                } else frame.photo
                val decision = session.observe(source,frame.depth,now)
                if (i == 2) {
                    val ticket = assertIs<TableDecision.Selected>(decision)
                    assertFalse(ticket.mask.contains(frame.rim))
                    assertFalse(ticket.mask.contains(frame.b))
                    assertTrue(ticket.mask.contains(frame.a))
                }
            }
        }
    }

    @Test
    fun uncoveredClothStillUsableButHiddenOrUnmeasuredRailIsNot() {
        begin()
        for (cause in 0..2) {
            val input = HallFrame(next(),-780.0,occlude=cause==0,noReturn=cause==1,noise=if(cause==2) 19.0 else 2.0)
            val target = assertIs<TableDecision.Selected>(take(input))
            assertTrue(target.mask.contains(input.a))
            assertFalse(target.mask.contains(input.rim))
            assertEquals(0,input.foreign(target.mask))
            if (cause == 2) assertFalse(input.read(reader,target)?.dispersed == true)
        }
    }
}
