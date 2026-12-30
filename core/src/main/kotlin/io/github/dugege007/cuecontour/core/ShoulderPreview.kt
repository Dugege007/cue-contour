package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** 只用于合成练习的单次擦肩试验。接触点在实体袋肩上，球心在偏置边界上。 */
data class ShoulderTrace(
    val side: Int,
    val impactCenter: TablePoint,
    val contact: TablePoint,
    val exit: TablePoint,
    val arcLengthMm: Double,
)

data class ShoulderBand(
    val window: AngleBand,
    val arcRangeMm: ClosedFloatingPointRange<Double>,
    val sample: ShoulderTrace,
)

/** 对侧边界是凸函数，检查起点、终点及 f'(v) = side * 出射斜率的极值点。 */
private fun PocketModel.clearsOpposite(b: Vec, slope: Double, side: Int): Boolean {
    fun gap(v: Double) = halfSpan(v) - side * (b.x + slope * (v - b.y))
    if (gap(gate) <= EPS || gap(b.y) <= EPS) return false
    val phi = atan(side * slope)
    val arc = if (phi <= nose.end) nose else lining
    val pos = arc.at(phi.coerceIn(arc.start, arc.end), ballRadius)
    return gap(pos.y.coerceIn(b.y, gate)) > EPS
}

fun PocketModel.singleShoulder(
    target: TablePoint,
    angle: Double,
    restitution: Double = .78,
): ShoulderTrace? {
    require(restitution in 0.0..1.0)
    if (abs(angle) >= PI / 2 || !angle.isFinite()) return null
    val start = local(target)
    val d = Vec(sin(angle), cos(angle))
    val slope = d.x / d.y
    val begin = max(start.y, startDepth)
    if (begin >= gate || abs(start.x + (begin - start.y) * slope) >= halfSpan(begin) - EPS) return null

    var first = Double.POSITIVE_INFINITY
    var result: ShoulderTrace? = null
    for (side in listOf(-1, 1)) {
        for (arc in listOf(nose, lining)) {
            val radius = arc.radius + ballRadius
            val center = Vec(side * arc.h, arc.c)
            val rel = center - start
            val perp = rel.cross(d)
            val disc = radius * radius - perp * perp
            if (disc <= EPS) continue
            val distance = rel.dot(d) - sqrt(disc)
            if (distance !in EPS..first) continue
            val b = start + d * distance
            if (b.y <= begin + EPS || b.y >= gate - EPS) continue
            val normal = (b - center) * (1 / radius)
            val phi = atan2(normal.y, -side * normal.x)
            if (phi < arc.start - EPS || phi > arc.end + EPS || normal.dot(d) >= -EPS) continue
            // 即便第一次碰撞后失败，也不能跳过它，改选更远的碰撞。
            first = distance
            result = null
            val reflected = d - normal * ((1 + restitution) * normal.dot(d))
            if (reflected.y <= EPS) continue
            val outgoing = reflected.x / reflected.y
            val exitX = b.x + outgoing * (gate - b.y)
            if (abs(exitX) >= halfExit - EPS || !clearsOpposite(b, outgoing, -side)) continue
            val q = b - normal * ballRadius
            val before = if (arc === nose) 0.0 else nose.radius * (nose.end - nose.start)
            result = ShoulderTrace(
                side, world(b.x, b.y), world(q.x, q.y), world(exitX, gate),
                before + arc.radius * (phi - arc.start),
            )
        }
    }
    return result
}

/**
 * 试验分支按弧参数采样并细化状态改变的边界。包含接缝和直进切向两侧。
 * 不承诺捕获所有极窄孤立区间。未采到的段不画，也不参与直进评分。
 */
internal fun PocketModel.shoulderBands(
    target: TablePoint,
    restitution: Double = .78,
    allow: (Double, ShoulderTrace) -> Boolean = { _, _ -> true },
): List<ShoulderBand> {
    val t = local(target)
    val samples = mutableListOf<Double>()
    fun sample(a: Double) {
        if (abs(a) < PI / 2) samples += a
    }
    directWindow(target)?.let { band ->
        for (edge in listOf(band.from, band.to)) {
            for (offset in listOf(-1e-7, 0.0, 1e-7)) sample(edge + offset)
        }
    }
    for (s in listOf(-1, 1)) {
        for (arc in listOf(nose, lining)) {
            for (i in 0..128) {
                val p = arc.at(arc.start + (arc.end - arc.start) * i / 128, ballRadius)
                sample(atan2(s * p.x - t.x, p.y - t.y))
            }
        }
    }
    samples.sort()
    fun trace(a: Double) = singleShoulder(target, a, restitution)?.takeIf { allow(a, it) }
    fun side(a: Double) = trace(a)?.side ?: 0
    val bands = mutableListOf<ShoulderBand>()
    fun emit(from: Double, to: Double, id: Int) {
        if (id == 0 || to - from < 1e-8) return
        val pad = (to - from) * .00001
        val left = trace(from + pad) ?: return
        val center = trace((from + to) / 2) ?: return
        val right = trace(to - pad) ?: return
        if (left.side != id || right.side != id || center.side != id) return
        val a = left.arcLengthMm
        val b = right.arcLengthMm
        bands += ShoulderBand(AngleBand(from, to), min(a, b)..max(a, b), center)
    }
    var last = samples.firstOrNull() ?: return emptyList()
    var code = side(last)
    var begin = last
    for (angle in samples.drop(1)) {
        val next = side(angle)
        if (code != next) {
            var low = last
            var high = angle
            repeat(34) {
                val mid = (low + high) / 2
                if (side(mid) == code) low = mid else high = mid
            }
            val split = (low + high) / 2
            emit(begin, split, code)
            code = next
            begin = split
        }
        last = angle
    }
    emit(begin, last, code)
    return bands
}

/** 仅由合成训练的显式预览调用，同时剔除两段目标球路径和母球路径有障碍的方向。 */
fun ShotAnalysis.shoulderPreview(plan: ShotPlan): List<ShoulderBand> {
    if (plan !in plans) return emptyList()
    val pocket = TableProfiles.forTable(layout.table)?.geometry?.pockets?.get(plan.pocketId) ?: return emptyList()
    val ball = layout.balls.single { it.id == plan.targetBallId }
    val query = ShotQuery(layout, ball)
    return pocket.shoulderBands(ball.center) { angle, trace ->
        query.cueBlock(pocket.forward.ray(angle), pocket.id) == null &&
            query.others.none {
                distanceToLeg(ball.center, trace.impactCenter, it.center) < query.diameter - EPS ||
                    distanceToLeg(trace.impactCenter, trace.exit, it.center) < query.diameter - EPS
            }
    }
}
