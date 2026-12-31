package io.github.dugege007.cuecontour.core

import kotlin.test.*

class HallAuditTest {
    private val layout = "CUE,645.0,1490.0;EIGHT,1102.0,149.0;SOLID,62.0,1110.0"

    @Test
    fun distancesAreMeasuredByPositionWithoutAssumingOutputOrder() {
        assertEquals(listOf(.0,.0,.0),HallAudit.errors(101,layout))
        assertEquals(listOf(.0,.0,3.0),HallAudit.errors(102,layout))
    }

    @Test
    fun wrongClassMissingExtraNonFiniteAndOffCenterFail() {
        for (line in listOf(layout.replace("CUE","EIGHT"),layout.substringBeforeLast(';'),
            layout+";CUE,646,1490",layout.replace("645.0","NaN"),layout.replace("62.0","91.0"))) {
            assertFailsWith<IllegalArgumentException> { HallAudit.errors(101,line) }
        }
    }
}
