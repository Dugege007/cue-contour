package io.github.dugege007.cuecontour.core

import kotlin.math.*
import kotlin.test.*

class ScanContinuityTest {
    private val spec = TableProfiles.STUDY.table
    private val scan = ScanContinuity(spec)
    private val first = Any()
    private val back = Any()
    private val felt = 0xff319552.toInt()
    private val colors = listOf(0xffc52718.toInt(),0xffeece33.toInt(),0xff3735ce.toInt())
    private val actual = listOf(TablePoint(584.0,1270.0),TablePoint(676.0,1270.0))
    private val motion = CameraMotion()
    private var index = 0
    private val diameter = spec.ballDiameterMm

    private fun view(
        r: Double = 9.0, segment: Any? = null, picks: List<Int> = listOf(0,1),
        shift: Double = .0, pixelError: Double = .0, advance: Int = 1, useImu: Boolean = true,
        event: AlignmentState = AlignmentState.FIND_TABLE, moving: Boolean = false,
        color: List<Int> = colors, swap: Boolean = false, width: Int = 640,
    ): LiveBallFrame? {
        index += advance
        val t = index*100_000_000L
        val info = FrameInfo(t,width,480)
        val lens = CameraIntrinsics(info,650.0,650.0,width*.5,240.0)
        val pose = PoseCamera.known(lens,ModelPoint(630.0,1270.0,diameter*.5*(1+650/r)),
            Vec3(1.0,.0,.0),Vec3(.0,1.0,.0))
        val pixels = IntArray(width*480) { felt }
        val reads = mutableListOf<LiveBall>()
        for (i in picks) {
            val center = actual[i]
            val x = width*.5+shift+(center.xMm-630)*r*2/diameter
            val y = 240.0
            for (v in (y-r-1).toInt()..(y+r+1).toInt()) for (u in (x-r-1).toInt()..(x+r+1).toInt()) {
                if (u in 0 until width && v in 0..479 && hypot(u+.5-x,v+.5-y) < r) pixels[v*width+u] = color[i]
            }
            val p = TablePoint(center.xMm+pixelError*(if (i == 0) -1 else 1),center.yMm)
            val id = (if (segment === first) "start" else "end")+i
            reads += LiveBall(ImagePoint(x,y),r,BallEvidence(Ball(id,BallKind.UNKNOWN,p),2,2.0,false))
        }
        if (swap) reads.reverse()
        val photo = TablePhoto(info,pixels)
        val lock = segment?.let { TableAlignment(pose,emptyList(),4,6,false,false,CameraMove.STILL,null,
            emptyList(),it,ClothAssist.clothTone(felt),spec) }
        for (s in 0L..4L) {
            motion.gyroscope(t-100_000_000L+s*25_000_000L,Vec3(.0,.0,.0))
            motion.gravity(t-100_000_000L+s*25_000_000L,Vec3(.0,.0,9.81))
        }
        val raw = lock?.let { LiveBallFrame(info,reads,2,false,moving,spec) }
        return scan.combine(photo,AlignmentResult(if (lock == null) event else AlignmentState.TRACKING,lock),raw,
            motion.takeIf { useImu })
    }

    private fun init(): List<Long> {
        view(segment=first,pixelError=4.0)
        return assertNotNull(view(segment=first,pixelError=4.0)).visible.map { it.track!!.key }
    }


    private val row = listOf(
        TablePoint(300.0,970.0),TablePoint(600.0,1070.0),TablePoint(940.0,1120.0),
        TablePoint(360.0,1350.0),TablePoint(630.0,1410.0),TablePoint(860.0,1550.0))
    private var frameNs = 0L
    private fun group(
        segment: Any?, error: Vec = Vec(.0,.0), blocked: Int? = null, blank: Boolean = false,
        lensShift: Double = .0, wide: Boolean = false, extraCloth: Boolean = false,
        competing: Boolean = false, horizontal: Double = .0, omitted: Int? = null,
    ): LiveBallFrame? {
        frameNs += 40_000_000L
        val info = FrameInfo(frameNs,640,480)
        val lens = CameraIntrinsics(info,630.0,630.0,320.0,240.0)
        fun pose(x: Double) = PoseCamera.known(lens,ModelPoint(630.0+x,1270.0,diameter*.5*(1+630/13.0)),
            Vec3(1.0,.0,.0),Vec3(.0,1.0,.0))
        val camera = pose(horizontal)
        val pixels = IntArray(640*480) { felt }
        val scene = if (wide) row+listOf(TablePoint(480.0,910.0),TablePoint(860.0,900.0)) else row
        val dots = scene.mapIndexed { i,b ->
            val p = requireNotNull(camera.project(b.atHeight(diameter*.5)))
            val x = p.xPx.toInt()
            val y = p.yPx.toInt()
            for (u in x-18..x+18) for (v in y-18..y+18) {
                if (i == blocked) {
                    if (!blank) pixels[v*640+u] = 0xff252225.toInt()
                } else if (hypot(u+.5-p.xPx,v+.5-p.yPx) < 13) pixels[v*640+u] = colors[i%3]
            }
            LiveBall(p,13.0,BallEvidence(Ball("test$i",BallKind.UNKNOWN,b+error),2,1.0,false))
        }
        val photo = TablePhoto(info,pixels)
        val lock = segment?.let { TableAlignment(pose(lensShift),emptyList(),3,5,false,false,CameraMove.STILL,null,
            emptyList(),it,ClothAssist.clothTone(felt),spec) }
        val result = if (extraCloth || competing) AlignmentResult(AlignmentState.MULTIPLE,extraCloth=extraCloth)
            else AlignmentResult(if (segment == null) AlignmentState.FIND_TABLE else AlignmentState.TRACKING,lock)
        return if (lensShift != .0) scan.update(photo,result)
            else scan.combine(photo,result,lock?.let {
                LiveBallFrame(info,dots.filterIndexed { i,_ -> i != omitted },2,false,false,spec)
            })
    }

    @Test fun aHiddenWholeTableIdCannotDrawOrSurviveExpiryOrColorConflict() {
        group(first)
        val before = group(first)!!.visible[3].track!!.key
        fun miss() = group(first,blocked=3,omitted=3)!!
        assertFalse(miss().visible.any { it.track?.key == before })
        assertEquals(before,group(first)!!.visible[3].track!!.key)
        repeat(4) { assertFalse(miss().visible.any { it.track?.key == before }) }
        val later = group(first)!!.visible[3].track!!.key
        assertNotEquals(before,later)
        miss()
        assertNotEquals(later,group(first,blocked=3)!!.visible[3].track?.key)
        assertNotEquals(later,group(first)!!.visible[3].track?.key)
    }

    @Test fun threeEdgeReentryShowsTheMoreCompleteCurrentGroupForABoundedTime() {
        group(first)
        group(first)
        group(null)
        for (i in 0..5) {
            val frame = group(back,omitted=1)!!
            assertTrue(frame.continuity!!.local)
            assertEquals(6,frame.visible.size)
        }
        val reset = group(back,omitted=1)!!
        assertFalse(reset.continuity!!.local)
        assertEquals(5,reset.visible.size)
    }

    @Test fun missingSearchWindowNeverDrawsAndCannotBridgeEmptyClothOrTimeout() {
        group(first)
        val key = group(first)!!.visible[2].track!!.key
        val hidden = assertNotNull(group(null,blocked=2))
        assertEquals(5,hidden.visible.size)
        assertFalse(hidden.visible.any { it.track?.key == key })
        val back = assertNotNull(group(null))
        assertTrue(back.visible.any { it.track?.key == key })
        for (i in 0..5) assertFalse(group(null,blocked=2)!!.visible.any { it.track?.key == key })
        assertFalse(group(null)!!.visible.any { it.track?.key == key })
        group(first)
        val fresh = group(first)!!.visible[2].track!!.key
        assertFalse(group(null,blocked=2,blank=true)!!.visible.any { it.track?.key == fresh })
        assertFalse(group(null)!!.visible.any { it.track?.key == fresh })
    }

    @Test fun sixSeparatedReferencesCanSearchLongerButNeverDrawTheCoveredBall() {
        group(first,wide=true)
        val key = group(first,wide=true)!!.visible[2].track!!.key
        repeat(7) {
            assertFalse(group(null,blocked=2,wide=true)!!.visible.any { it.track?.key == key })
        }
        assertTrue(group(null,wide=true)!!.visible.any { it.track?.key == key })
        repeat(12) { assertFalse(group(null,blocked=2,wide=true)!!.visible.any { it.track?.key == key }) }
        assertFalse(group(null,wide=true)!!.visible.any { it.track?.key == key })
    }

    @Test fun oneUnresolvedStripWithdrawsInkUntilTheSameMovingGroupHasBeenRechecked() {
        group(first,wide=true)
        group(first,wide=true)
        val ids = group(null,wide=true)!!.visible.map { it.track!!.key }
        assertNull(group(null,wide=true,extraCloth=true))
        val back = assertNotNull(group(null,wide=true))
        assertTrue(back.continuity!!.local)
        assertEquals(ids,back.visible.map { it.track!!.key })
        assertNull(group(null,wide=true,extraCloth=true))
        assertNull(group(null,wide=true,extraCloth=true))
        assertNull(group(null,wide=true))
    }

    @Test fun twoPlausibleTablesAreAHardBoundaryEvenWithEightMatches() {
        group(first,wide=true)
        group(first,wide=true)
        assertEquals(8,group(null,wide=true)!!.visible.size)
        assertNull(group(null,wide=true,competing=true))
        assertNull(group(null,wide=true))
    }

    @Test fun afterASecondClothLosingOneOfSixReferencesCannotBridgeToTheNextGroup() {
        group(first)
        group(first)
        assertEquals(6,group(null)!!.visible.size)
        assertNull(group(null,extraCloth=true))
        assertNull(group(null,blocked=2,blank=true))
        assertNull(group(null))
    }

    @Test fun suddenShortRailJumpCannotClearAGroupStillVisibleAtItsPreviousPixels() {
        group(first)
        val before = group(first)!!.visible.map { it.track!!.key }
        val current = assertNotNull(group(first,lensShift=110.0))
        assertFalse(scan.alignmentAccepted)
        assertTrue(current.continuity!!.local)
        assertEquals(before.toSet(),current.visible.map { it.track!!.key }.toSet())
    }

    @Test fun smallSharedReanchorErrorMayLinkIdsButDoesNotTranslateCoordinates() {
        group(first)
        val before = group(first)!!.visible.map { it.track!!.key }
        assertTrue(group(null)!!.continuity!!.local)
        val offset = Vec(-4.0,29.0)
        val reset = group(back,error=offset)!!
        assertEquals(before,reset.visible.map { it.track!!.key })
        assertEquals(row.map { it+offset },reset.visible.map { it.evidence.ball.center })
    }

    @Test fun twoRadiusPanUsesImageVelocityForGroupAgreementOnly() {
        group(first)
        val before = group(first)!!.visible.map { it.track!!.key }
        assertEquals(before,group(null,horizontal=39.0)!!.visible.map { it.track!!.key })
        val offset = Vec(-4.0,29.0)
        val reset = group(back,error=offset,horizontal=81.0)!!
        assertEquals(before,reset.visible.map { it.track!!.key })
        assertEquals(row.map { it+offset },reset.visible.map { it.evidence.ball.center })
    }

    @Test fun clothReflectionDoesNotMakeACoveredDarkBallInterchangeableWithPigment() {
        val reflected = SurfaceKey(74.0,114.0,97.0,.04,.65,.62,.16)
        val next = SurfaceKey(67.0,103.0,90.0,.08,.57,.78,.12)
        val behind = SurfaceKey(105.0,165.0,144.0,.14,.57,.22,.38)
        assertTrue(reflected.difference(next) < .25)
        assertTrue(reflected.difference(behind) > .7)
        assertTrue(behind.difference(reflected) > .7)
    }

    @Test fun darkColoredBallBesideBlackCannotHandOverItsIdentityToBlack() {
        val ink = SurfaceKey(75.0,106.0,85.0,.07,.65)
        val dark = SurfaceKey(62.0,69.0,64.0,.07,.0)
        assertTrue(ink.difference(dark) > .55)
        assertTrue(ink.difference(ink.copy(pigment=.52)) < .08)
    }

    @Test fun closeFramesCorrectOnlyTheGroupOnReturnAndDoNotVoteTwice() {
        val ids = init()
        var peak: LiveBallFrame? = null
        for (r in listOf(10.0,11.0,12.0,14.0,16.0,19.0,22.0,25.0,28.0)) {
            val frame = assertNotNull(view(r),"radius $r")
            assertEquals(ids,frame.visible.map { it.track!!.key })
            val info = assertNotNull(frame.continuity)
            assertTrue(info.local && info.usedTurn)
            assertFalse(frame.sampled)
            assertEquals(2,frame.views)
            peak = frame
        }
        val geometry = assertNotNull(peak?.continuity)
        assertEquals(1,geometry.relations.size)
        assertEquals(92.0,geometry.relations.single().distanceMm,2.0)
        repeat(7) {
            assertEquals(geometry.version,view(28.0)?.continuity?.version)
        }
        for (r in listOf(25.0,22.0,19.0,16.0,14.0,12.0,10.0)) assertNotNull(view(r))
        val returned = assertNotNull(view(segment=back,pixelError=4.0,swap=true))
        assertEquals(ids.reversed(),returned.visible.map { it.track!!.key })
        assertEquals(2,returned.continuity?.applied)
        val positions = returned.visible.map { it.evidence.ball.center }
        assertEquals(630.0,positions.map { it.xMm }.average(),.001)
        assertTrue(abs(positions[0].distanceTo(positions[1])-92.0) < 4.0)
        assertEquals(positions,view(segment=back,pixelError=4.0,swap=true)?.visible?.map { it.evidence.ball.center })
    }

    @Test fun unobservableSingleBallNeverAuthorizesRecallOrFreezing() {
        val ids = init()
        val one = assertNotNull(view(picks=listOf(0),useImu=false,shift=4.0))
        assertTrue(one.continuity!!.local)
        assertFalse(one.continuity.usedTurn)
        assertEquals(ids.first(),one.visible.single().track!!.key)
        assertTrue(one.continuity.relations.isEmpty())
        val ball = one.visible.single()
        val detections = listOf(LocatedBall(ball.evidence.ball.center+Vec(5.0,.0),
            BallObservation(ball.image,BallKind.UNKNOWN,.9)))
        assertSame(detections,one.refine(one.info,spec,detections))
        val again = assertNotNull(view(segment=back))
        assertTrue(again.visible.none { it.track!!.key in ids })
    }

    @Test fun occlusionNeverDrawsTheLostBallAndCannotCarryAKeyToANewTable() {
        val ids = init()
        assertEquals(2,view(10.0)?.visible?.size)
        assertEquals(ids.last(),view(11.0,picks=listOf(1))?.visible?.single()?.track?.key)
        assertNull(view(picks=emptyList()))
        assertNull(view())
        assertTrue(assertNotNull(view(segment=back)).visible.none { it.track!!.key in ids })
    }

    @Test fun stopConditionsAreHardBoundaries() {
        for (state in listOf(AlignmentState.TOO_FAST,AlignmentState.INCONSISTENT,AlignmentState.MULTIPLE)) {
            init()
            assertNull(view(event=state))
            assertNull(view())
        }
        init()
        assertNull(view(width=800))
        init()
        assertNull(view(advance=3))
        init()
        assertNull(view(advance=0))
        init()
        assertTrue(assertNotNull(view(segment=first,moving=true)).moved)
        assertNull(view())
    }

    @Test fun redAndBlueCannotBorrowEachOthersTrackOnAChangeOfColor() {
        init()
        assertNull(view(picks=listOf(0),color=colors.reversed()))
    }

    @Test fun noMotionStreamCanNeverInventAnImuVote() {
        val ids = init()
        repeat(4) {
            val view = assertNotNull(view(10.0,shift=it*2.0,useImu=false))
            assertEquals(ids,view.visible.map { it.track!!.key })
            assertFalse(view.continuity!!.usedTurn)
            assertEquals(2,view.views)
        }
    }

    @Test fun imagePlanePoseExcludesBothTargetsAndRefusesCollinearReferences() {
        val info = FrameInfo(1_000_000_000L,800,600)
        val lens = CameraIntrinsics(info,650.0,650.0,400.0,300.0)
        val next = lens.copy(info=info.copy(timestampNs=1_100_000_000L))
        val right = Vec3(1.0,.0,.0)
        val down = Vec3(.0,.8,-.6)
        val scene = PoseCamera.known(next,ModelPoint(610.0,1850.0,840.0),right,down)
        val search = LocalBallPose(spec)
        val seed = PoseCamera.known(lens,ModelPoint(623.0,1820.0,860.0),right,down)
        val points = listOf(300 to 1320,770 to 1040,640 to 1240,360 to 1100,840 to 1410,
            390 to 1480,740 to 1490).map { (x,y) -> TablePoint(x.toDouble(),y.toDouble()) }
        fun hits(layout: List<TablePoint>) = layout.mapIndexed { i,p ->
            val at = p.atHeight(diameter*.5)
            val pixel = scene.project(at)!!
            val r = diameter*.5*650/scene.cameraPoint(at).z
            val edge = BallOutline(pixel,r,SurfaceKey(.0,.0,.0,.0),.91,.3)
            BallRelationMap.Observation(i.toLong(),edge,p,7.0)
        }
        search.reset(seed)
        search.prepare(next,null)
        val samples = hits(points)
        val estimated = assertNotNull(search.advance(samples))
        assertTrue((estimated.eye-scene.eye).length < .1)
        val wrong = samples.mapIndexed { i,p ->
            if (i > 1) p else BallRelationMap.Observation(p.key,p.outline,p.anchor+Vec(120.0,-180.0),7.0)
        }
        assertTrue((assertNotNull(search.independent(wrong,0,1)).eye-scene.eye).length < .1)
        assertNull(search.independent(samples.take(6),0,1))
        search.reset(seed)
        search.prepare(next,null)
        assertNull(search.advance(hits(points.map { TablePoint(it.xMm,1150.0) })))
        search.reset(seed)
        search.prepare(next.copy(info=next.info.copy(timestampNs=1_500_000_000L)),null)
        assertNull(search.advance(samples))
    }

    @Test fun lowQualityViewsAndOverlappingCorrectionsAreRejected() {
        val map = BallRelationMap(spec)
        val positions = mapOf(1L to TablePoint(600.0,1000.0),2L to TablePoint(660.0,1000.0),
            3L to TablePoint(717.2,1000.0))
        assertTrue(map.correct(positions,listOf(BallRelation(1,2,69.0,1.0,listOf(1,2)))).isEmpty())
        assertTrue(map.correct(positions,listOf(BallRelation(1,2,200.0,1.0,listOf(1,2)))).isEmpty())
        init()
        repeat(8) {
            val frame = assertNotNull(view(r=9.25))
            assertTrue(frame.continuity!!.relations.isEmpty())
        }
    }

    @Test fun oppositeSideRequiresIndependentSpacedLandmarksAndTwoFreshEstimates() {
        val map = ReturnLandmarks(spec)
        val layout = listOf(190 to 245,790 to 570,930 to 1700,310 to 613,440 to 1990,395 to 1708)
        val landmarks = layout.mapIndexed { i,(x,y) ->
            ReturnLandmarks.Item(i.toLong(),TablePoint(x.toDouble(),y.toDouble()),
                SurfaceKey(if (i%2 == 0) 243.0 else 16.0,44.0,62.0,.05))
        }
        fun lock(t: Long, segment: Any = back): TableAlignment {
            val k = CameraIntrinsics(FrameInfo(t,640,480),650.0,650.0,320.0,240.0)
            val pose = PoseCamera.known(k,ModelPoint(600.0,1300.0,1500.0),Vec3(1.0,.0,.0),Vec3(.0,1.0,.0))
            return TableAlignment(pose,emptyList(),3,3,false,false,CameraMove.STILL,null,
                emptyList(),segment,22,spec)
        }
        fun begin() {
            map.reset()
            map.retain(lock(100_000_000L,first),landmarks)
            map.blind(lock(200_000_000L).camera.info)
        }
        val flipped = landmarks.map {
            it.copy(key=it.key+20,at=TablePoint(spec.widthMm-it.at.xMm,spec.heightMm-it.at.yMm))
        }.reversed()
        val a = lock(1_000_000_000L)
        val b = lock(1_100_000_000L)
        begin()
        assertTrue(map.resolve(a,flipped).isEmpty())
        assertEquals((0L..5L).associateBy { it+20 },map.resolve(b,flipped))
        assertFalse(map.waiting)
        begin()
        assertTrue(map.resolve(a,flipped.take(4)).isEmpty())
        assertTrue(map.resolve(b,flipped.take(4)).isEmpty())
        begin()
        assertTrue(map.resolve(a,flipped).isEmpty())
        assertTrue(map.resolve(lock(1_160_000_000L,Any()),flipped).isEmpty())
        begin()
        val red = Vec3(2.0,-1.0,-1.0).unit
        val amber = Vec3(1.0,.0,-1.0).unit
        val before = landmarks.map {
            if (it.key == 0L) it.copy(color=it.color.copy(chroma=red)) else it
        }
        fun compare(chroma: Vec3?, shift: Double = .0, missing: Boolean = false): Int {
            map.reset()
            map.retain(lock(100_000_000L,first),before)
            map.blind(lock(200_000_000L).camera.info)
            val visible = flipped.map {
                if (it.key == 20L) it.copy(at=it.at+Vec(shift,.0),
                    color=SurfaceKey(245.0,116.0,127.0,.28,chroma=chroma)) else it
            }.filterNot { missing && it.key == 22L }
            assertTrue(map.resolve(a,visible).isEmpty())
            return map.resolve(b,visible).size
        }
        assertEquals(6,compare(red))
        assertEquals(5,compare(amber))
        assertEquals(5,compare(null))
        assertEquals(5,compare(red,15.0))
        assertEquals(0,compare(red,missing=true))
        begin()
        val stableLock = lock(4_250_000_000L)
        map.reset()
        map.retain(lock(100_000_000L,first),landmarks)
        map.local(400_000_000L,setOf(0L,1L))
        map.blind(lock(500_000_000L).camera.info)
        assertTrue(map.resolve(stableLock,flipped).isEmpty())
        assertEquals(6,map.resolve(lock(4_290_000_000L),flipped).size)
        map.retain(lock(100_000_000L,first),landmarks)
        map.local(400_000_000L,setOf(0L))
        map.blind(lock(500_000_000L).camera.info)
        assertTrue(map.resolve(stableLock,flipped).isEmpty())
        assertTrue(map.resolve(lock(4_290_000_000L),flipped).isEmpty())
        begin()
        val changed = flipped.mapIndexed { i,v -> if (i < 2) v.copy(at=v.at+Vec(40.0,.0)) else v }
        assertTrue(map.resolve(a,changed).isEmpty())
        assertTrue(map.resolve(b,changed).isEmpty())
        begin()
        assertTrue(map.resolve(a,flipped).isEmpty())
        assertTrue(map.resolve(lock(4_900_000_000L),flipped).isEmpty())
        assertFalse(map.waiting)
    }

    @Test fun clearanceReferencesTheStraightPortionAtBallHeightOnly() {
        val map = BallRelationMap(spec)
        fun gap(x: Double,y: Double,views: Int = 2) = map.clearance(
            BallEvidence(Ball("x",BallKind.UNKNOWN,TablePoint(x,y)),views,1.0,false),200,14.0)
        assertEquals(10.0,assertNotNull(gap(diameter*.5+10,730.0)).gapMm,.01)
        assertNull(gap(diameter*.5,1270.0))
        assertNull(gap(diameter*.5,40.0))
        assertNull(gap(diameter*.5,730.0,1))
    }
}
