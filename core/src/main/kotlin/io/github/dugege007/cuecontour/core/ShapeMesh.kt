package io.github.dugege007.cuecontour.core

import kotlin.math.*

data class Face(val a: Int, val b: Int, val c: Int) {
    fun reversed() = Face(a, c, b)
}

/** 表面存内沿毫米坐标。导出至 Y 反向的坐标系时面绕序一并反转。 */
class ShapeMesh internal constructor(val vertices: List<ModelPoint>, triangles: List<Face>) {
    val faces: List<Face>

    init {
        var volume = 0.0
        for ((a, b, c) in triangles) {
            val p = vertices[a]
            val q = vertices[b]
            val r = vertices[c]
            val nx = (q.y - p.y) * (r.z - p.z) - (q.z - p.z) * (r.y - p.y)
            val ny = (q.z - p.z) * (r.x - p.x) - (q.x - p.x) * (r.z - p.z)
            val nz = (q.x - p.x) * (r.y - p.y) - (q.y - p.y) * (r.x - p.x)
            require(nx * nx + ny * ny + nz * nz > 1e-16) { "曲面退化" }
            volume += p.x * nx + p.y * ny + p.z * nz
        }
        require(volume.isFinite() && abs(volume) > 1e-6)
        faces = if (volume > 0) triangles else triangles.map(Face::reversed)
    }

    fun facesIn(space: ModelSpace) =
        if (space == ModelSpace.CENTER_METRES) faces.map(Face::reversed) else faces
}

data class RailSurface(val nose: List<ModelPoint>, val solid: ShapeMesh)
data class TableSurfaces(val cushions: Map<RailId, RailSurface>, val slate: ShapeMesh?)

/** 按误差上限细分解析圆弧。未测区域不补网格。截面背部仅用于外观。 */
class ShapeBuilder(val sagMm: Double = .02) {
    init { require(sagMm in .001..1.0) }

    fun build(shape: TableShape): TableSurfaces {
        val parts = mutableMapOf<RailId, RailSurface>()
        for ((id, rail) in shape.rails) {
            val first = rail.start ?: continue
            val last = rail.end ?: continue
            val axis = RailAxis(id, shape.width.mm, shape.length.mm)
            val shoulder = listOf(first, last).flatMapIndexed { i, jaw ->
                val r = jaw.radius.mm
                val curve = arc(r, 0.0, PI / 2) { angle ->
                    val u = jaw.tangent.mm - r * sin(angle)
                    Vec(if (i == 0) u else axis.length - u, r * (1 - cos(angle)))
                }
                if (i == 0) curve.asReversed() else curve
            }
            val h = rail.height.mm
            val back = max(46.0, max(first.radius.mm, last.radius.mm) + 15)
            fun xyz(u: Double, setback: Double, z: Double): ModelPoint {
                val p = axis.at(u, setback)
                return ModelPoint(p.xMm, p.yMm, z)
            }
            val line = shoulder.map { (u, v) -> xyz(u, v, h) }
            val rows = shoulder.map { (u, v) ->
                listOf(xyz(u, back, .0), xyz(u, v + 7, .0), xyz(u, v, h),
                    xyz(u, v + 3, h + 7), xyz(u, back, h + 7))
            }
            parts[id] = RailSurface(line, sweep(rows))
        }
        return TableSurfaces(parts, shape.slate?.let { slate(shape, it) })
    }

    private fun <T> arc(r: Double, start: Double, end: Double, at: (Double) -> T): List<T> {
        val count = ceil(abs(end - start) / (2 * acos(1 - sagMm / r))).toInt().coerceAtLeast(2)
        return List(count + 1) { at(start + (end - start) * it / count) }
    }

    private fun sweep(rows: List<List<ModelPoint>>): ShapeMesh {
        val n = rows.first().size
        val triangles = buildList {
            for (i in 0 until rows.lastIndex) for (j in 0 until n) {
                val a = n * i + j
                val b = n * i + (j + 1) % n
                add(Face(a, a + n, b + n))
                add(Face(a, b + n, b))
            }
            val last = rows.lastIndex * n
            for (j in 1 until n - 1) {
                add(Face(0, j, j + 1))
                add(Face(last, last + j + 1, last + j))
            }
        }
        return ShapeMesh(rows.flatten(), triangles)
    }

    private fun slate(shape: TableShape, spec: SlateShape): ShapeMesh {
        val x = shape.width.mm / 2
        val y = shape.length.mm / 2
        val w = spec.width.mm / 2
        val l = spec.length.mm / 2
        val r = spec.cornerRadius.mm
        val c = (spec.cornerDiagonal.mm - r) / sqrt(2.0)
        val a = asin(c / r)
        val corner = arc(r, PI / 2 + a, -a) { Vec(c + r * cos(it), c + r * sin(it)) }
        val half = spec.sideChord.mm / 2
        val d = spec.sideDepth.mm
        val radius = (half * half + d * d) / (2 * d)
        val b = asin(half / radius)
        val middle = arc(radius, -b, b) { Vec(w + radius * (1 - cos(it)) - d, radius * sin(it)) }
        val side = corner.map { Vec(w - it.y, -l + it.x) } + middle +
            corner.map { Vec(w - it.x, l - it.y) }
        val outline = side + side.map { it * -1.0 }
        val n = outline.size
        val points = listOf(0.0, -spec.thickness.mm).flatMap { z ->
            outline.map { ModelPoint(x + it.x, y + it.y, z) }
        }
        val k = n
        val faces = buildList {
            for ((a, b, c) in triangulate(outline)) {
                add(Face(a, b, c))
                add(Face(k + a, k + c, k + b))
            }
            for (i in outline.indices) {
                val j = (i + 1) % n
                add(Face(i, i + k, j + k))
                add(Face(i, j + k, j))
            }
        }
        return ShapeMesh(points, faces)
    }

    /** 角袋有回凹，台心扇形三角化会跨过切口。逐耳裁剪，只连接内部对角线。 */
    private fun triangulate(points: List<Vec>): List<Face> = buildList {
        val remaining = points.indices.toMutableList()
        fun cross(a: Int, b: Int, c: Int) = (points[b] - points[a]).cross(points[c] - points[a])
        while (remaining.size >= 3) {
            val n = remaining.size
            var found = false
            for (index in remaining.indices) {
                val a = remaining[(index + n - 1) % n]
                val b = remaining[index]
                val c = remaining[(index + 1) % n]
                if (cross(a, b, c) <= 1e-9) continue
                if (remaining.any { p ->
                    p != a && p != b && p != c && cross(a, b, p) >= -1e-9 &&
                        cross(b, c, p) >= -1e-9 && cross(c, a, p) >= -1e-9
                }) continue
                add(Face(a, b, c))
                remaining.removeAt(index)
                found = true
                break
            }
            require(found) { "石板切口无法拼接" }
        }
    }
}
