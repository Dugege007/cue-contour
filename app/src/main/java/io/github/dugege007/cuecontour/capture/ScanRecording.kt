package io.github.dugege007.cuecontour.capture

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import io.github.dugege007.cuecontour.core.CaptureClock
import io.github.dugege007.cuecontour.core.VideoTimeline
import io.github.dugege007.cuecontour.core.FrameCrop
import io.github.dugege007.cuecontour.history.ClipTicket
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/** 分析线程只做一次有界复制，媒体编码和日志在各自的线程上排空。 */
internal class ScanRecording(
    private val context: Context, private val ticket: ClipTicket, val journal: CaptureJournal,
) {
    private class Pending(val entry: Exposure, val pixels: Yuv420, val analyzed: Boolean)
    private val pending = ArrayBlockingQueue<Pending>(3)
    private val free = ArrayBlockingQueue<Yuv420>(4)
    private val options = requireNotNull(ticket.clip.options)
    @Volatile private var stopped = false
    @Volatile private var failed = false
    @Volatile private var audio: ClipAudio? = null
    @Volatile var failure = "录像未完成，请检查相机和存储空间"
        private set
    @Volatile var quiet = false
        private set
    private var next = 0L
    private var allocated = 0
    private var firstCrop: FrameCrop? = null
    private var lastTime = -1L

    fun stop() {
        stopped = true
        audio?.stop()
    }

    /** 每个提交分析的源帧都有编号。队列满时不等待，明确记下未编码的底图。 */
    fun receive(image: ColorInput, analyze: Boolean): Exposure? {
        if (stopped) return null
        val c = image.cropRect
        val crop = FrameCrop(c.left,c.top,c.width(),c.height(),image.clockwise)
        val matrix = if (journal.full) image.transform?.let { m ->
            FloatArray(9).also(m::getValues).takeIf { a -> a.all(Float::isFinite) }
        } else null
        return offer(image.stamp,crop,matrix,analyze) { it.copyFrom(image,crop) }
    }

    internal fun offer(
        stamp: Long, crop: FrameCrop, matrix: FloatArray?, analyze: Boolean = true, copy: (Yuv420) -> Unit,
    ): Exposure? {
        if (stopped) return null
        val entry = Exposure(++next,stamp,SystemClock.elapsedRealtimeNanos(),crop,matrix,journal)
        val original = firstCrop ?: crop.also { firstCrop = it }
        journal.source(entry)
        if (stamp <= lastTime || stamp < 0 || (lastTime >= 0 && stamp-lastTime > 3_000_000_000L) ||
            next > 120_000 || crop.width != original.width || crop.height != original.height ||
            crop.width%2 != 0 || crop.height%2 != 0 || crop.width.toLong()*crop.height > 4096L*2160) {
            entry.skip = "clock_or_geometry_changed"
            failed = true
            stop()
            return entry
        }
        lastTime = stamp
        // 只在拥堵已发生时让分析帧优先。拿回尚未送编码的最后一张忙帧，首张和已经出队的画面不动。
        val spare = if (analyze && pending.remainingCapacity() == 0) {
            pending.lastOrNull { !it.analyzed && it.entry.id != 1L }?.takeIf { pending.remove(it) }
        } else null
        if (spare != null) {
            spare.entry.skip = "analysis_priority"
            journal.event("DROP",spare.entry.id,spare.entry.skip)
        }
        val frame = spare?.pixels ?: free.poll() ?: if (allocated < 4) {
            allocated++
            Yuv420(crop.width,crop.height)
        } else null
        if (frame != null && pending.remainingCapacity() > 0) {
            try {
                copy(frame)
                if (!stopped && pending.offer(Pending(entry,frame,analyze))) return entry
            } catch (_: RuntimeException) {
                entry.skip = "copy_failed"
                failed = true
                stop()
            }
        }
        if (frame != null) free.offer(frame)
        if (entry.skip == null) entry.skip = if (stopped) "ended" else "queue_full"
        journal.event("DROP",entry.id,entry.skip)
        return entry
    }

    /** 返回正常封装与清单核验结果。失败时上层仍检查并保留能播放的原片。 */
    fun run(status: (Long,Int) -> Unit): Boolean {
        val clock = CaptureClock()
        var mux: ClipMux? = null
        var rotation = 0
        var channels = 0
        var lastNotice = -1L
        var lastCheck = 0L
        var lastSample = SystemClock.elapsedRealtime()
        val power = context.getSystemService(PowerManager::class.java)
        try {
            var first: Pending? = null
            while (!stopped && first == null && SystemClock.elapsedRealtime()-lastSample < 10_000L)
                first = pending.poll(100,TimeUnit.MILLISECONDS)
            if (first == null || stopped) return false
            val pixels = first.pixels
            rotation = first.entry.crop.clockwise
            val origin = first.entry.let { e ->
                e.timeNs.takeIf { journal.realtime && it in e.receivedNs-500_000_000L..e.receivedNs } ?: e.receivedNs
            }
            val target = ClipMux(ticket.file,rotation,options.audio)
            mux = target
            target.use {
                val video = try {
                    ControlledEncoder(target,ControlledEncoder.videoFormat(pixels.width,pixels.height))
                } catch (_: Exception) {
                    failure = "无法启动视频编码，请关闭其他相机应用后重试。仍可扫描和选图"
                    return false
                }
                video.use { encoder ->
                    val mic = if (options.audio) ClipAudio.open(context,options.stereo,target,journal) else null
                    audio = mic
                    mic.use {
                        if (stopped) return false
                        mic?.start(origin)
                        channels = mic?.channels ?: 0
                        var item = first
                        while (item != null) {
                            val entry = item.entry
                            val rawUs = clock.next(entry.timeNs)
                            entry.relativeUs = rawUs
                            val ptsUs = VideoTimeline.encodeUs(rawUs)
                            entry.sentNs = SystemClock.elapsedRealtimeNanos()
                            encoder.video(item.pixels,ptsUs)
                            entry.targetUs = ptsUs
                            free.offer(item.pixels)
                            lastSample = SystemClock.elapsedRealtime()
                            if (lastNotice < 0 || ptsUs-lastNotice >= 200_000L) {
                                status(ptsUs/1000,channels)
                                lastNotice = ptsUs
                            }
                            if (lastSample-lastCheck > 1000L) {
                                lastCheck = lastSample
                                val hot = Build.VERSION.SDK_INT >= 29 && power != null &&
                                    power.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE
                                val low = android.os.StatFs(ticket.file.parent!!).availableBytes < 24L*1024*1024 || ticket.file.length() >= ticket.byteLimit
                                if (low || hot || mic?.failed == true || !journal.healthy ||
                                    mic != null && !context.canRecordSound()) {
                                    journal.event(when { hot -> "THERMAL"; low -> "LOW_SPACE"; else -> "INTERRUPTED" })
                                    failed = true
                                    stop()
                                }
                            }
                            item = pending.poll(50,TimeUnit.MILLISECONDS)
                            while (item == null && !stopped) {
                                if (SystemClock.elapsedRealtime()-lastSample > 3000L) {
                                    journal.event("CAMERA_STALLED")
                                    failed = true
                                    stop()
                                } else item = pending.poll(100,TimeUnit.MILLISECONDS)
                            }
                        }
                        stop()
                        encoder.finish()
                    }
                    quiet = mic != null && !mic.heard
                    if (mic?.failed == true || options.audio && target.audioSamples == 0) failed = true
                }
            }
        } catch (_: AudioUnavailable) {
            failed = true
            failure = "麦克风不可用，请改为无声后重试"
        } catch (_: Exception) {
            failed = true
        } finally {
            stop()
            audio = null
            if (mux == null || mux.videoTimes.isEmpty()) journal.close()
        }
        if (mux == null || mux.videoTimes.isEmpty()) return false
        return journal.finish(ticket.file,mux.videoTimes,rotation,channels,failed)
    }
}
