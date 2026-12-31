package io.github.dugege007.cuecontour.core

import kotlin.math.*

enum class FamilyIssue { LIMIT, DUPLICATE, INSUFFICIENT, SCATTER }

/** 汇总前暂用本机编号去重。统计量和对应的撤回清单分开，任一异常都不能直接启用。 */
class FamilyPool private constructor(
    val groups: Map<TableFamily,FamilyPrior>, val issues: Set<FamilyIssue>,
    val isolated: Int, internal val sources: Map<String,String>,
) {
    val count get() = sources.size

    companion object {
        const val MIN_TABLES = 3

        fun build(version: String, entries: List<FamilyDesk>): FamilyPool {
            require(version.isNotBlank() && version.length <= 90)
            val byId = linkedMapOf<String,FamilyDesk>()
            val isolated = mutableSetOf<String>()
            val issues = mutableSetOf<FamilyIssue>()
            for (desk in entries) {
                val prior = byId[desk.id]
                if (prior != null && !prior.sameRecord(desk)) isolated += desk.id
                if (prior == null) byId[desk.id] = desk
                if (byId.size > 128) return FamilyPool(emptyMap(),setOf(FamilyIssue.LIMIT),byId.size,emptyMap())
            }
            val unique = byId.values.toList()
            for (i in unique.indices) for (j in 0 until i) {
                if (unique[i].suspect(unique[j])) {
                    isolated += unique[i].id
                    isolated += unique[j].id
                }
            }
            if (isolated.isNotEmpty()) issues += FamilyIssue.DUPLICATE
            val members = unique.filterNot { it.id in isolated }
            val result = mutableMapOf<TableFamily,FamilyPrior>()
            val order = compareBy<TableFamily>({ it.widthMm },{ it.cornerMm },{ it.middleMm },{ it.radiusMm },
                { it.noseMm },{ it.mount },{ it.datum })
            for ((family,desks) in members.groupBy { it.family }.entries.sortedWith { a,b -> order.compare(a.key,b.key) }) {
                val parts = mutableMapOf<ShoulderSite,FamilyPart>()
                val sites = desks.flatMap { it.measured.keys }.distinct()
                for (site in sites.sortedWith(compareBy({ it.rail },{ it.start }))) {
                    val values = desks.mapNotNull { it.measured[site] }
                    if (values.size < MIN_TABLES) {
                        issues += FamilyIssue.INSUFFICIENT
                        continue
                    }
                    fun range(read: (JawSeed) -> Double): ParameterRange {
                        val xs = values.map(read).sorted()
                        val center = xs.median()
                        val mad = xs.map { abs(it-center) }.median()
                        // 少量离群桌不能推动中位数升级。保留分母与离散范围，要求复查整组。
                        if (xs.any { abs(it-center) > max(.8,mad*4) } || xs.last()-xs.first() > 1.5)
                            issues += FamilyIssue.SCATTER
                        return ParameterRange(center,xs.first(),xs.last())
                    }
                    parts[site] = FamilyPart(values.size,range { it.tangentMm },range { it.radiusMm })
                }
                if (parts.isNotEmpty()) result[family] = FamilyPrior(family,version,desks.size,parts)
            }
            if (result.isEmpty()) issues += FamilyIssue.INSUFFICIENT
            return FamilyPool(result.toMap(),issues.toSet(),isolated.size,members.associate { it.id to it.revision })
        }
    }
}
