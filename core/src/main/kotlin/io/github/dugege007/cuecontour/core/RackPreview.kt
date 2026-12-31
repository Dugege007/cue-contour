package io.github.dugege007.cuecontour.core

import kotlin.math.*

/**
 * 开球前相接的球常被分成一个色块。只用分开看到的两端提出三角摆法，逐球检查
 * 没被前排挡住的弧。结果只有提示用的像素中心，不能作为球位观测、类别或投票。
 */
internal class RackPreview private constructor(
    private val ends: Set<String>, private val points: List<TablePoint>,
) {
    private class Disk(val at: ImagePoint, val r: Double) {
        fun contains(x: Double, y: Double): Boolean {
            val dx = at.xPx-x
            val dy = at.yPx-y
            return dx*dx+dy*dy < r*r*1.03
        }
    }

    private fun check(
        photo: TablePhoto, camera: CameraCalibration, felt: Cloth, visible: List<LiveBall>,
    ): List<ImagePoint>? {
        // 两端都须由当前图像再次检出。只借共同的小幅偏移校正本帧显示，不能反写台面。
        val shifts = ends.map { id ->
            val dot = visible.singleOrNull { it.evidence.ball.id == id } ?: return null
            val p = camera.ballPixel(dot.evidence.ball.center)
            Vec(dot.image.xPx-p.xPx,dot.image.yPx-p.yPx)
        }
        if ((shifts.first()-shifts.last()).length > camera.radiusPx(points.first())*.35) return null
        val delta = (shifts.first()+shifts.last())*.5
        val disks = points.map { p ->
            val r = camera.radiusPx(p)
            val projected = camera.ballPixel(p)
            val at = ImagePoint(projected.xPx+delta.x,projected.yPx+delta.y)
            if (r !in 5.0..80.0 || at.xPx !in r*1.7..photo.info.widthPx-r*1.7 ||
                at.yPx !in r*1.7..photo.info.heightPx-r*1.7) return null
            Disk(at,r)
        }
        // 只有一排、另一侧为空或已经散开时先快速排除。
        if (disks.count { !felt.background(photo.pixel(it.at.xPx.toInt(),it.at.yPx.toInt())) } < 13) return null
        var outer = 0
        var background = 0
        val supported = mutableListOf<Int>()
        for ((i,ball) in disks.withIndex()) {
            var inside = 0
            var exposed = 0
            var strong = 0
            for (axis in axes) {
                val dx = axis.x*ball.r
                val dy = axis.y*ball.r
                fun color(t: Double) = photo.pixel(floor(ball.at.xPx+dx*t).toInt(),floor(ball.at.yPx+dy*t).toInt())
                if (!felt.background(color(.55))) inside++
                val x = ball.at.xPx+dx
                val y = ball.at.yPx+dy
                // 球径随深度反比缩放，更近的球挡住的部分不应要求看到轮廓。
                if (disks.any { it.r > ball.r*1.013 && it.contains(x,y) }) continue
                exposed++
                val near = color(.80)
                val far = color(1.20)
                if (channelDifference(near,far) > 65 && !felt.background(near)) strong++
                if (disks.none { it !== ball && it.contains(x+dx*.54,y+dy*.54) }) {
                    outer++
                    if (felt.background(color(1.54))) background++
                }
            }
            if (inside >= 16 && strong >= 4 && strong >= exposed*.45) supported += i
        }
        // 顶球、整体轮廓和多数独立圆弧需要同时成立。不补齐无轮廓的遮挡球。
        if (outer < 32 || background < outer*.70 || supported.size < 12 || 14 !in supported) return null
        return supported.filter { i ->
            visible.none { it.evidence.ball.center.distanceTo(points[i]) < camera.table.ballDiameterMm*.72 }
        }.map { disks[it].at }
    }

    companion object {
        private val axes = List(24) { i -> Vec(cos(i*PI/12),sin(i*PI/12)) }

        fun propose(table: TableSpec, known: List<BallEvidence>): List<RackPreview> = buildList {
            if (known.size !in 2..6) return@buildList
            val d = table.ballDiameterMm
            for (i in known.indices) for (j in 0 until i) {
                val a = known[i].ball
                val b = known[j].ball
                val span = b.center-a.center
                if (span.length/d !in 3.68..4.32) continue
                for (side in listOf(-1,1)) {
                    val rise = span.unit.right*(side*d*sqrt(.75))
                    val points = buildList {
                        for (row in 0..4) for (col in 0 until 5-row) {
                            add(a.center+span*((col+row*.5)/4)+rise*row.toDouble())
                        }
                    }
                    if (points.any { it.xMm !in d..table.widthMm-d || it.yMm !in d..table.heightMm-d }) continue
                    add(RackPreview(setOf(a.id,b.id),points))
                }
            }
        }

        fun hints(
            proposals: List<RackPreview>, photo: TablePhoto, camera: CameraCalibration,
            felt: Cloth, visible: List<LiveBall>,
        ): List<ImagePoint> = proposals.mapNotNull { it.check(photo,camera,felt,visible) }.singleOrNull().orEmpty()
    }
}
