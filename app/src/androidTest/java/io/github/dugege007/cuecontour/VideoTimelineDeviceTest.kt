package io.github.dugege007.cuecontour

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dugege007.cuecontour.capture.*
import io.github.dugege007.cuecontour.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer

@RunWith(AndroidJUnit4::class)
class VideoTimelineDeviceTest {
    @Test fun planarCopyKeepsCropChromaOrderAndCameraBufferPosition() {
        val image = Yuv420(4,2)
        val bytes = ByteBuffer.wrap(ByteArray(80) { it.toByte() }).apply { position(1) }
        image.read(0,bytes,8,1,2,2)
        image.read(1,bytes,8,2,2,2)
        assertArrayEquals(byteArrayOf(19,20,21,22,27,28,29,30),image.y)
        assertArrayEquals(byteArrayOf(11,13),image.u)
        assertEquals(1,bytes.position())
    }

    @Test fun stridedEncoderWritesRespectBothChromaOrdersAndPartialFinalRows() {
        val image = Yuv420(6,4)
        image.u.indices.forEach { image.u[it] = (10+it).toByte(); image.v[it] = (30+it).toByte() }
        for (first in 1..2) {
            val raw = ByteBuffer.allocateDirect(16)
            repeat(raw.capacity()) { raw.put(it,99) }
            for (i in 1..2) {
                val offset = if (first == i) 2 else 3
                val plane = raw.duplicate().apply { position(offset); limit(offset+13) }
                image.write(i,plane,8,2)
                assertEquals(offset,plane.position())
                assertEquals(offset+13,plane.limit())
            }
            for (r in 0..1) for (x in 0..2) {
                val j = r*3+x
                val base = 2+r*8+x*2
                assertEquals(image.u[j],raw.get(base+if (first == 1) 0 else 1))
                assertEquals(image.v[j],raw.get(base+if (first == 2) 0 else 1))
            }
            for (i in listOf(0,1,8,9)) assertEquals(99,raw.get(i).toInt())
        }
    }

    @Test fun scanSizeClipStartsWithDeviceAvcProfileAndKeepsItsOrder() {
        val file = File.createTempFile("scan-size",".mp4",
            ApplicationProvider.getApplicationContext<Context>().cacheDir)
        try {
            val frame = Yuv420(1280,720)
            frame.u.fill(128.toByte())
            frame.v.fill(128.toByte())
            val times = listOf(0L,33_000L,67_000L,115_000L,149_000L)
            val mux = ClipMux(file,0,false)
            mux.use {
                ControlledEncoder(mux,ControlledEncoder.videoFormat(frame.width,frame.height)).use { encoder ->
                    times.forEachIndexed { i, pts ->
                        frame.y.fill((40+i*40).toByte())
                        encoder.video(frame,pts)
                    }
                    encoder.finish()
                }
            }
            val indexed = VideoTimeline.verify(times.mapIndexed { i,t -> VideoInput(i+1L,t) },
                mux.videoTimes,ClipMux.timestamps(file))
            var count = 0
            VideoFrames.decode(file) { pixels, pts ->
                assertEquals(indexed[count].ptsUs,pts)
                assertEquals(40.0+40*count,(pixels.y[5].toInt() and 255).toDouble(),8.0)
                count++
            }
            assertEquals(times.size,count)
        } finally { file.delete() }
    }

    @Test fun readableIdsSurviveThirtySecondsOfIrregularPtsMuxingAndDecode() {
        val file = File.createTempFile("clock-check",".mp4",
            ApplicationProvider.getApplicationContext<Context>().cacheDir)
        try {
            val frame = Yuv420(320,180)
            frame.u.fill(96)
            frame.v.fill(144.toByte())
            val clock = CaptureClock()
            val inputs = mutableListOf<VideoInput>()
            val mux = ClipMux(file,90,false)
            mux.use {
                ControlledEncoder(mux,ControlledEncoder.videoFormat(frame.width,frame.height)).use { encoder ->
                    for (i in 0..900) {
                        val raw = clock.next(8_000_000_000L+1_000_000_000L*i/30+(i%7)*62_500L)
                        val pts = VideoTimeline.encodeUs(raw)
                        assertTrue(kotlin.math.abs(pts-raw) <= 500)
                        if (i%89 == 77) continue
                        val serial = i+1
                        inputs += VideoInput(serial.toLong(),pts)
                        frame.y.fill(85)
                        for (bit in 0..9) for (row in 20..159) {
                            val pos = row*320+bit*32
                            frame.y.fill(if (serial and (1 shl bit) == 0) 24 else 220.toByte(),pos+4,pos+28)
                        }
                        encoder.video(frame,pts)
                    }
                    encoder.finish()
                }
            }
            val indexed = VideoTimeline.verify(inputs,mux.videoTimes,ClipMux.timestamps(file))
            assertEquals(inputs.size,indexed.size)
            var frames = 0
            VideoFrames.decode(file) { rgb,pts ->
                val actual = indexed[frames++]
                assertEquals(pts,actual.ptsUs)
                var value = 0L
                for (bit in 0..9) if ((rgb.y[90*320+bit*32+16].toInt() and 255) > 128)
                    value += (1L shl bit)
                assertEquals(value,actual.input?.source)
                assertTrue((rgb.u[50].toInt() and 255) < (rgb.v[50].toInt() and 255))
            }
            assertEquals(inputs.size,frames)
        } finally { file.delete() }
    }
}
