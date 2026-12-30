package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** 平面向量。只有 TablePoint 表示世界位置，向量相减后才可旋转。 */
data class Vec(val x: Double, val y: Double) {
    init { require(x.isFinite() && y.isFinite()) }
    val length get() = hypot(x, y)
    val unit get() = this * (1 / length)
    val right get() = Vec(-y, x)
    fun dot(v: Vec) = x * v.x + y * v.y
    fun cross(v: Vec) = x * v.y - y * v.x
    operator fun times(m: Double) = Vec(x * m, y * m)
    operator fun plus(v: Vec) = Vec(x + v.x, y + v.y)
    operator fun minus(v: Vec) = Vec(x - v.x, y - v.y)
}

operator fun TablePoint.minus(p: TablePoint) = Vec(xMm - p.xMm, yMm - p.yMm)
operator fun TablePoint.plus(v: Vec) = TablePoint(xMm + v.x, yMm + v.y)
operator fun TablePoint.minus(v: Vec) = TablePoint(xMm - v.x, yMm - v.y)

data class Cushion(val a: TablePoint, val b: TablePoint)

/**
 * 试验几何统一采用 mm、弧度和球心平面。库顶 42、假设库鼻高度 35 都不是本截面的高度。
 * 每个袋有独立的局部参考系，+y 指向袋内，+x 指向面向该袋的球员右手侧。
 */
class TableGeometry(
    val table: TableSpec,
    val source: String,
    val units: String = "mm",
    val noseRadiusMm: Double = 29.0,
    val dropDepthMm: Double = 48.0,
) {
    val sectionHeightMm = table.ballDiameterMm / 2
    val pockets: Map<PocketId, PocketModel>
    val cushions: List<Cushion>
    val revision = table.revision

    init {
        require(units == "mm" && source.isNotBlank())
        require(table.widthMm in 900.0..2000.0 && table.heightMm in 1800.0..4000.0)
        require(table.ballDiameterMm in 40.0..70.0)
        require(noseRadiusMm in 5.0..70.0 && dropDepthMm in 15.0..100.0)
        val w = table.widthMm
        val h = table.heightMm
        pockets = PocketId.entries.associateWith { id ->
            val p = table.pockets.getValue(id)
            val (x, y) = when (id) {
                PocketId.TOP_LEFT -> -1.0 to -1.0
                PocketId.TOP_RIGHT -> 1.0 to -1.0
                PocketId.MIDDLE_LEFT -> -1.0 to 0.0
                PocketId.MIDDLE_RIGHT -> 1.0 to 0.0
                PocketId.BOTTOM_LEFT -> -1.0 to 1.0
                PocketId.BOTTOM_RIGHT -> 1.0 to 1.0
            }
            require(p.entry == TablePoint((x + 1) * w / 2, (y + 1) * h / 2)) { "袋口参考点或编号错位" }
            require(p.openingMm > table.ballDiameterMm && p.openingMm <= 150)
            PocketModel(id, p, Vec(x, y).unit, sectionHeightMm, noseRadiusMm, dropDepthMm)
        }
        // 顺时针沿台面，从前一袋的右肩起点连向下一袋的左肩起点。
        val ring = listOf(
            PocketId.TOP_LEFT, PocketId.TOP_RIGHT, PocketId.MIDDLE_RIGHT,
            PocketId.BOTTOM_RIGHT, PocketId.BOTTOM_LEFT, PocketId.MIDDLE_LEFT,
        )
        cushions = ring.mapIndexed { i, id ->
            val a = pockets.getValue(id).lip(1, 0.0)
            val b = pockets.getValue(ring[(i + 1) % ring.size]).lip(-1, 0.0)
            val edge = b - a
            require(min(abs(edge.x), abs(edge.y)) < 1e-6 && edge.length > 100.0)
            Cushion(a, b)
        }
    }
}

/** 一侧的圆弧用参数 φ 表示，(u,v) = (h − R cosφ, c + R sinφ)。 */
internal data class Arc(
    val h: Double,
    val c: Double,
    val radius: Double,
    val start: Double,
    val end: Double,
) {
    init { require(end > start && start >= -PI / 2 && end < PI / 2 && radius > 0) }
    fun at(phi: Double, offset: Double = 0.0) =
        Vec(h - (radius + offset) * cos(phi), c + (radius + offset) * sin(phi))
    fun tangent(phi: Double) = Vec(sin(phi), cos(phi))
}

class PocketModel internal constructor(
    val id: PocketId,
    val reference: Pocket,
    val forward: Vec,
    val ballRadius: Double,
    val noseRadius: Double,
    val gate: Double,
) {
    val corner = forward.y != 0.0
    val right = forward.right
    private val h = reference.openingMm / 2 + noseRadius
    private val c = if (corner) sqrt(2.0) * noseRadius - h else noseRadius
    private val join = if (corner) PI / 4 else 0.0
    internal val nose = Arc(h, c, noseRadius, if (corner) -PI / 4 else -PI / 2, join)
    private val continuationRadius = if (corner) 300.0 else 45.0
    private val delta = continuationRadius - noseRadius
    private val h2 = h + delta * cos(join)
    private val c2 = c - delta * sin(join)
    internal val lining = Arc(
        h2, c2, continuationRadius, join, asin((gate - c2) / (continuationRadius + ballRadius)),
    )

    val startDepth = nose.at(nose.start, ballRadius).y
    val joinDepth = nose.at(join, ballRadius).y
    val halfExit = lining.at(lining.end, ballRadius).x

    init {
        require(startDepth < joinDepth && joinDepth < gate)
        require(halfExit > 0 && nose.at(0.0, ballRadius).x > 0)
        require((nose.at(join) - lining.at(join)).length <= 1e-7)
    }

    fun world(u: Double, v: Double) = reference.entry + right * u + forward * v
    fun local(p: TablePoint): Vec {
        val v = p - reference.entry
        return Vec(v.dot(right), v.dot(forward))
    }

    /** 仅供绘制实际轮廓。两段弧各占 t 的一半，球心通道在 halfSpan 中单独定义。 */
    fun lip(side: Int, t: Double, intoRailMm: Double = 0.0): TablePoint {
        require(intoRailMm in 0.0..min(noseRadius, continuationRadius))
        require(t in 0.0..1.0 && abs(side) == 1)
        val arc = if (t <= .5) nose else lining
        val fraction = if (t <= .5) t * 2 else (t - .5) * 2
        val p = arc.at(arc.start + fraction * (arc.end - arc.start), -intoRailMm)
        return world(side * p.x, p.y)
    }

    /** 已偏置一次的球心通道。中袋直库之外不截断侧向移动。 */
    fun halfSpan(v: Double): Double {
        require(v <= gate + 1e-7 && v.isFinite())
        if (v <= startDepth) return if (corner) -v - sqrt(2.0) * ballRadius else h
        val arc = if (v < joinDepth) nose else lining
        val radius = arc.radius + ballRadius
        val dv = v - arc.c
        return arc.h - sqrt(max(0.0, radius * radius - dv * dv))
    }
}
