package io.github.dugege007.cuecontour.core

import kotlin.math.*
import kotlin.test.*

class LiveTableTrackerTest {
    private val table = TableProfiles.STUDY.table
    private val tracker = LiveTableTracker(table, RailBand(44.0,42.0))
    private val motion = CameraMotion()
    private val step = 100_000_000L
    private val green = 0xff52b758.toInt()
    private val wood = 0xff7b4f2d.toInt()

    /** 独立按投影射线与库顶平面求交，生成带六处缺口、蓝色地面和白球的图像。 */
    private class Scene(
        val index: Int, val x: Double = 630.0, val y: Double = 3700.0, val turn: Double = .0,
        val width: Int = 800, val height: Int = 600,
    ) {
        private val tilt = .42
        private val c = cos(tilt)
        private val s = sin(tilt)
        val eye = ModelPoint(x,y,1000.0)
        val info = FrameInfo(index*100_000_000L,width,height)
        val lens = CameraIntrinsics(info,640.0,640.0,width*.5,height*.5)
        val gravity = Vec3(sin(turn)*s,c,cos(turn)*s)*9.81

        fun project(p: ModelPoint): ImagePoint {
            val dx = p.x-x
            val dy = p.y-y
            val dz = p.z-eye.z
            val depth = -dy*c-dz*s
            val k = 640.0/(depth*cos(turn)+dx*sin(turn))
            return ImagePoint(width*.5+k*(dx*cos(turn)-depth*sin(turn)),height*.5+k*(dy*s-dz*c))
        }

        fun pixels(pockets: Boolean = true): IntArray = IntArray(width*height) {
            val u = (it%width+.5-width*.5)/640.0
            val v = (it/width+.5-height*.5)/640.0
            val forward = cos(turn)-sin(turn)*u
            val depth = (eye.z-42)/(s*forward+c*v)
            val a = x+depth*(cos(turn)*u+sin(turn))
            val b = y+depth*(s*v-c*forward)
            when {
                depth < 0 || a !in -130.0..1390.0 || b !in -130.0..2670.0 -> 0xff3d669b.toInt()
                a !in -44.0..1304.0 || b !in -44.0..2584.0 -> 0xff7b4f2d.toInt()
                pockets && (a < 15 || a > 1245) && (b < 15 || b > 2525 || abs(b-1270)<44) -> 0xff221922.toInt()
                (a-600)*(a-600)+(b-1430)*(b-1430) < 820 -> -1
                else -> 0xff52b758.toInt()
            }
        }
    }

    private fun observe(scene: Scene, imu: CameraMotion? = null, pixels: IntArray = scene.pixels()) =
        tracker.observe(TablePhoto(scene.info,pixels),scene.lens,imu)

    private fun checkPose(scene: Scene, result: AlignmentResult): TableAlignment {
        val lock = assertNotNull(result.alignment,result.state.toString())
        assertEquals(scene.info,lock.camera.info)
        assertTrue((lock.camera.eye-scene.eye).length < 50,"eye = ${lock.camera.eye}, expected ${scene.eye}")
        for (p in listOf(ModelPoint(315.0,750.0,.0),ModelPoint(850.0,1620.0,28.575),ModelPoint(102.0,2400.0,28.575))) {
            val expected = scene.project(p)
            val hit = assertNotNull(lock.camera.project(p))
            assertTrue(hypot(expected.xPx-hit.xPx,expected.yPx-hit.yPx) < 3.0,"$expected vs $hit")
        }
        assertTrue(lock.strokes.all { scene.info.includes(it.from) && scene.info.includes(it.to) })
        return lock
    }

    @Test
    fun inkIsOnTheNoseNotTheSeamOrTheClothAndLeavesGapsForPocketsAndOcclusion() {
        val nose = table.ballDiameterMm*.635
        for (i in 0..4) {
            val scene = Scene(i,x=640.0+i*30,turn=.03)
            val pixels = scene.pixels()
            val occluder = scene.project(ModelPoint(600.0,2540.0,nose))
            for (x in -8..8) for (y in -4..4) {
                pixels[(occluder.yPx.toInt()+y)*scene.width+occluder.xPx.toInt()+x] = -1
            }
            val result = observe(scene,pixels=pixels)
            if (i < 2) continue
            val lock = checkPose(scene,result)
            val sides = mutableSetOf<Int>()
            for (stroke in lock.strokes) for (p in listOf(stroke.from,stroke.to)) {
                val a = assertNotNull(lock.camera.ray(p).plane(nose))
                val distances = listOf(abs(a.yMm),abs(1260-a.xMm),abs(2540-a.yMm),abs(a.xMm))
                assertTrue(distances.min() < 0.001)
                val side = distances.indexOf(distances.min())
                sides.add(side)
                if (side%2 == 1) assertTrue(abs(a.yMm-1270) > 89)
                assertTrue(distances.sorted()[1] > 99)
                assertTrue(abs(p.xPx-occluder.xPx) > 7 || abs(p.yPx-occluder.yPx) > 3)
            }
            assertEquals(4,sides.size)
            val topLeft = assertNotNull(lock.camera.ray(lock.bedCorners.first()).plane(.0))
            assertTrue(hypot(topLeft.xMm,topLeft.yMm) < .001)
        }
    }

    private fun gyro(until: Int, turnRate: Double) {
        for (i in 0..until*10) motion.gyroscope(i*step/10,Vec3(.0,-turnRate,.0))
    }

    @Test
    fun sensorFreeTranslationUsesTheDeskAndNeverReportsAStationaryCameraAsWalking() {
        for (i in 0..6) {
            val scene = Scene(i,x=630.0+i*35)
            val result = observe(scene)
            if (i < 2) {
                assertEquals(AlignmentState.STABILIZING,result.state)
                assertNull(result.alignment)
            } else {
                val lock = checkPose(scene,result)
                assertEquals(4,lock.bedCorners.size)
                assertFalse(lock.gyro)
                assertFalse(lock.gravity)
                assertEquals(CameraMove.RIGHT,lock.movement)
            }
        }
        val scene = Scene(11,x=840.0)
        assertEquals(AlignmentState.STABILIZING,observe(scene).state)
        observe(Scene(12,x=840.0))
        assertEquals(CameraMove.STILL,checkPose(Scene(13,x=840.0),observe(Scene(13,x=840.0))).movement)
    }

    @Test
    fun nominalSensorSizeCannotOverrideTheObservedFocalLengthOrStartFromACrop() {
        for (i in 0..2) {
            val scene = Scene(i,x=670.0,turn=.035)
            val nominal = scene.lens.copy(fxPx=310.0,fyPx=310.0)
            val result = tracker.observe(TablePhoto(scene.info,scene.pixels()),nominal,nominalLens=true)
            if (i == 2) {
                val lock = checkPose(scene,result)
                assertEquals(640.0,lock.camera.optics.fxPx,15.0)
            }
        }
        val cropped = Scene(6,height=252)
        assertEquals(AlignmentState.FIND_TABLE,tracker.observe(
            TablePhoto(cropped.info,cropped.pixels()),cropped.lens,nominalLens=true,
        ).state)
    }

    @Test
    fun rotatingInPlaceFusesTheCorrectIntervalAndRetainsItsEye() {
        gyro(5,.18)
        for (i in 0..5) {
            val scene = Scene(i,turn=i*.018)
            motion.gravity(scene.info.timestampNs,scene.gravity)
            val result = observe(scene,motion)
            if (i < 2) continue
            val lock = checkPose(scene,result)
            assertTrue(lock.gyro && lock.gravity)
            assertEquals(CameraMove.STILL,lock.movement)
        }
    }

    @Test
    fun motionHasNoIndependentTranslationAndCannotKeepAnOldPoseAlive() {
        gyro(6,.0)
        for (i in 0..2) observe(Scene(i),motion)
        val missing = Scene(3)
        assertNull(observe(missing,motion,IntArray(800*600) { green }).alignment)
        assertNull(observe(Scene(4),motion).alignment)
        assertNull(observe(Scene(5),motion).alignment)
        checkPose(Scene(6),observe(Scene(6),motion))
        assertNull(observe(Scene(5),motion).alignment)
        assertNull(observe(Scene(7),motion).alignment)
        assertNull(observe(Scene(8),motion).alignment)
        val scene = Scene(9)
        val lock = checkPose(scene,observe(scene,motion))
        assertFalse(lock.gyro)
        assertFalse(lock.gravity)
        assertNull(tracker.observe(TablePhoto(scene.info.copy(timestampNs=11*step),scene.pixels()),scene.lens).alignment)
    }

    @Test
    fun rapidSpinWrongGravityAndConflictingTurnWithdrawTheOverlay() {
        for (i in 0..2) observe(Scene(i))
        gyro(3,3.0)
        assertEquals(AlignmentState.TOO_FAST,observe(Scene(3),motion).state)
        motion.clear()
        motion.gravity(4*step,Vec3(9.81,.0,.0))
        assertEquals(AlignmentState.INCONSISTENT,observe(Scene(4),motion).state)
        motion.clear()
        for (j in 50..60) motion.gyroscope(j*step/10,Vec3(.0,-1.6,.0))
        assertNull(observe(Scene(5),motion).alignment)
        assertEquals(AlignmentState.INCONSISTENT,observe(Scene(6),motion).state)
    }

    @Test
    fun croppedTableRequiresLensAndPocketChecksAndNeverBecomesAFrozenQuad() {
        val unknown = LiveTableTracker(table, RailBand(44.0,42.0))
        for (i in 0..2) {
            val scene = Scene(i,height=252)
            val pixels = scene.pixels()
            val photo = TablePhoto(scene.info,pixels)
            assertEquals(AlignmentState.FIND_TABLE,unknown.observe(photo).state)
            val result = observe(scene,pixels=pixels)
            if (i == 2) {
                val lock = checkPose(scene,result)
                assertEquals(3,lock.edges)
                assertTrue(lock.bedCorners.isEmpty())
            }
        }
    }

    @Test
    fun separatedInnerPocketLipsCannotInventTheMissingFourthRail() {
        for (i in 0..7) {
            val scene = Scene(i,x=520.0+i*18,y=3730.0,height=340)
            assertTrue(scene.project(ModelPoint(630.0,2584.0,42.0)).yPx > scene.info.heightPx)
            val hit = tracker.observe(TablePhoto(scene.info,scene.pixels()))
            hit.alignment?.let { lock ->
                assertEquals(3,lock.edges)
                assertNull(lock.calibrationFor(table,scene.info))
            }
        }
    }

    @Test
    fun pureLateralSlideWithTheSameQuantizedFarRailCannotEstablishUnknownDepth() {
        for (i in 0..12) {
            val scene = Scene(i,x=520.0+i*18,height=340)
            assertNull(tracker.observe(TablePhoto(scene.info,scene.pixels())).alignment)
        }
    }

    @Test
    fun scatteredPrintedSymbolsAcrossTheClothCannotStandInForAnOffscreenRail() {
        for (count in listOf(6,8)) {
            val scene = Scene(0,height=340)
            val pixels = scene.pixels()
            for (i in 0 until count) for (y in 332 until 340) {
                val at = y*800+100+i*(600/(count-1))
                pixels.fill(0xff27141e.toInt(),at,at+13)
            }
            val cloth = LiveRails.find(TablePhoto(scene.info,pixels))
                .single { it.tone == ClothAssist.clothTone(green) }
            assertEquals(3,cloth.edges.size)
            assertTrue(cloth.edges.none { it.normal.y < -.98 })
        }
    }

    @Test
    fun aThinEdgeBetweenGridRowsIsMeasuredAgainButMissingPocketsStayMissing() {
        var previous: TableAlignment? = null
        for (i in 0..2) previous = observe(Scene(i)).alignment
        val segment = assertNotNull(previous).segment
        for (i in 3..6) {
            val scene = Scene(i,x=630.0+25*(i-2))
            val data = scene.pixels(pockets=i<6)
            // 远库上沿恰好在第 190 行，旁桌的同色台布与它之间仅留两行深色。
            // 粗网格正好跳过这两行，必须重新量线，不能直接画上一帧的位置。
            val row = (0 until 600).first { data[it*800+400] == green }
            assertEquals(190,row)
            data.fill(green,0,(row-2)*800)
            val result = observe(scene,pixels=data)
            if (i == 6) assertNull(result.alignment)
            else {
                val lock = checkPose(scene,result)
                assertSame(segment,lock.segment)
                assertEquals(4,lock.edges)
                assertEquals(scene.lens,lock.camera.optics)
            }
        }
    }

    @Test
    fun repeatedPartialFrameWithSmallExposureChangesAddsNoPerspective() {
        val sample = Scene(0,x=512.0,height=340,turn=.06).pixels()
        for (i in 0..15) {
            val info = FrameInfo(i*step,800,340)
            val pixels = IntArray(sample.size) { sample[it] + ((i%4)*0x010101) }
            assertNull(tracker.observe(TablePhoto(info,pixels)).alignment)
        }
    }

    @Test
    fun threeRailsCanRecoverScaleFromMovingViewsOnlyWhenThePocketsAgree() {
        val unknown = LiveTableTracker(table, RailBand(44.0,42.0))
        val obscured = LiveTableTracker(table, RailBand(44.0,42.0))
        var last: TableAlignment? = null
        for (i in 0..12) {
            val scene = Scene(i,x=520.0+i*18,y=3700.0-i*12,height=340)
            val image = scene.pixels()
            val result = unknown.observe(TablePhoto(scene.info,image))
            if (i < 6) assertNull(result.alignment)
            else {
                last = checkPose(scene,result)
                assertEquals(3,last.edges)
                assertEquals(640.0,last.camera.optics.fxPx,14.0)
                assertNull(last.calibrationFor(table,scene.info))
            }
            // 一只中袋在画内却没有缺口，不能用另一只单独补出焦距。
            val middle = scene.project(ModelPoint(-30.0,1270.0,42.0))
            val plain = scene.pixels(pockets=false)
            for (y in 0 until scene.info.heightPx) for (x in 0 until scene.info.widthPx) {
                if (abs(x-middle.xPx)<34 && abs(y-middle.yPx)<26) image[y*800+x] = plain[y*800+x]
            }
            assertNull(obscured.observe(TablePhoto(scene.info,image)).alignment)
        }
        val segment = assertNotNull(last).segment
        for (i in 13..16) {
            val scene = Scene(i,x=736.0,height=340,y=4100.0)
            val result = unknown.observe(TablePhoto(scene.info,scene.pixels()))
            if (i == 13) assertNull(result.alignment)
            if (i == 16) {
                val lock = assertNotNull(result.alignment)
                assertEquals(4,lock.edges)
                assertNotSame(segment,lock.segment)
            }
        }
    }

    @Test
    fun bothMiddlePocketsConstrainDepthAsTheFarRailCrossesPixelRows() {
        for (i in 0..12) {
            for (j in max(0,i*10-9)..i*10) motion.gyroscope(j*step/10,Vec3(.0,.0,.0))
            val scene = Scene(i,x=690.0,y=3680.0+i*3,height=252)
            motion.gravity(i*step,scene.gravity)
            val result = observe(scene,motion)
            if (i < 2) continue
            val lock = checkPose(scene,result)
            assertTrue(lock.gyro && lock.gravity)
            assertEquals(3,lock.edges)
            assertEquals(CameraMove.STILL,lock.movement)
            assertTrue(lock.bedCorners.isEmpty())
        }
    }

    @Test
    fun aBriefMissCanReuseScaleButNotAnOldAlignmentAndAChangedLensCannot() {
        fun read(i: Int, missing: Boolean = false, replacement: Boolean = false): AlignmentResult {
            val scene = Scene(i,x=675.0,y=if (i < 3) 3700.0 else 3210.0)
            return tracker.observe(
                TablePhoto(scene.info,if (missing) IntArray(800*600) { green } else scene.pixels()),
                if (replacement) scene.lens else null,nominalLens=replacement,
            )
        }
        read(0)
        read(1)
        val first = assertNotNull(read(2).alignment)
        assertEquals(AlignmentState.FIND_TABLE,read(3,missing=true).state)
        assertEquals(AlignmentState.STABILIZING,read(4).state)
        assertNull(read(5).alignment)
        val near = checkPose(Scene(6,x=675.0,y=3210.0),read(6))
        assertNotSame(first.segment,near.segment)
        assertEquals(3,near.edges)
        assertTrue(near.bedCorners.isEmpty())
        assertEquals(AlignmentState.FIND_TABLE,read(7,replacement=true).state)
        assertEquals(AlignmentState.FIND_TABLE,read(8).state)
    }

    @Test
    fun shortPartialInterruptionOnlyKeepsScaleAndNeedsNewEvidence() {
        fun frame(i: Int, empty: Boolean = false, distance: Double = 3700.0-i*12.0): AlignmentResult {
            val scene = Scene(i,x=520.0+i*18,y=distance,height=340)
            return tracker.observe(TablePhoto(scene.info,if (empty) IntArray(800*340) { green } else scene.pixels()))
        }
        for (i in 0..6) assertNull(frame(i,empty=i==3).alignment)
        val a = assertNotNull(frame(7).alignment)
        assertEquals(3,a.edges)
        assertNull(frame(8,empty=true).alignment)
        assertEquals(AlignmentState.STABILIZING,frame(9).state)
        assertNull(frame(10).alignment)
        val b = assertNotNull(frame(11).alignment)
        assertNotSame(a.segment,b.segment)
        assertTrue(b.bedCorners.isEmpty())
        for (i in 12..14) assertNull(frame(i,empty=true).alignment)
        assertNull(frame(15).alignment)
        assertNull(frame(16).alignment)
        assertNull(frame(17).alignment)
    }

    @Test
    fun incompleteThreeRailScaleCannotBridgeAProlongedBlindInterval() {
        // 一共收到了六组焦距，前三组和后三组间的空白超出允许间隔。
        for (i in 0..7) {
            val scene = Scene(i,x=520.0+i*18,y=3700.0-i*12,height=340)
            val pixels = if (i in 3..4) IntArray(800*340) { green } else scene.pixels()
            val result = tracker.observe(TablePhoto(scene.info,pixels))
            assertEquals(AlignmentState.FIND_TABLE,result.state)
        }
    }

    @Test
    fun anExpiredScaleCannotStartThreeEdgeTrackingAfterAnInterruption() {
        for (i in 0..2) {
            val scene = Scene(i,x=675.0)
            val result = tracker.observe(TablePhoto(scene.info,scene.pixels()))
            if (i == 2) assertNotNull(result.alignment)
        }
        for (i in 3..15) {
            val scene = Scene(i)
            assertNull(tracker.observe(TablePhoto(scene.info,IntArray(800*600) { green })).alignment)
        }
        val near = Scene(16,x=675.0,y=3210.0)
        assertEquals(AlignmentState.FIND_TABLE,tracker.observe(TablePhoto(near.info,near.pixels())).state)
    }

    @Test
    fun longVisibilityExtendsOnlyTheScaleAndNoShutterMayUseThreeEdges() {
        for (i in 0..6) {
            val scene = Scene(i,x=675.0)
            tracker.observe(TablePhoto(scene.info,scene.pixels()))
        }
        fun gap(range: IntRange) {
            val blank = IntArray(800*600) { green }
            for (i in range) assertNull(tracker.observe(TablePhoto(Scene(i).info,blank)).alignment)
        }
        gap(7..24)
        for (i in 25..27) {
            val near = Scene(i,x=675.0,y=3210.0)
            val hit = tracker.observe(TablePhoto(near.info,near.pixels()))
            if (i < 27) assertNull(hit.alignment)
            else {
                val lock = checkPose(near,hit)
                assertNull(lock.calibrationFor(table,near.info))
                assertTrue(lock.pockets >= 3)
            }
        }
        gap(28..86)
        val expired = Scene(87,x=675.0,y=3210.0)
        assertEquals(AlignmentState.FIND_TABLE,tracker.observe(TablePhoto(expired.info,expired.pixels())).state)
    }

    @Test
    fun exactExposureCarriesOffCentreOpticsToTheFullSizeShutter() {
        val scene = Scene(3)
        val info = scene.info
        val lens = scene.lens.copy(fxPx=633.0,cxPx=414.0,cyPx=285.0)
        val pose = PoseCamera.known(lens,scene.eye,Vec3(1.0,.0,.0),Vec3(.0,sin(.42),-cos(.42)))
        val corners = listOf(PocketId.TOP_LEFT,PocketId.TOP_RIGHT,PocketId.BOTTOM_RIGHT,PocketId.BOTTOM_LEFT)
            .map { assertNotNull(pose.project(it.anchor(table.widthMm,table.heightMm).atHeight(.0))) }
        val alignment = TableAlignment(pose,emptyList(),4,6,false,false,CameraMove.STILL,null,corners,Any(),24,table)
        val big = info.copy(widthPx=1920,heightPx=1440)
        val shutter = assertNotNull(alignment.calibrationFor(table,big))
        assertTrue((assertNotNull(shutter.eye())-pose.eye).length < 1e-6)
        val at = TablePoint(195.0,2270.0)
        val hit = assertNotNull(pose.project(at.atHeight(table.ballDiameterMm/2)))
        assertTrue(assertNotNull(shutter.ballAt(ImagePoint(hit.xPx*2.4,hit.yPx*2.4))).distanceTo(at) < 1e-6)
        assertNull(alignment.calibrationFor(table,big.copy(timestampNs=0)))
        assertNull(alignment.calibrationFor(table,big.copy(heightPx=1080)))
        assertNull(alignment.calibrationFor(TableProfiles.HUACAI.table,big))
    }

    @Test
    fun inferredFocalLengthAndFourDisplayRotationsKeepTheSamePhysicalLocation() {
        for (quarter in 0..3) {
            val follow = LiveTableTracker(table, RailBand(44.0,42.0))
            for (i in 1..3) {
                val scene = Scene(i,x=675.0)
                val raw = scene.pixels()
                val crop = FrameCrop(0,0,800,600,quarter*90)
                val info = FrameInfo(i*step,crop.uprightWidth,crop.uprightHeight)
                val rotated = IntArray(raw.size) { j ->
                    val p = crop.raw(ImagePoint(j%info.widthPx+.5,j/info.widthPx+.5))
                    raw[p.yPx.toInt()*800+p.xPx.toInt()]
                }
                val result = follow.observe(TablePhoto(info,rotated))
                if (i < 3) continue
                val lock = assertNotNull(result.alignment,"$quarter ${result.state}")
                assertTrue((lock.camera.eye-scene.eye).length < 50)
                val point = ModelPoint(870.0,1710.0,28.575)
                val p = assertNotNull(lock.camera.project(point))
                val expected = crop.rotate(scene.project(point))
                assertTrue(hypot(p.xPx-expected.xPx,p.yPx-expected.yPx) < 3.0)
            }
        }
    }

    @Test
    fun gravityAndInterFrameSpinAreUsedToRefineVisionWithoutGrantingIdentity() {
        val visual = LiveTableTracker(table, RailBand(44.0,42.0))
        gyro(4,.012)
        for (i in 1..4) {
            val scene = Scene(i)
            val a = observe(scene,motion)
            val b = visual.observe(TablePhoto(scene.info,scene.pixels()),scene.lens)
            if (i < 3) continue
            val fused = checkPose(scene,a)
            assertTrue(fused.gyro)
            assertFalse(fused.gravity)
            val bare = checkPose(scene,b)
            assertTrue(fused.camera.orientationError(bare.camera) > 1e-6)
            assertEquals(CameraMove.STILL,fused.movement)
        }
    }

    @Test
    fun plainRectanglesAndTwoDesksDoNotLock() {
        for (i in 0..3) {
            val scene = Scene(i)
            val pixels = scene.pixels(pockets=false)
            assertNull(observe(scene,pixels=pixels).alignment)
        }
        for (i in 4..7) {
            val scene = Scene(i)
            val pixels = scene.pixels()
            val pair = IntArray(1600*600) {
                val col = it%1600
                if (col in 799..800) wood else pixels[it/1600*800+col%800]
            }
            val info = scene.info.copy(widthPx=1600)
            val hit = tracker.observe(TablePhoto(info,pair),scene.lens.copy(info=info))
            assertNull(hit.alignment)
        }
    }

    @Test
    fun cameraAxesInterpolationAndDropoutsAreExplicit() {
        val rate = Vec3(1.0,.5,.2)
        for (i in 0..4) motion.gyroscope(i*20_000_000L,rate)
        val expected = listOf(Vec3(1.0,-.5,-.2),Vec3(.5,1.0,-.2),Vec3(-1.0,.5,-.2),Vec3(-.5,-1.0,-.2))
        for (i in 0..3) {
            val v = assertNotNull(motion.read(5_000_000L,75_000_000L,i*90).turn)
            assertTrue((v-expected[i]*.07).length < 1e-10)
        }
        assertNull(motion.read(0,95_000_000L,0).turn)
        motion.gyroscope(135_000_000L,rate)
        assertNull(motion.read(20_000_000L,125_000_000L,0).turn)
        motion.clear()
        assertNull(motion.read(0,20_000_000L,0).turn)
    }
}
