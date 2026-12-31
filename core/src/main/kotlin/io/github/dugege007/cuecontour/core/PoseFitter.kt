package io.github.dugege007.cuecontour.core

import kotlin.math.*
import kotlin.random.Random

/** 只用已对应且独立测到的像点。不同高度保留各自的毫米值。 */
data class PoseAnchor(val info: FrameInfo, val at: ModelPoint, val pixel: ImagePoint)

class PoseFit internal constructor(
    val table: TableSpec, val camera: PoseCamera, val inliers: Set<Int>,
    val rmsPx: Double, val validationMaxPx: Double, val validationCount: Int,
)

/**
 * 多数共面的测点先求单应矩阵，然后在刚体约束下最小化多高度重投影误差。
 * 留出点只做最终拒绝，不能参与选样、剔除或优化。方向和目标身份由上游另验。
 */
class PoseFitter(private val maxErrorPx: Double) {
    init { require(maxErrorPx.isFinite() && maxErrorPx > 0) }

    fun fit(
        table: TableSpec, k: CameraIntrinsics, anchors: List<PoseAnchor>, validation: List<PoseAnchor>,
    ): PoseFit? {
        if (anchors.size !in 4..64 || validation.size !in 3..64) return null
        val all = anchors + validation
        if (all.any { it.info != k.info || !k.info.includes(it.pixel) } ||
            all.distinctBy { it.at }.size != all.size || all.distinctBy { it.pixel }.size != all.size) return null
        if (!spans(table, validation)) return null
        val plane = anchors.groupBy { it.at.z }.values.maxBy { it.size }
        if (plane.size < 4) return null
        val initial = initial(table, k, plane) ?: return null
        var camera = refine(initial, plane.filter { distance(initial, it) <= maxErrorPx * 4 }) ?: return null
        fun matches() = anchors.indices.filter { distance(camera, anchors[it]) <= maxErrorPx }
        val required = max(4, ceil(.7 * anchors.size).toInt())
        var inliers = matches()
        for (pass in 0..3) {
            if (inliers.size < required) return null
            val used = inliers.map(anchors::get)
            if (!spans(table, used)) return null
            camera = refine(camera, used) ?: return null
            val next = matches()
            if (next == inliers) break
            if (pass == 3) return null
            inliers = next
        }
        if (camera.eye.z <= table.ballDiameterMm || camera.forward.z >= 0) return null
        val maxCheck = validation.maxOf { distance(camera, it) }
        if (maxCheck > maxErrorPx) return null
        val rms = sqrt(inliers.sumOf { distance(camera, anchors[it]).pow(2) } / inliers.size)
        return PoseFit(table, camera, inliers.toSet(), rms, maxCheck, validation.size)
    }

    private fun spans(table: TableSpec, anchors: List<PoseAnchor>): Boolean {
        val p = anchors.map { Vec(it.at.x / table.widthMm, it.at.y / table.heightMm) }
        val a = p.first()
        val b = p.maxBy { (it - a).length }
        return p.maxOf { abs((b - a).cross(it - a)) } >= .08
    }

    internal fun accepts(camera: PoseCamera, point: PoseAnchor): Boolean =
        point.info == camera.info && distance(camera,point) <= maxErrorPx

    private fun distance(camera: PoseCamera, a: PoseAnchor): Double {
        val p = camera.project(a.at) ?: return Double.POSITIVE_INFINITY
        return hypot(p.xPx - a.pixel.xPx, p.yPx - a.pixel.yPx)
    }

    internal fun initial(table: TableSpec, k: CameraIntrinsics, plane: List<PoseAnchor>): PoseCamera? {
        val cx = table.widthMm / 2
        val cy = table.heightMm / 2
        val size = table.heightMm
        val z = plane.first().at.z
        val pts = plane.map { Vec((it.at.x - cx) / size, (it.at.y - cy) / size) }
        val normalized = plane.map { k.normalized(it.pixel) }
        fun solve(ids: List<Int>): DoubleArray? {
            val eq = Equations(8)
            for (i in ids) {
                val (x,y) = pts[i]
                val (u,v) = normalized[i]
                eq.add(doubleArrayOf(x,y,1.0, .0,.0,.0, -x*u,-y*u), u)
                eq.add(doubleArrayOf(.0,.0,.0, x,y,1.0, -x*v,-y*v), v)
            }
            return eq.solve()
        }
        var best = emptyList<Int>()
        var least = Double.POSITIVE_INFINITY
        fun consider(ids: List<Int>) {
            val h = solve(ids) ?: return
            var sse = .0
            val good = plane.indices.filter { i ->
                val (x,y) = pts[i]
                val d = h[6]*x + h[7]*y + 1
                if (d <= 1e-7) return@filter false
                val dx = k.fxPx * ((h[0]*x + h[1]*y + h[2]) / d - normalized[i].x)
                val dy = k.fyPx * ((h[3]*x + h[4]*y + h[5]) / d - normalized[i].y)
                val error = dx*dx + dy*dy
                if (error > maxErrorPx * maxErrorPx) return@filter false
                sse += error
                true
            }
            if (good.size > best.size || good.size == best.size && sse < least) {
                best = good
                least = sse
            }
        }
        val ids = plane.indices.toList()
        consider(ids)
        // 四个点仅有一组最小样本。退化时重排同一组无法补充约束。
        if (plane.size > 4 && best.size != plane.size) {
            // 固定顺序和上限，既覆盖单个错配，又避免对大量共线库边点做全组合。
            for (i in ids) consider(ids - i)
            val random = Random(19)
            repeat(96) { consider(ids.shuffled(random).take(4)) }
        }
        if (best.size < 4) return null
        val h = solve(best) ?: return null
        val u = Vec3(h[0], h[3], h[6])
        val v = Vec3(h[1], h[4], h[7])
        if (min(u.length, v.length) < 1e-8 || u.length / v.length !in .8..1.25 ||
            abs(u.unit.dot(v.unit)) > .2) return null
        val x = u.unit
        val y = (v - x * v.dot(x)).unit
        val center = Vec3(h[2], h[5], 1.0) * (2 * size / (u.length + v.length))
        return PoseCamera.fromColumns(k, x, y, center - x * cx - y * cy + x.cross(y) * z)
    }

    private fun refine(initial: PoseCamera, samples: List<PoseAnchor>): PoseCamera? {
        if (samples.size < 4) return null
        var camera = initial
        repeat(10) {
            val step = Update(camera)
            for (a in samples) {
                val p = camera.project(a.at) ?: return null
                step.add(a.at, Vec(1.0,.0), a.pixel.xPx - p.xPx)
                step.add(a.at, Vec(.0,1.0), a.pixel.yPx - p.yPx)
            }
            val next = step.solve() ?: return null
            if (camera === next) return next
            camera = next
        }
        return camera
    }

    /** 测点给出两个像素方向，直边只约束法向，不能把沿边滑动当已知对应点。 */
    internal class Update(private val camera: PoseCamera) {
        private val k = camera.optics
        private val eq = Equations(6)

        /** 短时角度先验只约束前三个旋转未知量。平移仍全部由当帧的图像测量约束。 */
        internal fun rotation(delta: Vec3, weight: Double) {
            eq.add(doubleArrayOf(weight,.0,.0,.0,.0,.0),delta.x*weight)
            eq.add(doubleArrayOf(.0,weight,.0,.0,.0,.0),delta.y*weight)
            eq.add(doubleArrayOf(.0,.0,weight,.0,.0,.0),delta.z*weight)
        }

        fun add(at: ModelPoint, normal: Vec, displacementPx: Double) {
            val (x,y,z) = camera.cameraPoint(at)
            require(z > 1e-7)
            val u = x / z
            val v = y / z
            // 增量在相机坐标系左乘。用米归一化小位移，解出后转回毫米。
            val scale = 1000 / z
            val a = normal.x * k.fxPx
            val b = normal.y * k.fyPx
            val c = a*u + b*v
            eq.add(doubleArrayOf(-v*c - b, u*c + a, b*u - a*v, a*scale, b*scale, -c*scale), displacementPx)
        }

        fun solve(): PoseCamera? {
            val d = eq.solve() ?: return null
            val w = Vec3(d[0],d[1],d[2])
            val step = Vec3(d[3],d[4],d[5]) * 1000.0
            val angle = w.length
            if (angle > .35) return null
            if (angle < 1e-11 && step.length < 1e-7) return camera
            fun turn(v: Vec3): Vec3 {
                if (angle < 1e-12) return v
                val axis = w * (1 / angle)
                return v + axis.cross(v) * sin(angle) + axis.cross(axis.cross(v)) * (1 - cos(angle))
            }
            val x = Vec3(camera.right.x, camera.down.x, camera.forward.x)
            val y = Vec3(camera.right.y, camera.down.y, camera.forward.y)
            val t = camera.cameraPoint(ModelPoint(.0,.0,.0))
            return PoseCamera.fromColumns(k, turn(x), turn(y), turn(t) + step)
        }
    }

    /** 归一化后的小规模最小二乘。退化时拒绝，不对奇异方向强行补值。 */
    private class Equations(private val n: Int) {
        private val a = Array(n) { DoubleArray(n+1) }
        fun add(row: DoubleArray, value: Double) {
            for (i in 0 until n) {
                val w = row[i]
                for (j in 0 until n) a[i][j] += w * row[j]
                a[i][n] += w * value
            }
        }

        fun solve(): DoubleArray? {
            val limit = a.indices.maxOf { abs(a[it][it]) } * 1e-12
            for (i in 0 until n) {
                val pivot = (i until n).maxBy { abs(a[it][i]) }
                val row = a[pivot]
                a[pivot] = a[i]
                a[i] = row
                val d = row[i]
                if (!d.isFinite() || abs(d) <= limit) return null
                for (j in i..n) row[j] /= d
                for (r in 0 until n) {
                    if (r == i) continue
                    val factor = a[r][i]
                    for (j in i..n) a[r][j] -= factor * row[j]
                }
            }
            return DoubleArray(n) { a[it][n] }.takeIf { it.all(Double::isFinite) }
        }
    }
}

internal fun FrameInfo.includes(p: ImagePoint) =
    p.xPx >= 0 && p.yPx >= 0 && p.xPx < widthPx && p.yPx < heightPx
