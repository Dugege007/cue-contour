package io.github.dugege007.cuecontour.core

import kotlin.math.*
import kotlin.test.*

class PoseFitterTest {
    private val info = FrameInfo(42, 1600, 1200)
    private val k = CameraIntrinsics(info, 1234.0, 1199.0, 744.0, 554.0)
    private val table = TableProfiles.STUDY.table
    private val solver = PoseFitter(3.0)
    private val expected = ModelPoint(630.0, 4390.0, 2340.0)
    private val sample = listOf(
        .0 to 410.0, 1260.0 to 410.0, .0 to 2100.0, 1260.0 to 2100.0,
        320.0 to .0, 910.0 to .0, 320.0 to 2540.0, 910.0 to 2540.0,
    ).map { anchor(ModelPoint(it.first, it.second, .0)) }
    private val checks = table.pockets.values.map { anchor(it.entry.atHeight(.0)) }

    private fun anchor(p: ModelPoint): PoseAnchor {
        val depth = 3900 - .8 * (p.y - 1270) - .6 * p.z
        val u = 744 + 1234 * (p.x - 630) / depth
        val v = 554 + 1199 * (.6 * (p.y - 1270) - .8 * p.z) / depth
        return PoseAnchor(info, p, ImagePoint(u,v))
    }

    @Test
    fun rigidPoseAccountsForSeparateFocalLengthsPhysicalHeightAndIndependentMouths() {
        val high = listOf(anchor(ModelPoint(190.0, .0, 42.0)), anchor(ModelPoint(1260.0, 930.0, 35.0)))
        val wrong = sample.first().copy(pixel = ImagePoint(25.0, 30.0))
        val pose = assertNotNull(solver.fit(table,k,listOf(wrong) + sample.drop(1) + high,checks))
        assertEquals((1..9).toSet(), pose.inliers)
        assertTrue((pose.camera.eye - expected).length < 1e-6)
        assertTrue(pose.rmsPx < 1e-7 && pose.validationMaxPx < 1e-7)
        val ball = TablePoint(255.0,1960.0)
        for (z in listOf(.0, 28.575, 42.0)) {
            val p = ball.atHeight(z)
            val pixel = assertNotNull(pose.camera.project(p))
            val actual = anchor(p).pixel
            assertEquals(actual.xPx, pixel.xPx, 1e-7)
            assertEquals(actual.yPx, pixel.yPx, 1e-7)
            val ray = pose.camera.ray(pixel)
            assertTrue(assertNotNull(ray.plane(z)).distanceTo(ball) < 1e-7)
            assertEquals((p - expected).length - 28.575, assertNotNull(ray.sphere(p, 28.575)), 1e-7)
            assertNull(ray.sphere(p + Vec3(200.0, .0, .0), 28.575))
        }
        assertNull(pose.camera.project(expected + Vec3(.0, 80.0, 100.0)))
        assertNull(pose.camera.ray(k.normalCenter()).plane(3000.0))
    }

    @Test
    fun mismatchedMirroredDegenerateAndReusedPointsFailClosed() {
        assertNull(solver.fit(table,k,sample,checks.take(2)))
        assertNull(solver.fit(table,k,sample,checks.drop(1) + sample.first()))
        assertNull(solver.fit(table,k,sample,checks.map { it.copy(info = info.copy(timestampNs = 41)) }))
        val bad = checks.first().copy(pixel = ImagePoint(640.0,510.0))
        assertNull(solver.fit(table,k,sample,checks.drop(1) + bad))
        val line = List(7) { anchor(ModelPoint(453.0,it*260.0,.0)) }
        assertNull(solver.fit(table,k,line,checks))
        assertNull(solver.fit(table,k,sample,line))
        fun mirror(a: PoseAnchor) = a.copy(pixel = ImagePoint(2*k.cxPx - a.pixel.xPx, a.pixel.yPx))
        assertNull(solver.fit(table,k,sample.map(::mirror),checks.map(::mirror)))
        assertNull(solver.fit(table,k.copy(fxPx = k.fxPx * 1.3),sample,checks))
        assertFailsWith<IllegalArgumentException> { k.copy(fxPx = .0) }
        assertFailsWith<IllegalArgumentException> {
            PoseCamera.known(k,expected,Vec3(1.0,.0,.0),Vec3(1.0,.0,.0))
        }
    }

    private fun CameraIntrinsics.normalCenter() = ImagePoint(cxPx,cyPx)

    @Test
    fun previewIsReversibleAtRawPixelsButRejectsMarginsAndCroppedContent() {
        for (turn in listOf(0,90,180,270)) for (mirror in listOf(true,false)) for (fill in listOf(true,false)) {
            val preview = PreviewTransform(info, FrameCrop(300,220,1000,760,turn),480,900,fill,mirror)
            val p = ImagePoint(868.5,607.5)
            val touch = assertNotNull(preview.screen(p))
            val raw = assertNotNull(preview.raw(touch))
            assertEquals(p.xPx,raw.xPx,1e-8)
            assertEquals(p.yPx,raw.yPx,1e-8)
            assertNull(preview.screen(ImagePoint(265.0,550.0)))
            if (fill) assertNull(preview.screen(ImagePoint(301.0,221.0)))
            else assertNull(preview.raw(ImagePoint(12.0,10.0)))
        }
        assertFailsWith<IllegalArgumentException> {
            PreviewTransform(info,FrameCrop(2,3,1600,1200,270),640,480)
        }
    }
}
