package io.github.dugege007.cuecontour

import android.content.Context
import android.hardware.Sensor
import android.hardware.camera2.CameraCharacteristics as C
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dugege007.cuecontour.capture.*
import io.github.dugege007.cuecontour.core.*
import io.github.dugege007.cuecontour.history.*
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

@RunWith(AndroidJUnit4::class)
class RecordingOptionsTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val name = "test-${newId()}"
    private val root by lazy { File(context.cacheDir,name) }
    private val store by lazy { context.getSharedPreferences(name,Context.MODE_PRIVATE) }
    private val round = ScanRound(newId(),1)
    @After fun clearTestData() {
        context.deleteSharedPreferences(name)
        root.deleteRecursively()
    }

    @Test fun encoderReplacesOnlyWaitingBusyFramesWhenFull() {
        val archive = ClipArchive(TrainingLibrary(root))
        val ticket = archive.prepare(round,ClipOptions(false,true,CaptureBatch()))
        val journal = CaptureJournal(archive.data(ticket.clip.id),ticket.clip,JSONObject(),
            TableProfiles.STUDY.table,"test",false)
        val recording = ScanRecording(context,ticket,journal)
        val crop = FrameCrop(0,0,640,360,0)
        try {
            var copies = 0
            fun push(time: Long, analyze: Boolean) =
                requireNotNull(recording.offer(time,crop,null,analyze) { copies++ })
            val first = push(10,false)
            val a = push(20,false)
            val b = push(30,false)
            assertNull(b.skip)
            assertEquals("queue_full",push(35,false).skip)
            assertEquals(3,copies)
            assertNull(push(40,true).skip)
            assertEquals("analysis_priority",b.skip)
            assertNull(a.skip)
            assertNull(push(50,true).skip)
            assertEquals("analysis_priority",a.skip)
            assertEquals("queue_full",push(60,true).skip)
            assertNull(first.skip)
            assertEquals(5,copies)
        } finally {
            recording.stop()
            journal.close()
        }
    }

    @Test fun cameraDoesNotPrepareOldFramesWhileAnalysisIsRunning() {
        val busy = CountDownLatch(1)
        val unlock = CountDownLatch(1)
        val completed = CountDownLatch(1)
        val slot = AnalysisSlot()
        val caller = Thread.currentThread()
        try {
            assertTrue(slot.dispatch(true) {
                assertSame(caller,Thread.currentThread())
                Runnable {
                    if (Thread.currentThread() !== caller) busy.countDown()
                    if (unlock.await(5,TimeUnit.SECONDS)) completed.countDown()
                }
            })
            assertTrue(busy.await(2,TimeUnit.SECONDS))
            repeat(10) {
                assertFalse(slot.dispatch(true) { error("不应复制或占用快门") })
            }
            unlock.countDown()
            assertTrue(completed.await(2,TimeUnit.SECONDS))
            var claimed = false
            val end = System.nanoTime()+2_000_000_000L
            while (!claimed && System.nanoTime() < end) {
                slot.dispatch(false) { Runnable { claimed = true } }
                Thread.yield()
            }
            assertTrue(claimed)
            assertFails { slot.dispatch(false) { error("取图失败") } }
            assertTrue(slot.dispatch(false) { null })
            assertFails { slot.dispatch(false) { Runnable { error("计算失败") } } }
            assertTrue(slot.dispatch(false) { null })
        } finally {
            unlock.countDown()
            slot.close()
        }
        assertFalse(slot.dispatch(false) { error("关闭后不可继续") })
    }

    @Test fun pastDeadlineIsDiagnosticOnlyAndNeverLeaksIntoOrdinaryClips() {
        val crop = FrameCrop(0,0,800,450,0)
        val trace = AnalysisTrace().apply {
            result = "ANALYSIS_LATE"
            preparedNs = 10L
            workNs = 20L
            tableNs = 290_000_000L
            followNs = 291_000_000L
            measured = AlignmentState.TRACKING.name
        }
        val missing = ArRecord(null,null,null,292_000_000L,293_000_000L,trace=trace)
        val full = missing.encode(7,true,crop)
        assertFalse(missing.marked)
        assertEquals("NO_ANALYSIS",full.getString("state"))
        assertEquals("ANALYSIS_LATE",full.getJSONObject("analysis").getString("result"))
        assertEquals("TRACKING",full.getJSONObject("analysis").getString("measured"))
        assertFalse(full.has("rails16"))
        val ordinary = missing.encode(7,false,crop)
        for (key in listOf("analysis","state","readyNs","publishedNs")) assertFalse(ordinary.has(key))
    }

    @Test fun preferencesAreIndependentAndTemporarySilenceDoesNotChangeThem() {
        val pref = RecordingPreferences(store)
        assertEquals(ClipOptions(true,true),pref.read())
        assertFalse(pref.read(true).audio)
        val first = pref.batch()
        for (sound in listOf(false,true)) for (ar in listOf(false,true)) {
            pref.setAr(ar)
            pref.setAudio(false,sound)
            val restored = RecordingPreferences(store)
            val option = restored.read()
            assertEquals(ClipOptions(sound,ar),option)
            assertFalse(option.silent().audio)
            assertEquals(sound,option.silent().requestedAudio)
            assertEquals(option,ClipOptions.read(option.json()))
            assertFalse(restored.read(true).audio)
        }
        pref.setAudio(true,true)
        pref.setStereo(false)
        assertFalse(pref.read(true).stereo)
        pref.save(first.copy(venue=22,game=48))
        assertEquals(first.id,RecordingPreferences(store).read(true).batch?.id)
        assertEquals(48,RecordingPreferences(store).read(true).batch?.game)
        assertEquals(ClipOptions(true,true),pref.read())
        assertFails { CaptureBatch("../outside") }
        assertFails { ClipOptions(false,true,stereo=true) }
    }

    private fun assertFails(check: () -> Unit) = assertTrue(runCatching(check).isFailure)

    @Test fun permissionResultCannotStartTwiceOrAfterCancellationBackgroundOrDifferentRound() {
        val gate = RecordPermissionGate()
        val id = gate.begin(round)
        gate.result(id,true)
        assertNull(gate.consume(round,false,true))
        assertEquals(true,gate.consume(round,true,true))
        gate.result(id,true)
        assertNull(gate.consume(round,true,true))
        gate.result(gate.begin(round),true)
        assertNull(gate.consume(round.copy(number=2),true,true))
        val cancelled = gate.begin(round)
        gate.clear()
        val next = gate.begin(round)
        gate.result(cancelled,true)
        assertNull(gate.consume(round,true,true))
        gate.result(next,false)
        assertEquals(false,gate.consume(round,true,true))
        gate.result(gate.begin(round),true)
        assertEquals(false,gate.consume(round,true,false))
    }

    @Test fun missingOrExclusiveDepthAndFrontCamerasStayOnNormalCapture() {
        val pass = intArrayOf(C.REQUEST_AVAILABLE_CAPABILITIES_DEPTH_OUTPUT)
        assertTrue(DepthCamera.canPair(C.LENS_FACING_BACK,270,pass,false))
        assertFalse(DepthCamera.canPair(C.LENS_FACING_FRONT,270,pass,false))
        assertFalse(DepthCamera.canPair(C.LENS_FACING_BACK,90,pass,true))
        assertFalse(DepthCamera.canPair(C.LENS_FACING_BACK,0,pass,null))
        assertFalse(DepthCamera.canPair(C.LENS_FACING_BACK,180,null,false))
        assertFalse(DepthCamera.canPair(C.LENS_FACING_BACK,null,pass,false))
    }

    private fun depth(time: Long): Depth16Plane {
        val memory = ByteBuffer.allocate(14).order(ByteOrder.LITTLE_ENDIAN)
        memory.position(2)
        for (v in listOf(0,54,65280,0x2000+255,0x4000+32)) memory.putShort(v.toShort())
        memory.position(2)
        return Depth16Plane.copy(time,2,2,6,2,memory)
    }

    @Test fun depthStripsPaddingAndDecodesZeroDistanceAndZeroConfidenceSeparately() {
        val sample = depth(0)
        assertEquals(2,sample.valid)
        assertEquals(1,sample.high)
        assertArrayEquals(byteArrayOf(0,0,54,0,-1,32,32,64),sample.bytes)
        assertFails { Depth16Plane.copy(0,2,2,6,2,ByteBuffer.allocate(9)) }
        assertFails { Depth16Plane.copy(0,2,2,6,1,ByteBuffer.allocate(12)) }
        assertFails { Depth16Plane.copy(0,2,2,3,2,ByteBuffer.allocate(12)) }
        assertFails { Depth16Plane.copy(-1,2,2,6,2,ByteBuffer.allocate(12)) }
    }

    @Test fun analysisEncodingSealsSeparateClipsAndMissingFilesOnlyDisableTheirOwnMarks() {
        val archive = ClipArchive(TrainingLibrary(root))
        for (full in listOf(false,true)) {
            val choice = ClipOptions(false,true,if (full) CaptureBatch() else null)
            val ticket = archive.prepare(round.copy(number=if (full) 2 else 1),choice)
            val dir = archive.data(ticket.clip.id)
            val log = CaptureJournal(dir,ticket.clip,JSONObject().put("clock","UNKNOWN").put("depthStatus","paired_session"),
                TableProfiles.STUDY.table,"test",false)
            val recording = ScanRecording(context,ticket,log)
            val ready = CountDownLatch(1)
            val result = FutureTask { recording.run { _,_ -> ready.countDown() } }
            thread { result.run() }
            try {
                val origin = log.startNs
                val epoch = Any()
                for (i in 0..13) {
                    val crop = FrameCrop(0,0,320,180,if (i<6) 90 else 270)
                    val time = origin+i*67_051_003L
                    val e = requireNotNull(recording.offer(time,crop,null) {
                        it.y.fill((36+i*4).toByte())
                        it.u.fill((-128).toByte())
                        it.v.fill((-128).toByte())
                    })
                    log.sensor(Sensor.TYPE_GYROSCOPE,time,time+2010,3,floatArrayOf(.1f,1f,2f))
                    if (i != 6) log.camera(time,null,JSONObject().put("frame",i))
                    if (i == 8) log.camera(time,"private-id",JSONObject().put("frame",99))
                    if (i != 12) log.depth(time) { depth(time) }
                    if (i == 0) log.depth(time) { error("duplicate") }
                    if (i == 12) log.depth(time+1) { depth(time+1) }
                    e.publish(TrackingPreview(epoch,time+250_000_000,crop,AlignmentState.FIND_TABLE,null,null),time)
                    if (i == 0) assertTrue(ready.await(10,TimeUnit.SECONDS))
                    Thread.sleep(60)
                }
            } finally { recording.stop() }
            assertTrue(result.get(10,TimeUnit.SECONDS))
            val clip = requireNotNull(archive.finish(ticket.clip.id,false))
            assertFalse(clip.interrupted)
            assertEquals(90,clip.spec?.rotation)
            assertEquals(0,clip.spec?.channels)
            assertTrue(requireNotNull(clip.summary).paired > 6)
            assertFalse(clip.arAvailable)
            val manifest = JSONObject(File(dir,"manifest.json").readText())
            val info = requireNotNull(ClipHealth.read(archive,clip))
            assertTrue(info.coverage.endsWith("AR 0 帧"))
            assertEquals(0,manifest.getInt("markRuns"))
            assertEquals(0,manifest.getJSONArray("markRangesUs").length())
            if (full) {
                val details = requireNotNull(info.sensors)
                assertTrue("陀螺仪 14" in details && "惯性数据缺项" in details && "深度 7 帧" in details)
                val matched = File(dir,"frames.jsonl").readLines().map(::JSONObject).count {
                    it.optBoolean("paired") && it.has("camera")
                }
                assertEquals(matched,manifest.getInt("cameraSamples"))
                assertTrue("相机匹配 $matched/" in details)
            } else assertNull(info.sensors)
            assertEquals(clip.id,manifest.getString("clipId"))
            assertEquals(full,manifest.has("sensors"))
            assertEquals(full,File(dir,"imu.csv").exists())
            assertEquals(full,File(dir,"camera.jsonl").exists())
            assertEquals(full,File(dir,"depth/D0001.bin").exists())
            if (full) {
                val records = File(dir,"camera.jsonl").readLines()
                assertEquals(14,records.size)
                assertTrue(records.none { "private-id" in it })
                val written = manifest.getJSONObject("depth")
                assertEquals(7,written.getInt("stored"))
                assertEquals(6,written.getInt("sameImageTime"))
                assertEquals(4,written.getInt("timeMatched"))
                assertEquals(1,written.getInt("rejected"))
                assertFalse(written.getBoolean("registered"))
                assertEquals(56L,File(dir,"depth/D0001.bin").length())
                val output = File(root,"depth-test.zip")
                output.outputStream().use { ClipExport(archive,root).write(ExportSelection(listOf(clip),true,false),it) }
                ZipFile(output).use { zip ->
                    val prefix = "clips/${clip.id}/"
                    assertEquals(56L,zip.getEntry(prefix+"depth/D0001.bin").size)
                    assertNotNull(zip.getEntry(prefix+"camera.jsonl"))
                    assertNotNull(zip.getEntry(prefix+"depth/index.jsonl"))
                }
            }
            assertFalse(File(dir,"audio.jsonl").exists())
            val first = JSONObject(File(dir,"frames.jsonl").readLines().first())
            assertEquals(full,first.has("camera"))
            assertEquals(full,first.has("captureNs"))
            assertFalse(first.getBoolean("draw"))
            if (full) {
                assertEquals("unmapped",manifest.getString("imuSync"))
                assertEquals(15,File(dir,"imu.csv").readLines().size)
            }
        }
        val prior = archive.load().clips
        assertEquals(2,prior.size)
        val full = prior.single { it.options?.full == true }
        val side = File(archive.data(full.id),"depth/D0001.bin")
        val bytes = side.readBytes()
        side.appendBytes(byteArrayOf(42))
        assertTrue(archive.load().clips.single { it.id == full.id }.interrupted)
        side.writeBytes(bytes)
        assertFalse(archive.load().clips.single { it.id == full.id }.interrupted)
        File(archive.data(full.id),"frames.jsonl").appendText("broken")
        val bad = archive.load().clips.single { it.id == full.id }
        assertNull(bad.summary)
        assertNotNull(bad.spec)
        assertTrue(bad.interrupted)
        val good = prior.single { it.id != bad.id }
        val mixed = listOf(good,bad)
        assertFails { ExportSelection(mixed,false,false) }
        val selection = ExportSelection(mixed,false,false,recoverInterrupted=true)
        val output = File(root,"mixed-check.zip")
        output.outputStream().use { ClipExport(archive,root).write(selection,it) }
        ZipFile(output).use { zip ->
            fun entry(clip: Clip, name: String) = zip.getEntry("clips/${clip.id}/$name")
            for (item in mixed) {
                assertNotNull(entry(item,"original.mp4"))
                val meta = zip.getInputStream(entry(item,"manifest.json")).bufferedReader().use { it.readText() }
                assertEquals(item.interrupted,JSONObject(meta).optBoolean("rawOnly"))
            }
            assertNotNull(entry(good,"frames.jsonl"))
            assertNull(entry(bad,"frames.jsonl"))
            assertNull(entry(bad,"imu.csv"))
        }
        archive.remove(full.id)
        assertFalse(archive.data(full.id).exists())
        assertFalse(archive.load().clips.single().interrupted)
    }
}
