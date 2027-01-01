package io.github.dugege007.cuecontour.capture

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import java.io.File

/** 按容器的真实采样时间离线读取。输出仍在编码方向，帧仅在回调期间有效。 */
internal object VideoFrames {
    fun decode(file: File, consume: (Yuv420,Long) -> Unit) {
        val source = MediaExtractor()
        try {
            source.setDataSource(file.path)
            val track = (0 until source.trackCount).single {
                source.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            }
            source.selectTrack(track)
            val format = source.getTrackFormat(track)
            format.setInteger(MediaFormat.KEY_ROTATION,0)
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            val frame = Yuv420(format.getInteger(MediaFormat.KEY_WIDTH),format.getInteger(MediaFormat.KEY_HEIGHT))
            val decoder = MediaCodec.createDecoderByType(requireNotNull(format.getString(MediaFormat.KEY_MIME)))
            try {
                decoder.configure(format,null,null,0)
                decoder.start()
                val info = MediaCodec.BufferInfo()
                var sent = false
                var progress = SystemClock.elapsedRealtime()
                while (true) {
                    check(SystemClock.elapsedRealtime()-progress < 5000) { "解码等待超时" }
                    val index = if (sent) -1 else decoder.dequeueInputBuffer(2_000L)
                    if (index >= 0) {
                        val buffer = requireNotNull(decoder.getInputBuffer(index))
                        val count = source.readSampleData(buffer,0)
                        if (count < 0) {
                            decoder.queueInputBuffer(index,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            sent = true
                        } else {
                            decoder.queueInputBuffer(index,0,count,source.sampleTime,0)
                            source.advance()
                        }
                    }
                    val out = decoder.dequeueOutputBuffer(info,if (sent) 10_000L else 2_000L)
                    if (out < 0) continue
                    try {
                        if (info.size > 0) frame.copyFrom(requireNotNull(decoder.getOutputImage(out)))
                    } finally { decoder.releaseOutputBuffer(out,false) }
                    if (info.size > 0) consume(frame,info.presentationTimeUs)
                    progress = SystemClock.elapsedRealtime()
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
                decoder.stop()
            } finally { decoder.release() }
        } finally { source.release() }
    }
}
