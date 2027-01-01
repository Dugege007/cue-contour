package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** 临时球心平面解。球组也可能一起移动，所以仅辅助局部搜索和相对量测，不构造 TableAlignment。 */
internal class LocalBallPose(private val table: TableSpec) {
    private val radius = table.ballDiameterMm/2
    private var base: PoseCamera? = null
    private var start: PoseCamera? = null
    private var gyro = false
    private var measured = -1L
    private var predicted: PoseCamera? = null

    fun reset(pose: PoseCamera?) {
        base = pose
        predicted = null
        measured = pose?.optics?.info?.timestampNs ?: -1L
        start = null
    }

    fun prepare(k: CameraIntrinsics, turn: Vec3?) {
        val before = base ?: predicted?.takeIf { k.info.timestampNs-measured in 1..185_000_000L }
        gyro = turn != null
        start = if (before != null && k.info.timestampNs-before.info.timestampNs in 1..250_000_000L)
            before.predict(k,turn ?: Vec3(.0,.0,.0)) else null
        base = null
        predicted = start
    }

    fun advance(points: List<BallRelationMap.Observation>): PoseCamera? {
        base = fit(points)
        base?.let { measured = it.optics.info.timestampNs }
        return base
    }

    fun independent(points: List<BallRelationMap.Observation>, a: Long, b: Long): PoseCamera? {
        if (base == null || points.size < 7) return null
        return fit(points.filter { it.key != a && it.key != b })
    }

    private fun fit(points: List<BallRelationMap.Observation>): PoseCamera? {
        val seed = start ?: return null
        if (points.size < 5) return null
        val first = points.first().anchor
        val axis = points.maxBy { it.anchor.distanceTo(first) }.anchor-first
        if (axis.length < 6*radius || points.maxOf { abs(axis.cross(it.anchor-first)) } < 32*radius*radius)
            return null
        var pose = seed
        repeat(5) {
            val update = PoseFitter.Update(pose)
            if (gyro) update.rotation(pose.toward(seed),seed.optics.fxPx*.9)
            for (match in points) {
                val point = match.anchor.atHeight(radius)
                val measured = match.outline
                val target = measured.point
                val expected = pose.project(point) ?: return null
                val dist = target.span(expected)
                val cutoff = if (it < 2) 24.0 else 5.0
                val weight = sqrt(measured.quality/(1+(dist/cutoff).pow(2)))
                update.add(point,Vec(weight,.0),(target.xPx-expected.xPx)*weight)
                update.add(point,Vec(.0,weight),(target.yPx-expected.yPx)*weight)
            }
            pose = update.solve() ?: return null
        }
        if (pose.forward.z >= -.04 || pose.eye.z <= 2*radius ||
            pose.orientationError(seed) > (if (gyro) .066 else .22) || (pose.eye-seed.eye).length > 520) return null
        val inliers = points.count { match ->
            val point = match.anchor.atHeight(radius)
            val p = pose.project(point) ?: return@count false
            val r = pose.optics.fxPx*radius/pose.cameraPoint(point).z
            val hit = match.outline
            p.span(hit.point) < max(2.5,r*.31) && abs(hit.radius-r) < r*.20+1
        }
        if (inliers < max(5,ceil(.80*points.size).toInt())) return null
        return pose
    }
}
