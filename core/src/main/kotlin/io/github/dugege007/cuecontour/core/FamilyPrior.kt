package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** 装配和量具来自独立的结构记录。不能从档案名、模板或相似外观推定。 */
enum class RailMount { BOLTED, BONDED }
enum class NoseDatum { INSIDE_GAUGE, INSIDE_TRACE }

data class TableFamily(
    val mount: RailMount, val datum: NoseDatum, val widthMm: Int,
    val cornerMm: Int, val middleMm: Int, val radiusMm: Int, val noseMm: Int,
) {
    init {
        require(widthMm == 1260 || widthMm == 1270)
        require(cornerMm in 70..120 && middleMm in 70..120 && radiusMm in 15..50 && noseMm in 25..45)
    }

    fun supports(shape: TableShape): Boolean {
        if (!shape.identifiable() || abs(shape.width.mm-widthMm) > 1 || abs(shape.length.mm-2540) > 1) return false
        val spec = shape.calibrationSpec("family-check") ?: return false
        if (spec.pockets.any { (p,v) -> abs(v.openingMm-opening(p)) > 2 }) return false
        return shape.rails.values.all { r ->
            r.height.source == Evidence.MEASURED && (r.height.errorMm ?: Double.MAX_VALUE) <= .5 &&
                abs(r.height.mm-noseMm) <= .75 &&
                listOf(r.start,r.end).all { it != null && abs(it.radius.mm-radiusMm) <= 2 }
        }
    }

    private fun middle(p: PocketId) = p == PocketId.MIDDLE_LEFT || p == PocketId.MIDDLE_RIGHT
    private fun opening(p: PocketId) = if (middle(p)) middleMm else cornerMm

    fun generic(site: ShoulderSite): JawSeed {
        val r = radiusMm.toDouble()
        val t = if (middle(site.pocket)) middleMm/2.0+r else (cornerMm+2*r)/sqrt(2.0)-r
        return JawSeed(t,r)
    }
}

/** 只给拟合迭代的起点。没有量测来源、锁和版本，不能直接写回模型。 */
data class JawSeed(val tangentMm: Double, val radiusMm: Double) {
    init { require(radiusMm in 5.0..70.0 && tangentMm-radiusMm in 12.0..95.0) }
}

@ConsistentCopyVisibility
data class ParameterRange internal constructor(val medianMm: Double, val lowMm: Double, val highMm: Double)
@ConsistentCopyVisibility
data class FamilyPart internal constructor(
    val tables: Int, val tangent: ParameterRange, val radius: ParameterRange,
) {
    val start get() = JawSeed(tangent.medianMm,radius.medianMm)
    val uncertaintyMm get() = max(tangent.highMm-tangent.lowMm,radius.highMm-radius.lowMm)
}

/** 只含同型的统计量，不含桌号、定位特征、球局和测点。 */
class FamilyPrior internal constructor(
    val family: TableFamily, val version: String, val tables: Int, parts: Map<ShoulderSite,FamilyPart>,
) {
    val parts = parts.toMap()
    val priority = RailId.entries.flatMap { listOf(ShoulderSite(it,true),ShoulderSite(it,false)) }
        .sortedWith(compareBy({ this.parts[it]?.tables ?: 0 },{ -(this.parts[it]?.uncertaintyMm ?: .0) }))
}

/** 本机临时去重输入。逐桌取当前修订的有效复核部位，先验本身没有贡献接口。 */
class FamilyDesk private constructor(
    internal val id: String, internal val revision: String, internal val marks: LandmarkSet,
    internal val family: TableFamily, internal val measured: Map<ShoulderSite,JawSeed>,
) {
    companion object {
        fun reviewed(
            permitted: Boolean, group: TableFamily?, memory: TableMemory,
            comparisons: Collection<ShoulderComparison>,
        ): FamilyDesk? {
            if (!permitted || group == null || !group.supports(memory.shape)) return null
            val marks = memory.marks ?: return null
            val values = mutableMapOf<ShoulderSite,JawSeed>()
            for (proof in comparisons) {
                val site = proof.coverage.site
                val jaw = site.jaw(memory.shape) ?: return null
                val fields = listOf(jaw.tangent,jaw.radius)
                if (fields.any { it.locked || it.errorMm == null || it.errorMm > 1 }) return null
                fun fromTrial(d: Dimension) = d.source == Evidence.FIT && d.reference == "shoulder-trace" &&
                    d.views == proof.views
                if (fields.none(::fromTrial) ||
                    !fields.all { fromTrial(it) || it.source == Evidence.MEASURED }) return null
                if (site in values) return null
                values[site] = JawSeed(jaw.tangent.mm,jaw.radius.mm)
            }
            if (values.isEmpty()) return null
            return FamilyDesk(memory.id,memory.revision,marks,group,values.toMap())
        }
    }

    internal fun sameRecord(other: FamilyDesk) = id == other.id && revision == other.revision &&
        family == other.family && measured == other.measured && marks.surface == other.marks.surface &&
        marks.cells == other.marks.cells && marks.sectors == other.marks.sectors

    /** 任何一个方向无法充分排除重复时，同时隔离两份。不能用先到顺序挑选赢家。 */
    internal fun suspect(other: FamilyDesk): Boolean {
        if (family.widthMm != other.family.widthMm) return false
        return TableDirection.entries.any { direction ->
            val comparison = marks.cells.mapNotNull { (site,stamp) ->
                val held = other.marks.cells[direction.site(site)] ?: return@mapNotNull null
                val value = held.compare(if (direction.mirrored) stamp.reverse() else stamp)
                value?.let { site to it }
            }.toMap()
            !LandmarkSet.dispersed(comparison.keys) || comparison.values.count { it >= .8 }*2 >= comparison.size
        }
    }
}
