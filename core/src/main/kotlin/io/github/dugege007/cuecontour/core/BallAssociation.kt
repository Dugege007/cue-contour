package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** 同一局中允许球被遮挡或漏检。每个观测可以匹配独立的空位，不能让两颗球共享一个候选。 */
internal object BallAssociation {
    data class Match(val row: Int, val column: Int, val errorMm: Double)

    data class Alignment(val links: List<Match>, val offset: Vec, val score: Double)

    fun align(reference: List<Ball>, observed: List<LocatedBall>, diameter: Double): Alignment {
        val limit = diameter * .48
        fun cost(i: Int, j: Int, offset: Vec): Double {
            val previous = reference[j]
            val next = observed[i]
            val distance = (next.center + offset).distanceTo(previous.center)
            if (distance > limit) return 4.0
            val a = previous.kind
            val b = next.observation.kind
            val penalty = when {
                a == b || a == BallKind.UNKNOWN || b == BallKind.UNKNOWN -> .0
                a == BallKind.CUE || b == BallKind.CUE || a == BallKind.EIGHT || b == BallKind.EIGHT -> .28
                else -> .08
            }
            return .68 * (distance / limit).pow(2) + penalty
        }
        fun attempt(offset: Vec): Alignment {
            val assignment = minimum(observed.size, reference.size + observed.size) { i, j ->
                if (j < reference.size) cost(i, j, offset) else 1.0
            }
            var score = -.45 * offset.length / diameter
            val links = buildList {
                for (i in assignment.indices) {
                    val j = assignment[i]
                    if (j >= reference.size) continue
                    val residual = (observed[i].center + offset).distanceTo(reference[j].center)
                    add(Match(i, j, residual))
                    score += 1 - cost(i, j, offset)
                }
            }
            return Alignment(links, offset, score)
        }
        val zero = Vec(.0, .0)
        val first = attempt(zero)
        // 至少三颗不同球共同支持时才补偿视图整体偏移。原毫米点仍独立保留。
        val nearby = observed.mapNotNull { next ->
            reference.minByOrNull { it.center.distanceTo(next.center) }?.let { old ->
                (old.center - next.center).takeIf { it.length <= diameter * .75 }
            }
        }
        if (nearby.size < 3) return first
        val median = Vec(nearby.map { it.x }.median(), nearby.map { it.y }.median())
        if (median.length < 1 || median.length > .7 * diameter) return first
        val shifted = attempt(median)
        if (shifted.links.size < 3 || shifted.score <= first.score) return first
        return shifted
    }

    /** 矩形最小费用分配，行数不大于列数。 */
    internal inline fun minimum(rows: Int, columns: Int, cost: (Int, Int) -> Double): IntArray {
        val u = DoubleArray(rows + 1)
        val v = DoubleArray(columns + 1)
        val owner = IntArray(columns + 1)
        val prev = IntArray(columns + 1)
        for (start in 1..rows) {
            val distances = DoubleArray(columns + 1) { Double.POSITIVE_INFINITY }
            val used = BooleanArray(columns + 1)
            owner[0] = start
            var col = 0
            do {
                used[col] = true
                val row = owner[col]
                var delta = Double.POSITIVE_INFINITY
                var next = 0
                for (j in 1..columns) if (!used[j]) {
                    val value = cost(row - 1, j - 1) - u[row] - v[j]
                    if (value < distances[j]) {
                        distances[j] = value
                        prev[j] = col
                    }
                    if (distances[j] < delta) {
                        delta = distances[j]
                        next = j
                    }
                }
                for (j in 0..columns) {
                    if (used[j]) {
                        u[owner[j]] += delta
                        v[j] -= delta
                    } else distances[j] -= delta
                }
                col = next
            } while (owner[col] != 0)
            while (col != 0) {
                val parent = prev[col]
                owner[col] = owner[parent]
                col = parent
            }
        }
        val result = IntArray(rows)
        for (j in 1..columns) if (owner[j] > 0) result[owner[j] - 1] = j - 1
        return result
    }
}

internal fun List<Double>.median(): Double {
    val values = sorted()
    return (values[(size - 1) / 2] + values[size / 2]) / 2
}
