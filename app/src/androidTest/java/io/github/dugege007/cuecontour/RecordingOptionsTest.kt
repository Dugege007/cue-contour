package io.github.dugege007.cuecontour

import android.content.Context
import android.hardware.Sensor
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

    @Test fun analysisEncodingSealsSeparateClipsAndMissingFilesOnlyDisableTheirOwnMarks() {
        val archive = ClipArchive(TrainingLibrary(root))
        for (full in listOf(false,true)) {
            val choice = ClipOptions(false,true,if (full) CaptureBatch() else null)
            val ticket = archive.prepare(round.copy(number=if (full) 2 else 1),choice)
            val dir = archive.data(ticket.clip.id)
            val log = CaptureJournal(dir,ticket.clip,JSONObject().put("clock","UNKNOWN"),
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
                    log.camera(time,null,JSONObject().put("frame",i))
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
            assertEquals(clip.id,manifest.getString("clipId"))
            assertEquals(full,manifest.has("sensors"))
            assertEquals(full,File(dir,"imu.csv").exists())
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
        File(archive.data(full.id),"frames.jsonl").appendText("broken")
        val bad = archive.load().clips.single { it.id == full.id }
        assertNull(bad.summary)
        assertNotNull(bad.spec)
        assertTrue(bad.interrupted)
        archive.remove(full.id)
        assertFalse(archive.data(full.id).exists())
        assertFalse(archive.load().clips.single().interrupted)
    }
}
