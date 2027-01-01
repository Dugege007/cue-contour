package io.github.dugege007.cuecontour.capture

import android.os.StatFs
import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicInteger

/** 旁录独立于球位与普通录像。彩色和深度只能在同一会话的同一曝光时刻建立时间关联。 */
internal class DepthChannel(private val dir: File, private val clip: String) {
    private data class Item(
        val time: Long, val received: Long, val offset: Long, val width: Int, val height: Int,
        val row: Int, val pixel: Int, val valid: Int, val high: Int,
    )
    private val entries = mutableListOf<Item>()
    private val capacity = AtomicInteger()
    private val rejected = AtomicInteger()
    private val skipped = AtomicInteger()
    private var last = -1L
    private var next = 0L
    private var bytes = 0L
    private var stream: OutputStream? = null
    @Volatile private var reason: String? = null
    private val file = File(dir,"depth/D0001.bin")
    private val index = File(dir,"depth/index.jsonl")

    // 相机回调只复制至多两份深度图。写入阻塞时先放弃可选流。
    internal fun receive(stamp: Long, received: Long, enqueue: (() -> Unit) -> Boolean, copy: () -> Depth16Plane) {
        if (reason != null) return
        if (stamp <= last || stamp < 0) { rejected.incrementAndGet(); return }
        last = stamp
        if (stamp < next) { skipped.incrementAndGet(); return }
        if (capacity.get() >= 2) { rejected.incrementAndGet(); return }
        val sample = runCatching { copy() }.getOrNull()
        if (sample == null || sample.stamp != stamp) { rejected.incrementAndGet(); return }
        // 最多 8 帧/秒，另设约 2.5 MB/s 的上限。不能用视频帧数反推测距次数。
        next = stamp + maxOf(125_000_000L,sample.bytes.size*400L)
        capacity.incrementAndGet()
        if (!enqueue {
            try { append(sample,received) }
            catch (_: Exception) { reason = "write_failed" }
            finally { capacity.decrementAndGet() }
        }) {
            capacity.decrementAndGet()
            rejected.incrementAndGet()
        }
    }

    private fun append(sample: Depth16Plane, received: Long) {
        if (reason != null) return
        if (bytes+sample.bytes.size > 1024L*1024*1024 || entries.size >= 60_000 ||
            StatFs(dir.path).availableBytes < 160L*1024*1024) {
            reason = "space_or_limit"
            return
        }
        val first = entries.firstOrNull()
        if (first != null && (first.width != sample.width || first.height != sample.height)) {
            reason = "geometry_changed"
            return
        }
        val out = stream ?: run {
            check(requireNotNull(file.parentFile).mkdir())
            file.outputStream().buffered().also { stream = it }
        }
        out.write(sample.bytes)
        entries += Item(sample.stamp,received,bytes,sample.width,sample.height,sample.stride,sample.pixelStride,
            sample.valid,sample.high)
        bytes += sample.bytes.size
    }

    fun close() {
        runCatching { stream?.close() }.onFailure { reason = "write_failed" }
        stream = null
    }

    fun finish(exposures: List<Exposure>): JSONObject {
        val result = JSONObject().put("format","DEPTH16").put("distanceUnit","mm").put("registered",false)
            .put("distanceAxis","unknown").put("rejected",rejected.get()).put("rateLimited",skipped.get())
            .put("stored",0).put("status",reason ?: "no_samples")
        if (reason == "write_failed" || entries.isEmpty() || bytes != file.length()) return result
        val unique = exposures.groupBy { it.timeNs }.mapValues { it.value.singleOrNull() }
        var paired = 0
        var sameTime = 0
        return try {
            index.bufferedWriter().use { dest ->
                for ((i,p) in entries.withIndex()) {
                    val image = unique[p.time]
                    if (image != null) sameTime++
                    val source = image?.takeIf { !it.ambiguous && it.camera?.optBoolean("ambiguous") == false &&
                        it.camera?.optLong("timestampNs",-1L) == it.timeNs }
                    if (source != null) paired++
                    val obj = JSONObject().put("clipId",clip).put("seq",i+1).put("captureNs",p.time)
                        .put("receivedNs",p.received).put("sameImageTimeSourceId",image?.id).put("sourceId",source?.id)
                        .put("width",p.width).put("height",p.height).put("format","DEPTH16")
                        .put("file","D0001.bin").put("offset",p.offset).put("length",p.width*p.height*2)
                        .put("byteOrder","LE").put("rowStride",p.width*2).put("pixelStride",2)
                        .put("inputRowStride",p.row).put("inputPixelStride",p.pixel)
                        .put("usable",p.valid).put("highestConfidence",p.high)
                    dest.write(obj.toString())
                    dest.newLine()
                }
            }
            result.put("status",reason ?: "recorded_unregistered").put("timeMatched",paired)
                .put("sameImageTime",sameTime)
                .put("stored",entries.size).put("validPixels",entries.sumOf { it.valid.toLong() })
        } catch (_: Exception) {
            result.put("status","index_failed").put("stored",0)
        }
    }
}
