package io.github.dugege007.cuecontour.core

import kotlin.math.abs

/** 原始 YUV 裁剪后直接编码。分析图先反转到缓冲方向。播放器只应用一次固定的轨道方向。 */
class VideoTransform(val crop: FrameCrop, val width: Int, val height: Int) {
    init {
        require(width > 0 && height > 0)
        val sx = crop.uprightWidth.toDouble()/width
        val sy = crop.uprightHeight.toDouble()/height
        require(abs(sx-sy)*minOf(width,height) <= maxOf(sx,sy)+1e-6)
    }

    fun encoded(p: ImagePoint): ImagePoint {
        val x = p.xPx*crop.uprightWidth/width
        val y = p.yPx*crop.uprightHeight/height
        return when (crop.clockwise) {
            90 -> ImagePoint(y,crop.height-x)
            180 -> ImagePoint(crop.width-x,crop.height-y)
            270 -> ImagePoint(crop.width-y,x)
            else -> ImagePoint(x,y)
        }
    }
}

/** 单个编码流独占，禁止复用时基。摄像头回拨时终止此流，不能通过递增帧号补时。 */
class CaptureClock {
    private var base = -1L
    private var previous = -1L
    fun next(timestampNs: Long): Long {
        require(timestampNs >= 0L)
        if (base < 0L) base = timestampNs
        val us = (timestampNs-base)/1_000L
        require(timestampNs >= base && (previous < 0L || us-previous > VideoTimeline.QUANTUM_US*2))
        previous = us
        return us
    }
}

data class VideoInput(val source: Long, val ptsUs: Long)
data class VideoSample(val index: Int, val ptsUs: Long, val input: VideoInput?, val codecUs: Long?) {
    val exact get() = input != null
}

/**
 * 只匹配同一编码器明确送入、输出并封装的样本。一次 MP4 时间刻度量化允许 12 μs 误差。
 * 有帧未编码时不影响后续帧。容器样本少了、整体平移或乱序时不能按最近时间猜源帧。
 */
object VideoTimeline {
    const val QUANTUM_US = 12L

    /** 封装前先量化到整毫秒，避免某些 MP4 写入器合并相差很小的帧时长。
     * 始终相对原点取整，误差不随片长累积。原始曝光另存，禁止从编码时间恢复 IMU 时刻。 */
    fun encodeUs(relativeUs: Long): Long {
        require(relativeUs in 0..Long.MAX_VALUE/1000)
        return ((relativeUs+500)/1000)*1000
    }

    fun verify(inputs: List<VideoInput>, outputUs: List<Long>, muxedUs: List<Long>): List<VideoSample> {
        val byTime = inputs.associateBy { it.ptsUs }
        fun unique(times: List<Long>) = times.all { it >= 0 } &&
            (1 until times.size).all { times[it]-times[it-1] > QUANTUM_US*2 }
        val consistent = outputUs.size == muxedUs.size && inputs.all { it.source > 0 } &&
            inputs.distinctBy { it.source }.size == inputs.size && unique(inputs.map { it.ptsUs }) &&
            unique(outputUs) && unique(muxedUs) && outputUs.indices.all {
                outputUs[it] in byTime && abs(muxedUs[it]-outputUs[it]) <= QUANTUM_US
            }
        return muxedUs.mapIndexed { index,time ->
            val codec = if (consistent) outputUs[index] else null
            VideoSample(index,time,byTime[codec],codec)
        }
    }
}
