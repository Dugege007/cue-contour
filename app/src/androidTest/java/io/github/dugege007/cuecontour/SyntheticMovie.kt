package io.github.dugege007.cuecontour

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.SystemClock
import java.io.File

/** 只在测试缓存生成无声移动灰阶条，既不打包视频，也不依赖拍摄权限。 */
internal fun syntheticMovie(file: File, rotation: Int = 0) {
    val width = 320
    val height = 240
    val fps = 15
    val frameCount = fps * 3
    val config = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        setInteger(MediaFormat.KEY_BIT_RATE, 360_000)
        setInteger(MediaFormat.KEY_FRAME_RATE, fps)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
    }
    val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    var track = -1
    try {
        muxer.setOrientationHint(rotation)
        encoder.configure(config, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        encoder.start()
        val info = MediaCodec.BufferInfo()
        val yuv = ByteArray(width * height * 3 / 2) { 128.toByte() }
        val start = SystemClock.elapsedRealtime()
        var frame = 0
        while (true) {
            check(SystemClock.elapsedRealtime() - start < 18000) { "合成视频编码超时" }
            if (frame <= frameCount) {
                val index = encoder.dequeueInputBuffer(10_000)
                if (index >= 0) {
                    val last = frame == frameCount
                    if (!last) {
                        val split = frame * width / frameCount
                        for (row in 0 until height) {
                            val offset = width * row
                            yuv.fill(216.toByte(), offset, offset + split)
                            yuv.fill(38, offset + split, offset + width)
                        }
                        requireNotNull(encoder.getInputBuffer(index)).apply { clear(); put(yuv) }
                    }
                    encoder.queueInputBuffer(index, 0, if (last) 0 else yuv.size, frame * 1_000_000L / fps,
                        if (last) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    frame++
                }
            }
            val next = encoder.dequeueOutputBuffer(info, 10_000)
            if (next == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                track = muxer.addTrack(encoder.outputFormat)
                muxer.start()
            } else if (next >= 0) {
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    muxer.writeSampleData(track, requireNotNull(encoder.getOutputBuffer(next)), info)
                }
                encoder.releaseOutputBuffer(next, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        }
        muxer.stop()
    } finally {
        encoder.release()
        muxer.release()
    }
}
