package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** 独立标尺在袋肩局部平面上的留出点。u 沿库，s 为向外退距，单位 mm。 */
data class GaugePoint(val angle: Double, val u: Double, val s: Double) {
    init { require(angle in .0..PI/2 && u.isFinite() && s.isFinite()) }
}

/** 仅供隔离的对照试验。房间和桌号使用试验内随机编号，不写入产品档案。 */
class BlindDesk(
    val room: String, val desk: String, val family: TableFamily, val site: ShoulderSite,
    val noiseMm: Double, observations: List<JawSeed>, holdout: List<GaugePoint>,
) {
    val observations = observations.toList()
    val holdout = holdout.toList()
    init {
        require(room.isNotBlank() && desk.isNotBlank() && noiseMm in .05.. .5)
        require(observations.size == 3 && holdout.size in 9..128)
        require(holdout.first().angle <= .08 && holdout.last().angle >= PI/2-.08 &&
            holdout.zipWithNext().all { (a,b) -> b.angle-a.angle in .001.. .36 })
    }
}

class FamilySplit(training: Map<String,String>, tuning: Map<String,String>, blind: List<BlindDesk>) {
    internal val training = training.toMap()
    internal val tuning = tuning.toMap()
    internal val blind = blind.toList()

    internal fun separate(pool: FamilyPool): Boolean {
        if (training.keys != pool.sources.keys || tuning.isEmpty() || blind.isEmpty()) return false
        val seen = training+tuning
        if (seen.size != training.size+tuning.size || seen.any { it.key.isBlank() || it.value.isBlank() } ||
            training.values.intersect(tuning.values.toSet()).isNotEmpty()) return false
        val rooms = seen.values.toSet()
        if (blind.any { it.desk in seen || it.room in rooms }) return false
        return blind.groupBy { it.desk }.values.all { rows ->
            rows.all { it.family == rows.first().family && it.room == rows.first().room } &&
                rows.map { it.site }.distinct().size == rows.size
        }
    }
}

data class TrialScore(val p95Mm: Double, val worstMm: Double, val rescans: Int, val rejected: Boolean)
data class PairedTrial(
    val room: String, val desk: String, val family: TableFamily, val site: ShoulderSite,
    val generic: TrialScore, val previous: TrialScore?, val next: TrialScore,
)

enum class FamilyDecision { ACCEPT, SOURCE, WITHDRAWN, LEAK, INCOMPLETE, NO_GAIN, REGRESSION }

/** 仅供完成过独立对照的版本使用。授权及档案存续另由持有方在使用时复核。 */
class CheckedFamily internal constructor(internal val pool: FamilyPool) {
    fun reference(family: TableFamily) = pool.groups[family]
}

class FamilyComparison private constructor(
    val decision: FamilyDecision, val trials: List<PairedTrial>, val selected: CheckedFamily?,
) {
    companion object {
        /** 盲测的拟合预算固定为一个初始方向加两次补测。留出值只在拟合结束后评分。 */
        fun evaluate(
            pool: FamilyPool, split: FamilySplit, previous: CheckedFamily? = null,
        ): FamilyComparison {
            val rows = mutableListOf<PairedTrial>()
            fun answer(d: FamilyDecision) = FamilyComparison(d,rows.toList(),when (d) {
                FamilyDecision.ACCEPT -> CheckedFamily(pool)
                FamilyDecision.WITHDRAWN, FamilyDecision.LEAK, FamilyDecision.SOURCE -> null
                else -> previous
            })
            if (previous != null && previous.pool.sources.any { (id,revision) -> pool.sources[id] != revision })
                return answer(FamilyDecision.WITHDRAWN)
            if (pool.issues.isNotEmpty()) return answer(FamilyDecision.SOURCE)
            if (!split.separate(pool)) return answer(FamilyDecision.LEAK)
            val groups = split.blind.groupBy { it.family }
            if (groups.keys != pool.groups.keys) return answer(FamilyDecision.INCOMPLETE)
            var lack = false
            var regression = false
            var unchanged = false
            for ((family,prior) in pool.groups) {
                val cases = groups.getValue(family)
                val expected = cases.map { it.desk }.toSet()
                val bySite = cases.groupBy { it.site }
                if (bySite.keys != prior.parts.keys || expected.size < 12 ||
                    cases.map { it.room }.distinct().size < 3) lack = true
                for ((site,part) in prior.parts) {
                    val perSite = bySite[site].orEmpty()
                    if (perSite.size != expected.size) { lack = true; continue }
                    val baseline = family.generic(site)
                    val old = previous?.reference(family)?.parts?.get(site)?.start
                    val changes = mutableListOf<Double>()
                    val gains = mutableListOf<Double>()
                    for (desk in perSite) {
                        val generic = desk.score(baseline)
                        val was = old?.let { desk.score(it) }
                        val trial = desk.score(part.start)
                        rows += PairedTrial(desk.room,desk.desk,family,site,generic,was,trial)
                        if (trial.rejected || trial.worstMm > 1 || listOfNotNull(generic,was).any {
                            trial.p95Mm > it.p95Mm+.1 || trial.worstMm > it.worstMm+.1 || trial.rescans > it.rescans
                        }) regression = true
                        changes += generic.p95Mm-trial.p95Mm
                        if (was != null) gains += was.p95Mm-trial.p95Mm
                    }
                    val floor = max(.15,perSite.maxOf { it.noiseMm })
                    if (changes.median() <= floor || gains.isNotEmpty() && gains.median() <= floor) unchanged = true
                }
            }
            return answer(when {
                lack -> FamilyDecision.INCOMPLETE
                regression -> FamilyDecision.REGRESSION
                unchanged -> FamilyDecision.NO_GAIN
                else -> FamilyDecision.ACCEPT
            })
        }

        private fun BlindDesk.score(initial: JawSeed): TrialScore {
            val fit = fitFromSeed(initial,observations,noiseMm)
            val errors = holdout.map { dot ->
                LocalDot(dot.angle,dot.u,dot.s).error(fit.estimate.tangentMm,fit.estimate.radiusMm)
            }.sorted()
            return TrialScore(errors[ceil(.95*errors.size).toInt()-1],errors.last(),fit.rescans,!fit.resolved)
        }
    }
}

/** 仅限初扫。初值权重固定为一份，不能作为量测写回，也不能改写已知实桌。 */
class SeedFit internal constructor(val estimate: JawSeed, val rescans: Int, val resolved: Boolean)

fun fitFromSeed(initial: JawSeed, observations: List<JawSeed>, noiseMm: Double): SeedFit {
    require(observations.size in 1..3 && noiseMm in .05.. .5)
    var t = initial.tangentMm
    var r = initial.radiusMm
    for ((i,m) in observations.withIndex()) {
        val difference = max(abs(t-m.tangentMm),abs(r-m.radiusMm))
        t += (m.tangentMm-t)/(i+2)
        r += (m.radiusMm-r)/(i+2)
        val ready = difference <= max(.35,3*noiseMm)
        if (ready || i == observations.lastIndex) return SeedFit(JawSeed(t,r),i,ready)
    }
    error("缺少初扫测点")
}
