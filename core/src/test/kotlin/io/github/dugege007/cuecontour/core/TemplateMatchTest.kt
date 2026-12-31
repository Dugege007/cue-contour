package io.github.dugege007.cuecontour.core

import kotlin.test.*

class TemplateMatchTest {
    private val study = TableProfiles.STUDY.table
    private val other = TableProfiles.HUACAI.table
    private val templates = listOf(study, other).map { TableTemplate(it, 2.0, .5) }
    private fun observed(mm: Double, error: Double = .2) = Dimension(mm, Evidence.MEASURED, "independent", error)
    private val known = TableMeasures(observed(1260.0), observed(2540.0),
        study.pockets.mapValues { observed(it.value.openingMm) })

    @Test
    fun aRectangleCannotProveTheModelEvenIfThereIsOnlyOneLocalCandidate() {
        val noScale = known.copy(width = TableShape.template(study).width)
        assertEquals(TemplateMatch.Reason.NO_SCALE, TemplateMatch.compare(noScale, templates).reason)
        val noPocket = known.copy(openings = emptyMap())
        assertEquals(TemplateMatch.Reason.NEED_POCKETS, TemplateMatch.compare(noPocket, templates).reason)
        val wide = noPocket.copy(width = observed(1265.0, 6.0))
        val ambiguous = TemplateMatch.compare(wide, templates)
        assertEquals(TemplateMatch.Reason.AMBIGUOUS, ambiguous.reason)
        assertNull(ambiguous.suggestion)
        val singleViewFit = known.copy(length = Dimension(2540.0, Evidence.FIT, "one", .1, views = 1))
        assertNull(TemplateMatch.compare(singleViewFit, templates).suggestion)
    }

    @Test
    fun independentWidthsAndSixMouthsSelectBothKnownTemplatesInEitherOrder() {
        for (template in templates) {
            val spec = template.table
            val measured = TableMeasures(observed(spec.widthMm + 1), observed(spec.heightMm - .75),
                spec.pockets.mapValues { observed(it.value.openingMm + .25) })
            for (catalogue in listOf(templates, templates.reversed())) {
                assertSame(spec, TemplateMatch.compare(measured, catalogue).suggestion)
                val missing = measured.copy(openings = measured.openings - PocketId.TOP_RIGHT)
                assertNull(TemplateMatch.compare(missing, catalogue).suggestion)
            }
        }
    }

    @Test
    fun pocketConflictUnknownSizeAndOverlappingCataloguesRequireManualSelection() {
        val wrong = known.copy(openings = known.openings + (PocketId.MIDDLE_RIGHT to observed(98.0)))
        assertEquals(TemplateMatch.Reason.UNKNOWN, TemplateMatch.compare(wrong, templates).reason)
        assertEquals(TemplateMatch.Reason.UNKNOWN,
            TemplateMatch.compare(known.copy(width = observed(1200.0)), templates).reason)
        val sameSize = TableSpec(1260.0,2540.0,57.15, other.pockets.mapValues { (id,p) ->
            p.copy(entry = study.pockets.getValue(id).entry)
        }, "similar")
        val alsoFits = TableTemplate(sameSize, 1.0, 2.0)
        assertNull(TemplateMatch.compare(known, templates + alsoFits).suggestion)
        assertSame(study, TemplateMatch.compare(known, templates).suggestion)
    }
}
