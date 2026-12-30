package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** 沿 C→G 的正交示意。横向位移按球径归一，面向 G 时右正左负。 */
class CueAim private constructor(
    val cue: TablePoint,
    val ghost: TablePoint,
    val contact: TablePoint,
    val target: TablePoint,
    val signedOffset: Double,
    val cutAngleDeg: Double,
) {
    val contactOffset get() = signedOffset / 2
    val thickness get() = 1 - abs(signedOffset)
    val direction get() = when {
        abs(signedOffset) < EPS -> CutDirection.STRAIGHT
        signedOffset < 0 -> CutDirection.LEFT
        else -> CutDirection.RIGHT
    }

    companion object {
        /** toward 为目标球第一段终点。擦肩预览须传 B，不能传 Q 或反射后的落点。 */
        fun solve(cue: TablePoint, target: TablePoint, toward: TablePoint, diameter: Double): CueAim? {
            if (!diameter.isFinite() || diameter <= 0 || toward.distanceTo(target) < EPS) return null
            val direction = (toward - target).unit
            val ghost = target - direction * diameter
            val incoming = ghost - cue
            if (incoming.length < EPS || incoming.dot(direction) <= EPS) return null
            val signed = incoming.unit.right.dot(direction).coerceIn(-1.0, 1.0)
            val angle = atan2(abs(signed), incoming.unit.dot(direction)) * 180 / PI
            return CueAim(cue, ghost, target - direction * (diameter / 2), target, signed, angle)
        }
    }
}

/** C 处为圆头，G 处为透明平尾。所有顶点表示台布平面的毫米位置。 */
fun CueAim.ribbon(radius: Double, segments: Int = 24): List<TablePoint> {
    require(radius > 0 && segments >= 2)
    val u = (ghost - cue).unit
    val n = u.right
    return buildList {
        for (i in 0..segments) {
            val phi = PI * i / segments
            add(cue + n * (radius * cos(phi)) - u * (radius * sin(phi)))
        }
        add(ghost - n * radius)
        add(ghost + n * radius)
    }
}

fun ribbonAlpha(fraction: Double): Double {
    val t = fraction.coerceIn(0.0, 1.0)
    return .44 * (1 - t * t * (3 - 2 * t))
}
