package io.github.dugege007.cuecontour.core

import java.io.ByteArrayOutputStream
import java.io.PrintStream
import kotlin.test.*

class ReplayPatchesTest {
    @Test fun aLabelledCircleOnlySuppliesGeometryAndMustHaveTheRightDecodedImage() {
        val bytes = ByteArray(64*64*3) { if (it%3 == 0) 210.toByte() else 30 }
        val line = "27\t32\t32\t14"
        fun inspect(plan: String, rgb: ByteArray): String {
            val buffer = ByteArrayOutputStream()
            PrintStream(buffer).use { ReplayPatches.measure(64,64,plan.lineSequence(),rgb.inputStream(),it) }
            return buffer.toString(Charsets.UTF_8)
        }
        val result = inspect(line,bytes)
        assertTrue(result.contains(""""sample":27"""))
        assertTrue(result.contains(""""digit":null"""))
        assertTrue(result.contains("SOLID"))
        assertFails { inspect("$line\t3",bytes) }
        assertFails { inspect("$line\n$line",bytes+bytes) }
        assertFails { inspect(line,bytes.copyOf(54)) }
        assertFails { inspect(line,bytes+bytes) }
    }
}
