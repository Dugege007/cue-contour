package io.github.dugege007.cuecontour.core

import kotlin.math.*
import kotlin.test.*

class LiveBallTrackerTest {
    private val table = TableProfiles.STUDY.table
    private val map = LiveBallTracker(table)
    private val segment = Any()
    private val felt = 0xff319552.toInt()
    private val layout = listOf(
        TablePoint(340.0,740.0), TablePoint(870.0,1800.0),
        TablePoint(390.0,1360.0), TablePoint(690.0,2150.0),
    )
    private val colors = listOf(-1,0xff14141a.toInt(),0xffd63424.toInt(),0xff2332cb.toInt())

    private fun scene(
        index: Int, shift: Double = .0, yaw: Double = .0, positions: List<TablePoint> = layout,
        cover: Boolean = false, source: Any = segment,
    ): Pair<TablePhoto,TableAlignment> {
        val info = FrameInfo(index*100_000_000L,640,480)
        val lens = CameraIntrinsics(info,530.0,532.0,323.0,236.0)
        val theta = atan2(shift,2430.0)+yaw
        val right = Vec3(cos(theta),-sin(theta),.0)
        val down = Vec3(sin(.42)*sin(theta),sin(.42)*cos(theta),-cos(.42))
        val pose = PoseCamera.known(lens,ModelPoint(630+shift,3700.0,1000.0),right,down)
        val data = IntArray(640*480) { felt }
        for ((i,point) in positions.withIndex()) {
            val x = point.xMm-pose.eye.x
            val y = point.yMm-pose.eye.y
            val z = table.ballDiameterMm/2-1000
            val along = -x*sin(theta)-y*cos(theta)
            val depth = along*cos(.42)-z*sin(.42)
            val cx = 323+530*(x*cos(theta)-y*sin(theta))/depth
            val cy = 236+532*(-along*sin(.42)-z*cos(.42))/depth
            val radius = 531*(table.ballDiameterMm/2)/depth
            for (row in cy.toInt()-24..cy.toInt()+24) for (col in cx.toInt()-24..cx.toInt()+24) {
                if (row !in 0..479 || col !in 0..639) continue
                if (cover && i == 0) data[row*640+col] = 0xffac6848.toInt()
                else if (hypot(row+.5-cy,col+.5-cx) <= radius) data[row*640+col] = colors[i%colors.size]
            }
        }
        val frame = TableAlignment(pose,emptyList(),4,6,false,false,CameraMove.STILL,null,emptyList(),
            source,ClothAssist.clothTone(felt),table)
        return TablePhoto(info,data) to frame
    }

    private fun read(
        i: Int, x: Double = .0, turn: Double = .0, points: List<TablePoint> = layout,
        cover: Boolean = false, source: Any = segment,
    ): LiveBallFrame {
        val (photo,lock) = scene(i,x,turn,points,cover,source)
        return assertNotNull(map.update(photo,lock))
    }

    private fun twoAngles(): LiveBallFrame {
        assertTrue(read(1).sampled)
        assertEquals(4,read(2).visible.size)
        assertTrue(read(3,380.0).sampled)
        val frame = read(4,380.0)
        assertEquals(2,frame.views)
        assertEquals(4,frame.repeated)
        return frame
    }

    @Test
    fun aRecentLargerGroupPermitsBoundedMissingSlotSearchWithoutRepeatVotes() {
        val first = layout.take(2)
        assertTrue(read(1,points=first).sampled)
        assertEquals(2,read(2,points=first).visible.size)
        map.recheckMissing(5,200_000_000L)
        assertTrue(read(3).sampled)
        val recovered = read(4)
        assertEquals(4,recovered.visible.size)
        assertEquals(1,recovered.views)
        assertEquals(0,recovered.repeated)
        for (i in 5..14) {
            val item = read(i)
            map.recheckMissing(8,item.info.timestampNs)
            if (i>=8) assertFalse(item.sampled)
            assertEquals(1,item.views)
        }
    }

    @Test
    fun rotationDoesNotVoteOrTriggerMoreGlobalSearchesAndReturningToAnAngleIsFree() {
        val frame = twoAngles()
        val points = frame.visible.associate { it.evidence.ball.id to it.evidence.ball.center }
        for (i in 5..16) {
            val next = read(i,if (i%2 == 1) .0 else 380.0,turn=sin(i.toDouble())*.05)
            assertEquals(2,next.views)
            assertFalse(next.sampled)
            assertEquals(points,next.visible.associate { it.evidence.ball.id to it.evidence.ball.center })
        }
        assertTrue(read(17,-380.0).sampled)
        val last = read(18,-380.0)
        assertEquals(3,last.views)
        assertTrue(last.visible.all { it.evidence.views == 3 })
        assertEquals(4,last.visible.size)
        for (position in layout) assertEquals(1,last.visible.count { it.evidence.ball.center.distanceTo(position)<10 })
    }

    @Test
    fun occlusionHidesOnlyThatDotAndSingleBallReplacementKeepsTheOtherEvidence() {
        val before = twoAngles()
        val hidden = read(5,380.0,cover=true)
        assertFalse(hidden.moved)
        assertEquals(3,hidden.visible.size)
        assertEquals(4,read(6,380.0).repeated)
        val next = listOf(TablePoint(810.0,940.0))+layout.drop(1)
        val movement = read(7,380.0,points=next)
        assertTrue(movement.moved)
        assertEquals(3,movement.repeated)
        assertTrue(movement.visible.none { it.evidence.ball.center.distanceTo(layout.first()) < 35 })
        var settled = movement
        for (i in 8..14) settled = read(i,380.0,points=next)
        assertFalse(settled.moved)
        assertEquals(4,settled.visible.size)
        assertEquals(3,settled.repeated)
        assertEquals(2,settled.views)
        val cue = settled.visible.single { it.evidence.ball.center.distanceTo(next.first()) < 15 }
        assertEquals(1,cue.evidence.views)
        assertTrue(before.visible.none { it.evidence.ball.id == cue.evidence.ball.id })
        assertTrue(read(15,380.0,points=emptyList()).moved)
        assertTrue(read(16,380.0).visible.isEmpty())
    }

    @Test
    fun afterABreakEachSettledBallCanReappearWhileOthersRollWithoutOldVotes() {
        twoAngles()
        val still = listOf(TablePoint(580.0,620.0),TablePoint(240.0,1580.0),TablePoint(980.0,2050.0))
        fun position(i: Int): LiveBallFrame {
            val moving = TablePoint(280.0+min(i-5,7)*92,1070.0)
            return read(i,380.0,points=still+moving)
        }
        val change = position(5)
        assertTrue(change.moved)
        assertEquals(0,change.views)
        assertTrue(change.visible.isEmpty())
        for (i in 6..9) assertTrue(position(i).visible.isEmpty())
        val partial = position(10)
        assertTrue(partial.moved)
        assertEquals(3,partial.visible.size)
        assertEquals(0,partial.views)
        for (point in still) assertEquals(1,partial.visible.count { it.evidence.ball.center.distanceTo(point)<12 })
        position(11)
        assertEquals(1,position(12).views)
        for (i in 13..16) assertEquals(0,position(i).repeated)
        val steady = position(17)
        assertFalse(steady.moved)
        assertEquals(4,steady.visible.size)
        assertEquals(1,steady.views)
        assertTrue(steady.visible.all { it.evidence.views == 1 })
    }

    @Test
    fun aFirstObservationMustBeConfirmedAfterTimePassesEvenAtHighFrameRates() {
        val (photo,lock) = scene(1)
        assertTrue(assertNotNull(map.update(photo,lock)).sampled)
        fun after(ms: Long): LiveBallFrame {
            val info = photo.info.copy(timestampNs=photo.info.timestampNs+ms*1_000_000L)
            val pose = lock.camera.predict(lock.camera.optics.copy(info=info),Vec3(.0,.0,.0))
            val frame = TableAlignment(pose,emptyList(),4,6,false,false,CameraMove.STILL,null,emptyList(),
                segment,lock.tone,table)
            val next = TablePhoto(info,IntArray(info.widthPx*info.heightPx) { photo.pixel(it%info.widthPx,it/info.widthPx) })
            return assertNotNull(map.update(next,frame))
        }
        assertTrue(after(18).visible.isEmpty())
        assertTrue(after(34).visible.isEmpty())
        val confirmed = after(66)
        assertEquals(4,confirmed.visible.size)
        assertFalse(confirmed.sampled)
        assertEquals(1,confirmed.views)
    }

    @Test
    fun aSoftOutlineFromAnotherAngleDoesNotVoteForASharpBall() {
        val frame = twoAngles()
        val (photo,lock) = scene(5,-380.0)
        val info = photo.info
        // 模拟连续失焦。颜色和大致轮廓仍在，边缘在接近球半径的宽度内过渡。
        val pixels = IntArray(info.widthPx*info.heightPx) { photo.pixel(it%info.widthPx,it/info.widthPx) }
        val camera = assertNotNull(CameraCalibration.fromPose(table,lock.camera))
        for ((i,position) in layout.withIndex()) {
            val p = camera.ballPixel(position)
            val r = camera.radiusPx(position)
            for (y in p.yPx.toInt()-20..p.yPx.toInt()+20) for (x in p.xPx.toInt()-20..p.xPx.toInt()+20) {
                val t = (1.5-hypot(x+.5-p.xPx,y+.5-p.yPx)/r).coerceIn(.0,1.0)
                fun channel(shift: Int): Int {
                    val a = colors[i] ushr shift and 255
                    val b = felt ushr shift and 255
                    return (a*t+b*(1-t)).roundToInt() shl shift
                }
                pixels[y*info.widthPx+x] = (255 shl 24) or channel(16) or channel(8) or channel(0)
            }
        }
        assertTrue(assertNotNull(map.update(TablePhoto(info,pixels),lock)).sampled)
        val next = read(6,-380.0)
        assertEquals(frame.views,next.views)
        assertEquals(frame.visible.map { it.evidence },next.visible.map { it.evidence })
        assertTrue(read(7,-380.0).sampled)
        assertEquals(3,read(8,-380.0).views)
    }

    @Test
    fun aLateWorkerCannotCrossALostTableAndOnlyOneReadCanBeOutstanding() {
        var job: (() -> Unit)? = null
        val (a,lock) = scene(1)
        assertNotNull(map.update(a,lock) { job = it })
        val (b,next) = scene(2,350.0)
        assertFalse(assertNotNull(map.update(b,next) { fail("第二帧不应排队") }).sampled)
        assertNull(map.update(b,null))
        requireNotNull(job)()
        val session = Any()
        val fresh = read(3,source=session)
        assertTrue(fresh.visible.isEmpty())
        assertEquals(0,fresh.views)
        assertEquals(1,read(4,source=session).views)
        assertTrue(read(7,source=session).visible.isEmpty())
        assertTrue(read(8,source=Any()).visible.isEmpty())
        assertNull(map.update(a,lock))
        assertNull(LiveBallTracker(TableProfiles.HUACAI.table).update(a,lock))
        assertNull(LiveBallTracker(table).update(b,lock))
    }

    @Test
    fun onlyReobservedSameFrameHitsAreAdjustedAndTheOriginalObservationsAreUnchanged() {
        val frame = twoAngles()
        val known = frame.visible.first()
        val center = known.evidence.ball.center
        val hit = LocatedBall(center+Vec(12.0,2.0),BallObservation(known.image,BallKind.UNKNOWN,.9))
        val other = LocatedBall(TablePoint(1190.0,410.0),BallObservation(ImagePoint(350.0,220.0),BallKind.SOLID,.8))
        val fresh = listOf(hit,other)
        val improved = frame.refine(frame.info,table,fresh)
        assertTrue(improved.first().center.distanceTo(center)<hit.center.distanceTo(center))
        assertSame(hit.observation,improved.first().observation)
        assertSame(other,improved.last())
        assertEquals(2,improved.size)
        assertSame(fresh,frame.refine(frame.info.copy(timestampNs=0),table,fresh))
        assertSame(fresh,frame.refine(frame.info,TableProfiles.HUACAI.table,fresh))
        assertTrue(frame.refine(frame.info,table,emptyList()).isEmpty())
    }

    @Test
    fun aLowAngleCannotCountTwoPeaksInsideOneRadiusButKeepsAVisibleTouchingNeighbour() {
        val (photo,alignment) = scene(1)
        val camera = assertNotNull(CameraCalibration.fromPose(table,alignment.camera))
        val d = table.ballDiameterMm
        fun peak(point: TablePoint, score: Double) =
            LocatedBall(point,BallObservation(camera.ballPixel(point),BallKind.UNKNOWN,score))
        val front = peak(TablePoint(630.0,650.0),.94)
        val ghost = peak(front.center+Vec(.0,.95*d),.73)
        val neighbour = peak(front.center+Vec(d,.0),.87)
        val candidates = listOf(ghost,neighbour,front)
        assertEquals(3,ClothAssist.keepCandidates(candidates,d).size)
        assertEquals(listOf(front,neighbour),ClothAssist.keepCandidates(candidates,d,camera))
        val aligned = ClothAssist.locateAligned(photo,camera)
        assertEquals(layout.size,aligned.size)
        for (p in layout) assertEquals(1,aligned.count { it.center.distanceTo(p)<12 })
        assertFailsWith<IllegalArgumentException> { ClothAssist.locateAligned(scene(2).first,camera) }
    }

    @Test
    fun aClearOutlineCanCorrectAVisibleOffsetWithoutMovingTheWorldPoint() {
        val (photo,alignment) = scene(1)
        val camera = assertNotNull(CameraCalibration.fromPose(table,alignment.camera))
        val cloth = assertNotNull(ClothAssist.localFelt(photo,camera,alignment.tone))
        val patch = BallPatch(photo,camera,cloth)
        val point = layout.last()
        val expected = camera.ballPixel(point)
        val r = camera.radiusPx(point)
        for (sign in listOf(-1,1)) {
            val seed = ImagePoint(expected.xPx+2.5*sign,expected.yPx)
            val check = BallPatch.Check(BallPatch.State.PRESENT,seed,r,.85)
            val corrected = assertNotNull(patch.display(check))
            assertTrue(hypot(corrected.xPx-expected.xPx,corrected.yPx-expected.yPx) < .5,
                "$expected vs $corrected")
            assertEquals(seed,check.at)
            assertEquals(expected,camera.ballPixel(point))
        }
        assertNull(patch.display(BallPatch.Check(BallPatch.State.HIDDEN,expected,r,.0)))
    }

    @Test
    fun aLongDarkRailShadowCannotReplaceTheBallAtTheRail() {
        val point = TablePoint(610.0,82.0)
        val (original,alignment) = scene(1,positions=listOf(point))
        val camera = assertNotNull(CameraCalibration.fromPose(table,alignment.camera))
        val at = camera.ballPixel(point)
        val radius = camera.radiusPx(point)
        val info = original.info
        fun photo(ball: Boolean) = TablePhoto(info,IntArray(info.widthPx*info.heightPx) {
            val x = it%info.widthPx
            val y = it/info.widthPx
            val rgb = original.pixel(x,y)
            when {
                ball && rgb != felt -> rgb
                abs(y+.5-at.yPx) < .78*radius -> 0xff123517.toInt()
                else -> felt
            }
        })
        val shadow = photo(false)
        assertFalse(LiveBallDetector.distinctFromRail(shadow,camera,point,at,radius))
        val cloth = assertNotNull(ClothAssist.localFelt(shadow,camera,alignment.tone))
        assertNotEquals(BallPatch.State.PRESENT,BallPatch(shadow,camera,cloth).check(point).state)
        assertTrue(LiveBallDetector.distinctFromRail(photo(true),camera,point,at,radius))
    }

    @Test
    fun differentViewsReduceKnownPositionErrorWithoutCountingDuplicatesOrRevisits() {
        val fusion = BallFusion(ScanKey("test",0,0),table)
        val r = table.ballDiameterMm/2
        val independent = mutableListOf<Double>()
        val combined = mutableListOf<Double>()
        for (i in 0..6) {
            val pose = scene(i+1,320.0*(i-3)).second.camera
            val single = layout.mapIndexed { j,at ->
                val p = assertNotNull(pose.project(at.atHeight(r)))
                val pixel = ImagePoint(p.xPx+.66*cos(i*2.0+j),p.yPx+.46*sin(i*2.43+j))
                val measured = assertNotNull(pose.ray(pixel).plane(r))
                LocatedBall(measured,BallObservation(pixel,BallKind.UNKNOWN,.94))
            }
            val unordered = if (i%2 == 0) single.reversed() else single
            assertEquals(ViewDecision.ACCEPTED,fusion.offerPreview(pose,unordered+unordered.first(),.9))
            val evidence = fusion.previewEvidence()
            assertEquals(layout.size,evidence.size)
            for ((j,truth) in layout.withIndex()) {
                val current = evidence.single { it.ball.center.distanceTo(truth) < r }
                assertEquals(i+1,current.views)
                if (i > 0) {
                    independent += single[j].center.distanceTo(truth)
                    combined += current.ball.center.distanceTo(truth)
                }
            }
            val turned = pose.predict(pose.optics.copy(
                info=pose.info.copy(timestampNs=pose.info.timestampNs+10_000_000L),
            ),Vec3(.0,.035,.0))
            assertFalse(fusion.hasBaseline(turned))
            assertEquals(ViewDecision.REPEATED,fusion.offerPreview(turned,single,.95))
            assertEquals(evidence,fusion.previewEvidence())
        }
        assertTrue(combined.median() < independent.median()*.75)
        assertTrue(combined.sorted()[22] < independent.sorted()[22])
    }

    @Test
    fun anIntactRackMayGiveExtraHintsButNeitherAPlainRowNorACoverMayFillInMissingBalls() {
        val d = table.ballDiameterMm
        val points = buildList {
            for (row in 4 downTo 0) for (j in 0 until 5-row) {
                add(TablePoint(630.0+d*(j-2+row*.5),2010.0-d*row*sqrt(.75)))
            }
        }
        fun check(input: List<TablePoint>, hidden: Boolean = false, uniform: Boolean = false): List<ImagePoint> {
            val (photo,lock) = scene(1,positions=input)
            val camera = assertNotNull(CameraCalibration.fromPose(table,lock.camera))
            val row = points.takeLast(5)
            val visible = listOf(row.first(),row.last()).mapIndexed { i,p ->
                val e = BallEvidence(Ball("end-$i",BallKind.UNKNOWN,p),2,.0,false)
                LiveBall(camera.ballPixel(p),camera.radiusPx(p),e)
            }
            val group = RackPreview.propose(table,visible.map { it.evidence })
            val cloth = assertNotNull(ClothAssist.localFelt(photo,camera,lock.tone))
            val covered = if (!uniform) photo else TablePhoto(photo.info,IntArray(640*480) {
                if (photo.pixel(it%640,it/640) == felt) felt else 0xff9c6255.toInt()
            })
            return RackPreview.hints(group,covered,camera,cloth,if (hidden) visible.take(1) else visible)
        }
        val dots = check(points)
        assertTrue(dots.size in 9..13,"hints = ${dots.size}")
        val pose = scene(1).second.camera
        for (p in dots) {
            val at = assertNotNull(pose.ray(p).plane(d/2))
            assertEquals(1,points.count { it.distanceTo(at)<1 })
        }
        assertTrue(check(points.takeLast(5)).isEmpty())
        assertTrue(check(points,hidden=true).isEmpty())
        assertTrue(check(points,uniform=true).isEmpty())
        assertTrue(check(points.drop(1)).isEmpty())
    }

    @Test
    fun projectionAndBallHeightStayConsistentWithAnOffCentreLens() {
        val pose = scene(1,335.0).second.camera
        val cal = assertNotNull(CameraCalibration.fromPose(table,pose))
        for (point in layout) {
            val aim = assertNotNull(pose.project(point.atHeight(table.ballDiameterMm/2)))
            val q = cal.ballPixel(point)
            assertTrue(hypot(aim.xPx-q.xPx,aim.yPx-q.yPx)<1e-7)
            assertTrue(assertNotNull(cal.ballAt(aim)).distanceTo(point)<1e-6)
            assertTrue(assertNotNull(cal.unproject(aim)).distanceTo(point)>35)
        }
        assertTrue((pose.eye-assertNotNull(cal.eye())).length<1e-6)
    }
}
