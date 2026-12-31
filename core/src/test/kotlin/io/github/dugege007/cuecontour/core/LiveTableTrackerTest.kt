package io.github.dugege007.cuecontour.core

import kotlin.math.*
import kotlin.test.*

class LiveTableTrackerTest {
    private val table = TableProfiles.STUDY.table
    private val tracker = LiveTableTracker(table)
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
        val unknown = LiveTableTracker(table)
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
    fun inferredFocalLengthAndFourDisplayRotationsKeepTheSamePhysicalLocation() {
        for (quarter in 0..3) {
            val follow = LiveTableTracker(table)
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
        val visual = LiveTableTracker(table)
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
