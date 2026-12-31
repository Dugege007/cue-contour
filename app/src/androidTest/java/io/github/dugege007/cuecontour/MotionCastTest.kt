package io.github.dugege007.cuecontour

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dugege007.cuecontour.core.*
import io.github.dugege007.cuecontour.ui.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** 受控逐球测量。已知移动轨迹只构造输入与独立预期，不接触普通相机。 */
@RunWith(AndroidJUnit4::class)
class MotionCastTest {
    private val key = ScanKey("local", 1, 1)
    private val table = Practice.table
    private val d = table.ballDiameterMm
    private val step = 20_000_000L

    private fun motion(
        id: String, stamp: Long, phase: MotionPhase, p: TablePoint, before: TablePoint? = null,
        segment: Long = 1, source: ScanKey = key,
    ) = BallMotion(id, segment, phase, buildList {
        if (before != null) add(MotionPoint(stamp - step, before, .0))
        add(MotionPoint(stamp, p, .0))
    }, source = source)

    private fun position(i: Int) = TablePoint(330.0 + d * i / 10, 1300.0)

    @Test
    fun fourDiametersGiveElevenAnchorsAndNoIdleOrRepeatedEmissions() {
        val trail = MotionTrail(key, table, setOf("w", "x"))
        val all = mutableListOf<SmokePoint>()
        for (i in 0..40) {
            val now = step * i
            val input = listOf(
                motion("w", now, if (i == 0) MotionPhase.STARTED else MotionPhase.MOVING,
                    position(i), if (i == 0) null else position(i - 1)),
                motion("x", now, MotionPhase.STILL, TablePoint(900.0, 1550.0), segment = 2),
            )
            all += trail.sample(now, input)
            assertTrue(trail.sample(now, input).isEmpty())
            assertTrue(trail.remaining(now).size <= 8)
        }
        assertEquals(11, all.size)
        all.forEachIndexed { index, puff ->
            assertEquals("w", puff.id)
            assertEquals(330.0 + (index + 1) * d * .35, puff.center.xMm, 1e-6)
            assertEquals(1300.0, puff.center.yMm, 1e-6)
        }
        val last = all.last()
        for ((i, phase) in listOf(MotionPhase.STOPPING, MotionPhase.STOPPED, MotionPhase.STILL).withIndex()) {
            val now = (41 + i) * step
            assertTrue(trail.sample(now, listOf(motion("w", now, phase, position(40)))).isEmpty())
        }
        assertEquals(1, trail.remaining(last.bornNs + SmokePoint.LIFE_NS - 1).size)
        assertTrue(trail.remaining(last.bornNs + SmokePoint.LIFE_NS).isEmpty())
    }

    @Test
    fun discontinuitiesAreLocalAndBothParticleBudgetsAreBounded() {
        val ids = (0..15).map { "b$it" }.toSet()
        val trail = MotionTrail(key, table, ids)
        for (i in 0..5) {
            val now = step * i
            trail.sample(now, ids.mapIndexed { k, id ->
                fun at(n: Int) = TablePoint(200.0 + d * n, 350.0 + k * 95.0)
                motion(id, now, if (i == 0) MotionPhase.STARTED else MotionPhase.MOVING,
                    at(i), if (i == 0) null else at(i - 1), k.toLong() + 1)
            })
            val live = trail.remaining(now)
            assertTrue(live.size <= 32)
            assertTrue(live.groupingBy { it.id }.eachCount().values.all { it <= 8 })
        }
        val live = trail.remaining(5 * step)
        assertEquals(32, live.size)
        val a = live.first().id
        val b = live.first { it.id != a }.id
        val next = 6 * step
        val segment = live.first { it.id == b }.segment
        trail.sample(next, listOf(
            BallMotion(a, 1, MotionPhase.LOST, emptyList(), source = key),
            motion(b, next, MotionPhase.STOPPING, position(30), segment = segment),
        ))
        assertTrue(trail.remaining(next).isNotEmpty())
        assertTrue(trail.remaining(next).all { it.id == b })
        assertTrue(trail.sample(next + step, listOf(
            motion(b, next + step, MotionPhase.MOVING, position(80), position(30), segment + 20),
        )).isEmpty())
        assertTrue(trail.remaining(next + step).isEmpty())
    }

    @Test
    fun frameRateDoesNotDefineEmissionIntervals() {
        for (count in listOf(10, 20, 40, 80)) {
            val trail = MotionTrail(key, table, setOf("x"))
            val interval = 800_000_000L / count
            val anchors = mutableListOf<SmokePoint>()
            fun at(i: Int) = MotionPoint(i * interval, TablePoint(300.0, 450.0 + 4 * d * i / count), .0)
            for (i in 0..count) {
                val phase = if (i == 0) MotionPhase.STARTED else MotionPhase.MOVING
                val path = if (i == 0) listOf(at(i)) else listOf(at(i - 1), at(i))
                anchors += trail.sample(i * interval, listOf(BallMotion("x", 1, phase, path, source = key)))
            }
            assertEquals(11, anchors.size)
            for ((i, puff) in anchors.withIndex()) {
                assertEquals((i + 1) * 70_000_000L, puff.bornNs)
                assertEquals(450.0 + d * .35 * (i + 1), puff.center.yMm, 1e-6)
            }
        }
    }

    @Test
    fun reboundUsesTwoMeasuredLegsAndReacquisitionStartsEmpty() {
        val trail = MotionTrail(key, table, setOf("w"))
        val a = TablePoint(210.0, 250.0)
        val b = TablePoint(210.0 + .5 * d, 250.0)
        val c = TablePoint(210.0 + .5 * d, 250.0 + .5 * d)
        assertTrue(trail.sample(0, listOf(motion("w", 0, MotionPhase.STARTED, a))).isEmpty())
        val first = trail.sample(step, listOf(motion("w", step, MotionPhase.MOVING, b, a))).single()
        assertEquals(210.0 + .35 * d, first.center.xMm, 1e-6)
        val second = trail.sample(step * 2, listOf(motion("w", 2 * step, MotionPhase.MOVING, c, b))).single()
        assertEquals(b.xMm, second.center.xMm, 1e-6)
        assertEquals(250.0 + .2 * d, second.center.yMm, 1e-6)
        trail.sample(step * 3, listOf(motion("w", 3 * step, MotionPhase.MOVING, b, c,
            source = ScanKey("other", 1, 1))))
        assertTrue(trail.remaining(3 * step).isEmpty())
        assertTrue(trail.sample(step * 4, listOf(motion("w", 4 * step, MotionPhase.MOVING, a, b))).isEmpty())
        assertTrue(trail.sample(step * 10, listOf(motion("w", 10 * step, MotionPhase.MOVING, b, a))).isEmpty())
    }

    @Test
    fun controlledFixedAndFollowingCameraProjectSmokeAtClothHeightOnly() {
        for (following in listOf(false, true)) {
            val scene = MeasuredPreview()
            val lease = scene.start()
            val cast = MotionCast(key, table, mapOf("w" to 0, "x" to 9))
            var shown = 0
            var born = 0
            for (i in -1..40) {
                scene.advance()
                val shift = if (following) position(i).xMm - position(20).xMm else .0
                // 独立针孔公式，横向追拍时保持运动球球心的图像位置不变。
                fun project(p: TablePoint, z: Double): ImagePoint {
                    val y = p.yMm - 1270
                    val depth = 2600 - y * .8 - z * .6
                    return ImagePoint(320 + 660 * (p.xMm - 630 - shift) / depth, 360 + 660 * (.6 * y - .8 * z) / depth)
                }
                fun anchor(p: TablePoint) = PoseAnchor(scene.info, p.atHeight(.0), project(p, .0))
                val samples = listOf(TablePoint(.0, 330.0), TablePoint(1260.0, 330.0),
                    TablePoint(.0, 2100.0), TablePoint(1260.0, 2100.0),
                    TablePoint(315.0, .0), TablePoint(945.0, 2540.0))
                val solved = lease.solve(scene.ticket, scene.k, samples.map(::anchor),
                    table.pockets.values.map { anchor(it.entry) }, scene.now)
                val frame = lease.display(scene.ticket, solved, scene.screen(), scene.now, oriented = true)
                if (i < 0) continue
                val now = scene.now
                val tracks = listOf(
                    motion("w", now, if (i == 0) MotionPhase.STARTED else MotionPhase.MOVING,
                        position(i), if (i == 0) null else position(i - 1)),
                    motion("x", now, MotionPhase.STILL, TablePoint(950.0, 1250.0), segment = 2),
                )
                var covered = false
                born += cast.accept(requireNotNull(frame), tracks, now) { id, _, _ -> id != null || !covered }.size
                val faces = cast.faces(now)
                val white = faces.single { it.role == 0 }
                val expected = project(position(i), d / 2)
                assertEquals(expected.xPx, white.at.x.toDouble(), 2.0)
                assertEquals(expected.yPx, white.at.y.toDouble(), 2.0)
                val clouds = cast.clouds(now)
                for (puff in clouds) {
                    shown++
                    val number = (puff.source.bornNs - (now - i * step)) / (step * 3.5)
                    val truth = project(TablePoint(330.0 + kotlin.math.round(number) * .35 * d, 1300.0), .0)
                    assertEquals(truth.xPx, puff.at.x.toDouble(), 2.0)
                    assertEquals(truth.yPx, puff.at.y.toDouble(), 2.0)
                }
                if (i == 40) {
                    val bitmap = ImageBitmap(640, 720)
                    CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(bitmap), Size(640f, 720f)) {
                        cast.draw(this, now, CastMode.PARTY, reducedMotion = false)
                    }
                    val pixels = IntArray(640 * 720)
                    bitmap.asAndroidBitmap().getPixels(pixels, 0, 640, 0, 0, 640, 720)
                    assertTrue(pixels.any { it != 0 })
                    assertTrue(clouds.isNotEmpty())
                }
                covered = true
                assertTrue(cast.clouds(now).isEmpty())
                covered = false
                assertEquals(clouds, cast.clouds(now))
            }
            assertEquals(11, born)
            assertTrue(shown > 0)
            cast.close()
            assertTrue(cast.clouds(scene.now).isEmpty())
            assertTrue(cast.faces(scene.now).isEmpty())
        }
    }
}
