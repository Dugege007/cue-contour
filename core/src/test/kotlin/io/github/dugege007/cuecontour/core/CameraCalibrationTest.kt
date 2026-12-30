package io.github.dugege007.cuecontour.core

import kotlin.math.*
import kotlin.test.*

class CameraCalibrationTest {
    private val table = Practice.table
    private val info = FrameInfo(50, 1920, 1080)
    private val pitch = PI / 3
    private val focal = 1200.0

    // 独立针孔真值。相机朝桌心倾斜 60°，不使用被测的平面矩阵构造输入。
    private fun pin(p: TablePoint, z: Double = 0.0): ImagePoint {
        val x = p.xMm - 630.0
        val y = p.yMm - 1270.0
        val depth = 3200.0 - y * sin(pitch) - z * cos(pitch)
        return ImagePoint(960 + focal * x / depth, 540 + focal * (y * cos(pitch) - z * sin(pitch)) / depth)
    }
    private val vertices = listOf(TablePoint(0.0, 0.0), TablePoint(1260.0, 0.0),
        TablePoint(1260.0, 2540.0), TablePoint(0.0, 2540.0))
    private val points = vertices.map { pin(it) }

    @Test
    fun pinchKeepsFocusAndConstrainedPanCanReturnToFit() {
        val fit = FitFrame(1920, 1080, 960, 640)
        val focus = ImagePoint(360.0, 420.0)
        val moved = ImagePoint(345.0, 395.0)
        val close = fit.transform(focus, moved, 3.0)
        assertEquals(fit.image(focus), close.image(moved))
        val edge = close.transform(moved, ImagePoint(50000.0, -50000.0), 7.0)
        assertEquals(8.0, edge.zoom)
        assertEquals(0.0, edge.left)
        assertEquals(640.0 - 1080 * edge.scale, edge.top)
        assertEquals(fit.image(focus), edge.transform(moved, focus, .01).image(focus))
        assertFailsWith<IllegalArgumentException> { FitFrame(100, 100, 100, 100, Double.NaN) }
    }

    @Test
    fun inverseHeightUsesIndependentCameraNotClothIntersection() {
        val auto = CameraCalibration.fit(table, info, points)
        assertEquals(CameraCalibration.Optics.VANISHING_POINTS, auto.optics)
        assertEquals(focal, auto.focalPx, 1e-5)
        for (camera in listOf(auto, CameraCalibration.fit(table, info, points, focal))) {
            for (x in 1..10) for (y in 1..20) {
                val p = TablePoint(x * 110.0, y * 120.0)
                val center = pin(p, 28.575)
                val reconstructed = assertNotNull(camera.ballAt(center))
                assertTrue(reconstructed.distanceTo(p) < 1e-6)
                val cloth = assertNotNull(camera.unproject(center))
                assertTrue(cloth.distanceTo(p) > 20)
                assertEquals(center.yPx, camera.ballPixel(p).yPx, 1e-7)
                assertEquals(center.xPx, camera.ballPixel(p).xPx, 1e-7)
                assertTrue(camera.radiusPx(p) in 7.0..17.0)
            }
        }
    }

    @Test
    fun rejectCrossedCroppedRepeatedIncorrectScaleOrTinyQuads() {
        val (a, b, c, d) = points
        val invalid = listOf(
            listOf(a, c, b, d), listOf(a, a, b, c), listOf(a, b, c),
            listOf(a.copy(xPx = -1.0), b, c, d),
            points.map { ImagePoint(it.xPx / 10, it.yPx / 10) },
            listOf(b, c, d, a),
        )
        for (corners in invalid) {
            assertFailsWith<IllegalArgumentException> { CameraCalibration.fit(table, info, corners, focal) }
        }
        val top = vertices.map { ImagePoint(120.0 + .3 * it.xMm, 60.0 + .3 * it.yMm) }
        assertEquals(CameraCalibration.Optics.APPROXIMATE, CameraCalibration.fit(table, info, top).optics)
    }

    @Test
    fun threeDimensionalMappingSurvivesRotationCropAndLetterboxing() {
        for (rotation in listOf(0, 90, 180, 270)) {
            val crop = FrameCrop(160, 7, 1920, 1080, rotation)
            val frame = FrameInfo(178, crop.uprightWidth, crop.uprightHeight)
            val display = FitFrame(frame.widthPx, frame.heightPx, 704, 611)
            fun rotate(pt: ImagePoint) = crop.rotate(ImagePoint(pt.xPx + 160, pt.yPx + 7))
            val camera = CameraCalibration.fit(table, frame, points.map(::rotate))
            val actual = TablePoint(735.0, 1170.0)
            val px = pin(actual, table.ballDiameterMm / 2)
            val view = display.screen(rotate(px))
            val p = display.image(view)
            assertEquals(px.xPx + 160, crop.raw(p).xPx, 1e-7)
            assertEquals(px.yPx + 7, crop.raw(p).yPx, 1e-7)
            assertTrue(assertNotNull(camera.ballAt(p)).distanceTo(actual) < 1e-6)
        }
    }
}
