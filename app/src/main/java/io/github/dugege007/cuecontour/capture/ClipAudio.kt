package io.github.dugege007.cuecontour.capture

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaRecorder
import android.os.SystemClock
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.Closeable
import kotlin.concurrent.thread

internal fun Context.canRecordSound() =
    ContextCompat.checkSelfPermission(this,Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

internal class AudioUnavailable : Exception()

/** 每段一个麦克风输入。声道数由实际输入与轨道复核，不把两声道当成独立的空间测量。 */
internal class ClipAudio private constructor(
    private val input: AudioRecord, private val encoder: ControlledEncoder, private val journal: CaptureJournal,
) : Closeable {
    val channels = input.channelCount
    @Volatile var failed = false
        private set
    @Volatile private var live = false
    @Volatile var heard = false
        private set
    private var worker: Thread? = null

    fun start(originNs: Long) {
        input.startRecording()
        if (input.recordingState != AudioRecord.RECORDSTATE_RECORDING) throw AudioUnavailable()
        live = true
        worker = thread(name="clip-audio",isDaemon=true) {
            try {
                record(originNs)
            } catch (_: Exception) {
                failed = true
                journal.event("AUDIO_INTERRUPTED")
            }
        }
    }

    private fun record(originNs: Long) {
        val rate = input.sampleRate
        val buffer = ByteArray(1024*channels*2)
        var frames = 0L
        var first = -1L
        var route: Int? = null
        var lastGood = SystemClock.elapsedRealtime()
        val anchor = AudioTimestamp()
        while (live) {
            val count = input.read(buffer,0,buffer.size,AudioRecord.READ_NON_BLOCKING)
            check(count >= 0 && count%(channels*2) == 0)
            if (count == 0) {
                check(SystemClock.elapsedRealtime()-lastGood < 1500)
                Thread.sleep(4)
                continue
            }
            lastGood = SystemClock.elapsedRealtime()
            val received = SystemClock.elapsedRealtimeNanos()
            val n = count/(channels*2)
            val hasClock = input.getTimestamp(anchor,AudioTimestamp.TIMEBASE_BOOTTIME) == AudioRecord.SUCCESS &&
                anchor.nanoTime > 0 && anchor.framePosition >= 0
            val now = input.routedDevice?.type
            if (route != null && now != null && route != now) {
                journal.event("AUDIO_ROUTE_CHANGED")
                throw AudioUnavailable()
            }
            if (now != null) route = now
            if (first < 0) {
                val estimate = received-n*1_000_000_000L/rate
                val zero = if (hasClock) anchor.nanoTime-anchor.framePosition*1_000_000_000L/rate else estimate
                first = maxOf(0,zero.takeIf { it in estimate-500_000_000L..received }?.minus(originNs)
                    ?: (estimate-originNs))
            }
            val ptsUs = first/1000 + frames*1_000_000L/rate
            encoder.pcm(buffer,count,ptsUs)
            val signal = (0 until count).any { buffer[it].toInt() != 0 }
            heard = heard || signal
            val line = JSONObject()
            if (journal.full) {
                line.put("firstFrame",frames).put("frames",n).put("rate",rate).put("channels",channels)
                    .put("receivedNs",received).put("ptsUs",ptsUs).put("routeType",route)
                    .put("nonzero",signal).put("independentChannels","unknown")
                if (hasClock) line.put("position",anchor.framePosition).put("boottimeNs",anchor.nanoTime)
            }
            journal.sound(line,n,signal)
            frames += n
        }
    }

    fun stop() { live = false }

    override fun close() {
        stop()
        worker?.join(4000)
        try {
            if (input.recordingState == AudioRecord.RECORDSTATE_RECORDING) input.stop()
        } finally {
            input.release()
            encoder.use { check(worker?.isAlive != true); it.finish() }
        }
    }

    companion object {
        fun open(context: Context, stereo: Boolean, target: ClipMux, journal: CaptureJournal): ClipAudio {
            if (!context.canRecordSound()) throw AudioUnavailable()
            for (channels in if (stereo) listOf(2,1) else listOf(1)) {
                val mask = if (channels == 2) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
                for (hz in listOf(48000,44100)) {
                    val size = AudioRecord.getMinBufferSize(hz,mask,AudioFormat.ENCODING_PCM_16BIT)
                    if (size <= 0) continue
                    var input: AudioRecord? = null
                    try {
                        if (ContextCompat.checkSelfPermission(context,Manifest.permission.RECORD_AUDIO) !=
                            PackageManager.PERMISSION_GRANTED) throw AudioUnavailable()
                        input = AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
                            .setAudioFormat(AudioFormat.Builder().setSampleRate(hz).setChannelMask(mask)
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                            .setBufferSizeInBytes(maxOf(size*2,8192)).build()
                        check(input.state == AudioRecord.STATE_INITIALIZED && input.channelCount == channels)
                        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC,hz,channels)
                        format.setInteger(MediaFormat.KEY_AAC_PROFILE,MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                        format.setInteger(MediaFormat.KEY_BIT_RATE,if (channels == 2) 128000 else 80000)
                        return ClipAudio(input,ControlledEncoder(target,format,sound=true),journal)
                    } catch (_: Exception) {
                        input?.release()
                    }
                }
            }
            throw AudioUnavailable()
        }
    }
}
