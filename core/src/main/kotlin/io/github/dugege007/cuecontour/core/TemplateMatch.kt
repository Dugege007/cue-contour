package io.github.dugege007.cuecontour.core

import kotlin.math.abs

/** 名义规格与容差需有独立依据。既不直接用相机像素估桌宽，也不以命中某个模板确认实桌身份。 */
data class TableTemplate(
    val table: TableSpec, val spanToleranceMm: Double, val openingToleranceMm: Double,
) {
    init {
        require(spanToleranceMm.isFinite() && spanToleranceMm >= 0)
        require(openingToleranceMm.isFinite() && openingToleranceMm >= 0)
    }
}

data class TableMeasures(
    val width: Dimension?, val length: Dimension?, val openings: Map<PocketId, Dimension>,
)

data class TemplateMatch(val reason: Reason, val candidates: List<TableTemplate>) {
    enum class Reason { NO_SCALE, NEED_POCKETS, UNKNOWN, AMBIGUOUS, SUGGEST }

    val suggestion get() = if (reason == Reason.SUGGEST) candidates.single().table else null

    companion object {
        fun compare(measured: TableMeasures, templates: List<TableTemplate>): TemplateMatch {
            fun reliable(d: Dimension?) = d != null && d.errorMm != null &&
                (d.source == Evidence.MEASURED || d.source == Evidence.FIT && d.views >= 2)
            fun agrees(d: Dimension, target: Double, tolerance: Double) =
                abs(d.mm - target) <= requireNotNull(d.errorMm) + tolerance
            val width = measured.width
            val length = measured.length
            if (!reliable(width) || !reliable(length)) return TemplateMatch(Reason.NO_SCALE, emptyList())
            val matches = templates.filter { candidate ->
                agrees(requireNotNull(width), candidate.table.widthMm, candidate.spanToleranceMm) &&
                    agrees(requireNotNull(length), candidate.table.heightMm, candidate.spanToleranceMm)
            }
            val mouths = measured.openings.filterValues(::reliable)
            val plausible = matches.filter { candidate ->
                mouths.all { (id, value) ->
                    agrees(value, candidate.table.pockets.getValue(id).openingMm, candidate.openingToleranceMm)
                }
            }
            val reason = when {
                plausible.isEmpty() -> Reason.UNKNOWN
                plausible.size > 1 -> Reason.AMBIGUOUS
                mouths.size < PocketId.entries.size -> Reason.NEED_POCKETS
                else -> Reason.SUGGEST
            }
            return TemplateMatch(reason, plausible)
        }
    }
}
