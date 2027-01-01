package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** 每颗已知球在同一灯光段最多提供一条配色，校正时从有效来源重建，不做累积写回。 */
internal data class LocalPalette(private val items: List<Reference>, val mixed: Boolean) {
    data class Reference(val key: Long, val family: Int, val paint: BallSurface, val stamps: List<Long>)

    val size get() = items.size
    fun retain(next: LocalPalette): LocalPalette = LocalPalette(items.filter { it in next.items },next.mixed)

    companion object {
        val EMPTY = LocalPalette(emptyList(),false)
        fun build(rows: List<NumberRow>, options: NumberOptions): LocalPalette {
            if (!options.colors || !options.adapt) return EMPTY
            val known = rows.mapNotNull { row ->
                val direct = row.direct(options.digits) ?: return@mapNotNull null
                if (direct.state != NumberState.CONFIRMED || direct.number == 8) return@mapNotNull null
                row to requireNotNull(direct.number)
            }
            val used = known.groupingBy { it.second }.eachCount()
            val donors = mutableListOf<Reference>()
            for ((row,n) in known) {
                if (used[n] != 1) continue
                val want = if (n > 8) PaintBand.STRIPE else PaintBand.SOLID
                val eligible = row.evidence.filter {
                    val surface = it.paint
                    it.quality >= .63 && surface != null && surface.band == want && surface.colorFraction >= .19
                }
                if (eligible.isEmpty()) continue
                // 色相是环。使用真实观测中的加权中心样本，避免跨 0° 平均成青色。
                val chosen = eligible.minBy { a ->
                    eligible.sumOf { (1-a.paint!!.proximity(it.paint!!))*it.quality }
                }
                val close = eligible.filter { it.paint!!.proximity(chosen.paint!!) > .60 }
                if (close.size*2 <= eligible.size) continue
                donors += Reference(row.key,if (n > 8) n-8 else n,chosen.paint!!,close.map { it.stamp })
            }
            val disputed = mutableSetOf<Int>()
            for ((i,a) in donors.withIndex()) for (j in i+1 until donors.size) {
                val b = donors[j]
                val near = a.paint.proximity(b.paint)
                if (a.family == b.family && near < .22 || a.family != b.family && near > .82) {
                    disputed += a.family
                    disputed += b.family
                }
            }
            return LocalPalette(donors.filterNot { it.family in disputed },disputed.size >= 2 || used.values.any { it > 1 })
        }
    }

    fun propose(row: NumberRow): NumberChoice {
        if (row.kind == BallKind.CUE || row.kind == BallKind.EIGHT || row.suppressed)
            return NumberChoice.unknown("NO_PATTERN")
        if (mixed) return NumberChoice.unknown("MIXED_SET")
        val clear = row.evidence.filter { it.paint != null && it.quality >= .45 }
        if (clear.isEmpty()) return NumberChoice.unknown("NO_SURFACE")
        val votes = mutableMapOf<Int,Double>()
        val supporters = mutableMapOf<Int,MutableList<NumberEvidence>>()
        val learned = mutableMapOf<Int,MutableSet<Long>>()
        var weight = .0
        for (sample in clear) {
            val paint = requireNotNull(sample.paint)
            val scores = PoolColors.matches(paint).toMutableMap()
            val references = items.filter { it.key != row.key && paint.proximity(it.paint) >= .79 }
            val single = references.map { it.family }.distinct().singleOrNull()
            if (single != null) {
                for (k in scores.keys) if (k != single) scores[k] = scores.getValue(k)*.42
                scores[single] = max(scores[single] ?: .0,references.maxOf { paint.proximity(it.paint) })
            }
            weight += sample.quality
            val group = paint.band
            val stripe = group == PaintBand.STRIPE
            val unclear = group == PaintBand.UNCLEAR
            for ((family,value) in scores) {
                val numbers = if (unclear) listOf(family,family+8) else listOf(if (stripe) family+8 else family)
                for (n in numbers) {
                    votes[n] = (votes[n] ?: .0)+value*sample.quality*(if (unclear) .60 else 1.0)
                    if (!unclear && value >= .52 && sample.quality >= .61) {
                        supporters.getOrPut(n) { mutableListOf() } += sample
                        if (family == single) learned.getOrPut(n) { mutableSetOf() }.addAll(references.map { it.key })
                    }
                }
            }
        }
        val ranked = votes.mapValues { it.value/weight }.filterValues { it >= .17 }
            .toList().sortedByDescending { it.second }.take(4).toMap()
        val n = ranked.keys.firstOrNull() ?: return NumberChoice.unknown("UNKNOWN_SET")
        val score = ranked.getValue(n)
        val lead = score-(ranked.values.drop(1).firstOrNull() ?: .0)
        val donors = learned[n].orEmpty().toList()
        val source = if (donors.isEmpty()) NumberSource.PATTERN else NumberSource.LOCAL_COLOR
        val supporting = supporters[n].orEmpty()
        val distinct = supporting.any { a -> supporting.any { b -> a.distinct(b) } }
        val groupChanged = row.kind == BallKind.SOLID && n > 8 || row.kind == BallKind.STRIPE && n < 8
        val contradictory = supporters.any { (k,v) -> k != n && v.isNotEmpty() && k%8 == n%8 }
        val whenSeen = supporting.map { it.stamp }.ifEmpty { clear.map { it.stamp } }
        if (lead < .14 || groupChanged || contradictory) return NumberChoice(NumberState.CONFLICT,null,
            source,ranked,whenSeen,"COLOR_OR_BAND_AMBIGUOUS",donors)
        if (score < .43 || supporting.isEmpty()) return NumberChoice.unknown("WEAK_COLOR")
        // 易混色和球套差异不能只靠传统模板升级。模糊白带也不能从缺失的另一半反推组别。
        val common = n%8 in setOf(1,2,3,6) && supporting.all {
            val p = it.paint!!
            p.saturation >= .42 && p.colorFraction >= .23 && (n < 8 || p.whiteFraction >= .24)
        }
        val confident = distinct && score >= .70 && lead >= .235 && (common || donors.isNotEmpty())
        return NumberChoice(if (confident) NumberState.INFERRED else NumberState.TENTATIVE,n,source,
            ranked,whenSeen,if (confident) "INDEPENDENT_COLORS" else "MORE_VIEWS_NEEDED",donors)
    }
}
