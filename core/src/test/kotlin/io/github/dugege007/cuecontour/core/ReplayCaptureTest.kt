package io.github.dugege007.cuecontour.core

import java.io.*
import kotlin.test.*

class ReplayCaptureTest {
    private fun job(motion: Boolean = false, numbers: Boolean = false) = ReplayCapture.Run(
        120,90,TableProfiles.STUDY.table,0,if (motion) 0 else -1,false,numbers,true)

    private fun run(vararg rows: String, frames: Int = 1, motion: Boolean = false, numbers: Boolean = false): String {
        val target = ByteArrayOutputStream()
        val src = ByteArrayInputStream(ByteArray(120*90*3*frames))
        job(motion,numbers).process(rows.asSequence(),src,PrintStream(target))
        return target.toString("UTF-8")
    }

    @Test fun blackFramesRetainTheirOwnTimestampsWithoutManufacturingAPoseOrAReading() {
        val out = run("gyro,9000000,0,0,0","F,10000000","gravity,17000000,0,9.8,0",
            "F,40000000,110,110,60,45",frames=2,motion=true,numbers=true).trim().lines()
        assertEquals(2,out.size)
        assertTrue(out.first().contains(""""sample":0,"stamp":10000000"""))
        assertTrue(out.last().contains(""""sample":1,"stamp":40000000"""))
        assertTrue(out.last().contains(""""lens":true"""))
        assertTrue(out.all { """"mark":null,"subjects":[]""" in it })
    }

    @Test fun requiresExactlyOneTimestampPerFrameAndAnEligibleClockForMotion() {
        assertFailsWith<EOFException> { run("F,10","F,11") }
        assertFailsWith<IllegalArgumentException> { run("F,10",frames=2) }
        assertFailsWith<IllegalArgumentException> { run("F,10","F,10",frames=2) }
        assertFailsWith<IllegalArgumentException> { run("gyro,9,0,0,0","F,10") }
        assertFailsWith<IllegalArgumentException> { run("extra,9,0,0,0","F,10",motion=true) }
    }
}
