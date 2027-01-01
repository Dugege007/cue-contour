package io.github.dugege007.cuecontour.core

import kotlin.test.*

class VideoTimelineTest {
    @Test fun publicSampleSkipsTheUnencodedImage() {
        val clock = CaptureClock()
        val records = requireNotNull(javaClass.getResourceAsStream("/sync-v1.csv"))
            .bufferedReader().use { it.readLines() }.drop(2).map { it.split(",") }
        val input = records.map {
            val pts = clock.next(it[1].toLong())
            assertEquals(it[2].toLong(),pts)
            VideoInput(it.first().toLong(),pts)
        }
        val output = input.filter { it.source != 4L }.map { it.ptsUs }
        val samples = VideoTimeline.verify(input,output,records.mapNotNull { it.last().toLongOrNull() })
        assertEquals(listOf(1L,2L,3L,5L,6L),samples.map { it.input?.source })
    }

    @Test fun thirtySecondsWithGapsAndQuantizationNeverBorrowsTheNeighbour() {
        val frames = CaptureClock()
        val source = List(901) { i -> VideoInput(i+1L,frames.next(8_000_000_000L+i*1_000_000_000L/30)) }
        val written = source.filter { it.source%17 != 0L }
        val pts = written.map { it.ptsUs }
        val file = pts.map { (it+5)/11*11 }
        val samples = VideoTimeline.verify(source,pts,file)
        assertEquals(written,samples.map { it.input })
        assertEquals(file,samples.map { it.ptsUs })
        assertTrue(samples.all { it.exact })
        val reset = CaptureClock()
        assertEquals(0L,reset.next(100_000_000))
        assertFailsWith<IllegalArgumentException> { reset.next(90_000_000) }
        assertFailsWith<IllegalArgumentException> { reset.next(100_000_999) }
    }

    @Test fun duplicateShiftedAmbiguousAndReorderedSamplesNeverInheritMarks() {
        val t = listOf(0L,33_333L,66_666L,100_000L)
        val source = t.mapIndexed { i,pts -> VideoInput(i+1L,pts) }
        for (bad in listOf(t.drop(1),t.reversed(),listOf(0L,33_333L,33_333L,100_000L),
                t.map { it+33_333 },t.map { it+13 })) {
            assertTrue(VideoTimeline.verify(source,t,bad).none { it.exact })
            assertTrue(VideoTimeline.verify(source,bad,t).none { it.exact })
        }
        assertTrue(VideoTimeline.verify(source+source.last(),t,t).none { it.exact })
        assertTrue(VideoTimeline.verify(source,t.map { it+1 },t).none { it.exact })
    }

    @Test fun sameCropRotationAndScaledEdgesMapToRawVideoRegardlessOfDisplayOrientation() {
        for (angle in listOf(0,90,180,270)) {
            val crop = FrameCrop(20,14,1920,1080,angle)
            val transform = VideoTransform(crop,if (angle%180 == 0) 800 else 450,
                if (angle%180 == 0) 450 else 800)
            for (p in listOf(ImagePoint(.5,.5),ImagePoint(1541.1,910.0),ImagePoint(1920.0,1080.0))) {
                val u = crop.rotate(ImagePoint(p.xPx+20,p.yPx+14))
                val raw = transform.encoded(ImagePoint(u.xPx/2.4,u.yPx/2.4))
                assertEquals(p.xPx,raw.xPx,1e-7)
                assertEquals(p.yPx,raw.yPx,1e-7)
            }
            assertFailsWith<IllegalArgumentException> { VideoTransform(crop,840,840) }
        }
    }
}
