package io.github.dugege007.cuecontour.capture

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.os.SystemClock
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer

/** 音视频各只有一个写入者，先等实际格式，再开始 MP4。等待队列设上限，满时安全结束。 */
internal class ClipMux(file: File, rotation: Int, private val audio: Boolean) : Closeable {
    private val target = MediaMuxer(file.path,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private val tracks = mutableMapOf<Boolean,Int>()
    private class Packet(val sound: Boolean, val bytes: ByteArray, val pts: Long, val flags: Int)
    private val waiting = ArrayDeque<Packet>()
    private var waitingBytes = 0
    private var started = false
    private var closed = false
    private val last = mutableMapOf<Boolean,Long>()
    val videoTimes = ArrayList<Long>()
    var audioSamples = 0
        private set

    init {
        try { target.setOrientationHint(rotation) }
        catch (failure: Exception) { target.release(); throw failure }
    }

    @Synchronized
    fun format(sound: Boolean, format: MediaFormat) {
        check(!closed && !started && (!sound || audio) && sound !in tracks)
        tracks[sound] = target.addTrack(format)
        if (false in tracks && (!audio || true in tracks)) {
            target.start()
            started = true
            while (waiting.isNotEmpty()) {
                val p = waiting.removeFirst()
                sample(p.sound,ByteBuffer.wrap(p.bytes),MediaCodec.BufferInfo().apply {
                    set(0,p.bytes.size,p.pts,p.flags)
                })
            }
            waitingBytes = 0
        }
    }

    @Synchronized
    fun sample(sound: Boolean, bytes: ByteBuffer, info: MediaCodec.BufferInfo) {
        check(!closed && sound in tracks)
        if (info.size <= 0 || info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) return
        if (sound && info.presentationTimeUs < 0) return // AAC 编码预滚
        check(info.presentationTimeUs > (last[sound] ?: -1L))
        if (!started) {
            check(waiting.size < 180 && waitingBytes+info.size <= 6*1024*1024)
            val data = ByteArray(info.size)
            bytes.duplicate().apply { position(info.offset); get(data) }
            waiting.addLast(Packet(sound,data,info.presentationTimeUs,info.flags))
            waitingBytes += info.size
            return
        }
        target.writeSampleData(tracks.getValue(sound),bytes,info)
        last[sound] = info.presentationTimeUs
        if (sound) audioSamples++ else videoTimes.add(info.presentationTimeUs)
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        try { if (started) target.stop() } finally { target.release() }
    }

    companion object {
        fun timestamps(file: File): List<Long> {
            val reader = MediaExtractor()
            try {
                reader.setDataSource(file.path)
                reader.selectTrack((0 until reader.trackCount).single {
                    reader.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
                })
                return buildList {
                    while (reader.sampleTime >= 0) {
                        add(reader.sampleTime)
                        if (!reader.advance()) break
                    }
                }
            } finally { reader.release() }
        }
    }
}

/** 对同一送入缓冲显式设定 PTS，一次只从一个线程调用。编码或排空超时不阻塞相机线程。 */
internal class ControlledEncoder(
    private val mux: ClipMux, format: MediaFormat, private val sound: Boolean = false,
) : Closeable {
    private val codec = MediaCodec.createEncoderByType(requireNotNull(format.getString(MediaFormat.KEY_MIME)))
    private val info = MediaCodec.BufferInfo()
    private var lastUs = -1L
    private var ended = false

    init {
        try {
            if (!sound) configureAvc(format)
            codec.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
        } catch (failure: Exception) {
            codec.release()
            throw failure
        }
    }

    private fun configureAvc(format: MediaFormat) {
        // 部分旧 OMX 组件只接受成对的 profile 和 level。以实际选中的编码器为准。
        val baseline = MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline
        if (Build.VERSION.SDK_INT < 29) {
            val level = runCatching {
                codec.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
                    .profileLevels.filter { it.profile == baseline && it.level > 0 }.maxOfOrNull { it.level }
            }.getOrNull() ?: return // 让设备自行选档，输出仍需通过逐样本顺序检查。
            format.setInteger(MediaFormat.KEY_LEVEL,level)
        }
        format.setInteger(MediaFormat.KEY_PROFILE,baseline)
    }

    private fun drain(block: Boolean = false) {
        var wait = if (block) 10_000L else 0L
        while (!ended) {
            val index = codec.dequeueOutputBuffer(info,wait)
            wait = 0L
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> mux.format(sound,codec.outputFormat)
                index >= 0 -> try {
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0)
                        mux.sample(sound,requireNotNull(codec.getOutputBuffer(index)),info)
                    ended = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                } finally { codec.releaseOutputBuffer(index,false) }
            }
        }
    }

    private fun input(): Int {
        val start = SystemClock.elapsedRealtime()
        while (!ended && SystemClock.elapsedRealtime()-start < 2500) {
            drain()
            val index = codec.dequeueInputBuffer(5_000L)
            if (index >= 0) return index
        }
        error("编码输入等待超时")
    }

    fun video(frame: Yuv420, ptsUs: Long) {
        check(!sound && ptsUs > lastUs)
        val index = input()
        frame.copyTo(requireNotNull(codec.getInputImage(index)))
        codec.queueInputBuffer(index,0,frame.bytes,ptsUs,0)
        lastUs = ptsUs
        drain()
    }

    fun pcm(data: ByteArray, count: Int, ptsUs: Long) {
        check(sound && ptsUs > lastUs)
        val index = input()
        requireNotNull(codec.getInputBuffer(index)).apply { clear(); put(data,0,count) }
        codec.queueInputBuffer(index,0,count,ptsUs,0)
        lastUs = ptsUs
        drain()
    }

    fun finish() {
        if (ended || lastUs < 0) return
        codec.queueInputBuffer(input(),0,0,lastUs+1,MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        val start = SystemClock.elapsedRealtime()
        while (!ended) {
            check(SystemClock.elapsedRealtime()-start < 4000) { "封装等待超时" }
            drain(block=true)
        }
    }

    override fun close() {
        try { codec.stop() } finally { codec.release() }
    }

    companion object {
        fun videoFormat(width: Int, height: Int): MediaFormat =
            MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,width,height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_BIT_RATE,(width*height*5).coerceIn(900_000,16_000_000))
                setInteger(MediaFormat.KEY_FRAME_RATE,30)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1)
            }
    }
}
