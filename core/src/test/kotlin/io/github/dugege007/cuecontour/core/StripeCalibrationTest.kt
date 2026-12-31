package io.github.dugege007.cuecontour.core

import kotlin.math.hypot
import kotlin.test.*

class StripeCalibrationTest {
    @Test
    fun invalidProfilesFallBackAndTheBoundaryStaysStrict() {
        val standard = StripeCalibration.DEFAULT
        assertEquals(23, standard.whitePercent)
        for (bad in listOf("", "23", "cuecontour-stripe-v2 23", "cuecontour-stripe-v1 16",
            "cuecontour-stripe-v1 31", "cuecontour-stripe-v1 21\nextra", "cuecontour-stripe-v1 020")) {
            assertNull(StripeCalibration.parse(bad))
        }
        assertEquals(23, StripeCalibration.parse("cuecontour-stripe-v1 23\r\n")?.whitePercent)
        for (count in 9..500) for (white in 0..count) {
            val expected = if (white > count * .23) BallKind.STRIPE else BallKind.SOLID
            assertEquals(expected, standard.classify(white, count))
        }
        for (percent in 17..30) {
            val profile = requireNotNull(StripeCalibration.parse("cuecontour-stripe-v1 $percent"))
            assertEquals(BallKind.SOLID, profile.classify(percent - 1, 100))
            assertEquals(BallKind.SOLID, profile.classify(percent, 100))
            assertEquals(BallKind.STRIPE, profile.classify(percent + 1, 100))
        }
        assertEquals(BallKind.SOLID, standard.classify(23, 100))
        assertEquals(BallKind.STRIPE, standard.classify(24, 100))
    }

    @Test
    fun calibrationChangesOnlyTheAmbiguousColorBallThroughDetectionAndMasking() {
        val frame = FrameInfo(1, 720, 1280)
        val corners = listOf(ImagePoint(45.0, 5.0), ImagePoint(675.0, 5.0),
            ImagePoint(675.0, 1275.0), ImagePoint(45.0, 1275.0))
        val camera = CameraCalibration.fit(Practice.table, frame, corners)
        val pixels = IntArray(720 * 1280) { 0xff248c58.toInt() }
        for ((i, color) in listOf(-1, 0xff141316.toInt(), 0xfffa3724.toInt()).withIndex()) {
            val x = 160 + i * 200
            for (dx in -14..14) for (dy in -14..14)
                if (hypot(dx.toDouble(), dy.toDouble()) <= 14)
                    pixels[(640 + dy) * 720 + x + dx] = if (i == 2 && dx > 5) -1 else color
        }
        fun seen(photo: TablePhoto) = ClothAssist.locate(photo, camera).sortedBy { it.center.xMm }
        val original = seen(TablePhoto(frame, pixels))
        assertEquals(3, original.size)
        val profiles = listOf(17, 30).map { value ->
            val calibration = requireNotNull(StripeCalibration.parse("cuecontour-stripe-v1 $value"))
            seen(TablePhoto(frame, pixels, calibration))
        }
        for (balls in profiles) {
            assertEquals(original.map { it.center }, balls.map { it.center })
            assertEquals(original.take(2), balls.take(2))
        }
        assertEquals(BallKind.STRIPE, profiles.first().last().observation.kind)
        assertEquals(BallKind.SOLID, profiles.last().last().observation.kind)
    }
}
