package io.github.dugege007.cuecontour.capture

import android.hardware.Sensor
import android.os.SystemClock
import io.github.dugege007.cuecontour.core.*
import io.github.dugege007.cuecontour.history.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedWriter
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** 单帧只有一个归属。给主线程的回执不持有编码缓存，下一局不能复用本对象。 */
internal class Exposure(
    val id: Long, val timeNs: Long, val receivedNs: Long, val crop: FrameCrop,
    val transform: FloatArray?, val journal: CaptureJournal,
) {
    var relativeUs: Long? = null
    var targetUs: Long? = null
    var sentNs: Long? = null
    var skip: String? = null
    var camera: JSONObject? = null
    var ambiguous = false
    var submitted = false
    var marked = false
    var recorded = false
    private var drawn = false
    private var displayed: ArRecord? = null

    fun publish(view: TrackingPreview?, readyNs: Long, trace: AnalysisTrace? = null) {
        val linked = view?.takeIf {
            it.crop == crop && (it.alignment?.camera?.info?.timestampNs ?: it.balls?.info?.timestampNs ?: timeNs) == timeNs
        }
        val record = ArRecord(linked?.state,linked?.alignment,linked?.balls,readyNs,SystemClock.elapsedRealtimeNanos(),
            linked?.numbers,linked?.label,trace)
        if (record.marked) linked?.exposure = this
        if (journal.full) journal.analysis(this,record,linked?.series)
        else if (record.marked) displayed = record
    }

    /** 只在同帧标记实际提交到 Canvas 时确认一次，不用分析回调假定已显示。 */
    fun draw(width: Float, height: Float, pen: Float) {
        if (drawn) return
        drawn = true
        displayed?.let { journal.analysis(this,it,null) }
        displayed = null
        journal.draw(this,width,height,pen)
    }
}

private fun BufferedWriter.line(json: JSONObject) {
    write(json.toString())
    newLine()
}

/** 每段独占一个有界写队列。普通录像只落回放所需的标记及对应关系。 */
internal class CaptureJournal(
    val dir: File, private val clip: Clip, private val calibration: JSONObject,
    private val table: TableSpec, private val appVersion: String, private val preexisting: Boolean,
) {
    private val options = requireNotNull(clip.options)
    val full = options.full
    private val depth = if (full && calibration.optString("depthStatus") == "paired_session")
        DepthChannel(dir,clip.id) else null
    val startNs = SystemClock.elapsedRealtimeNanos()
    val realtime = calibration.optString("clock") == "REALTIME"
    private val queue = ArrayBlockingQueue<() -> Unit>(2048)
    private val lost = AtomicInteger()
    private val arPending = AtomicInteger()
    @Volatile private var accepting = true
    @Volatile private var failed = false
    val healthy get() = !failed && lost.get() == 0
    private val entries = ArrayList<Exposure>()
    private val papers = mutableListOf<BufferedWriter>()
    private fun file(name: String) = File(dir,name)
    private fun open(name: String) = file(name).bufferedWriter().also(papers::add)
    private val ar: BufferedWriter
    private val events: BufferedWriter
    private val imu: BufferedWriter?
    private val parameters: BufferedWriter?
    private var cameraCount = 0
    private val repeated = mutableSetOf<Long>()
    private val results = mutableSetOf<Long>()
    private val audio: BufferedWriter?
    private val worker: Thread
    private var previous: Any? = null
    private var segment = 0
    private var eventCount = 0
    private var sequence = 0
    private val physicals = mutableMapOf<String,Int>()
    private val pending = linkedMapOf<Long,JSONObject>()
    private val recent = linkedMapOf<Long,Exposure>()
    private val sensors = JSONObject()
    private val sensorCounts = mutableMapOf<String,Int>()
    private val lastTimes = mutableMapOf<String,Long>()
    private val gaps = mutableMapOf<String,Long>()
    private var audioFrames = 0
    private var audioSignal = false

    init {
        require(options.ar && dir.mkdir())
        try {
            ar = open("ar.jsonl")
            events = open("events.jsonl")
            parameters = if (full) open("camera.jsonl") else null
            imu = if (full) open("imu.csv") else null
            imu?.write("clipId,epoch,seq,sensor,tNs,receivedNs,accuracy,x,y,z,w,biasX,biasY,biasZ\n")
            audio = if (full && options.audio) open("audio.jsonl") else null
            if (full) file("calibration.json").writeText(calibration.toString())
        } catch (t: Exception) {
            papers.forEach { runCatching { it.close() } }
            throw t
        }
        worker = thread(name="capture-journal",isDaemon=true) {
            try {
                while (accepting || queue.isNotEmpty()) queue.poll(40,TimeUnit.MILLISECONDS)?.invoke()
            } catch (_: Exception) {
                failed = true
            } finally {
                depth?.close()
                papers.forEach { runCatching { it.close() }.onFailure { failed = true } }
            }
        }
        event("START")
    }

    @Synchronized private fun enqueue(job: () -> Unit): Boolean {
        if (!accepting || failed) return false
        if (queue.offer(job)) return true
        lost.incrementAndGet()
        return false
    }

    fun depth(image: android.media.Image) = depth(image.timestamp) { Depth16Plane.copy(image) }

    internal fun depth(time: Long, copy: () -> Depth16Plane) {
        if (accepting) depth?.receive(time,SystemClock.elapsedRealtimeNanos(),{ write ->
            synchronized(this) { accepting && !failed && queue.remainingCapacity() > 64 && queue.offer(write) }
        },copy)
    }

    fun source(e: Exposure) {
        enqueue {
            entries.add(e)
            if (full) {
                e.camera = pending.remove(e.timeNs)
                recent[e.timeNs] = e
                if (recent.size > 64) recent.remove(recent.keys.first())
            }
        }
    }

    fun camera(stamp: Long, physical: String?, item: JSONObject) {
        if (!full || stamp < 0) return
        val received = SystemClock.elapsedRealtimeNanos()
        enqueue {
            if (physical != null) item.put("physical",physicals.getOrPut(physical) { physicals.size+1 })
            item.put("timestampNs",stamp).put("receivedNs",received).put("seq",++cameraCount)
                .put("clipId",clip.id)
            if (!results.add(stamp)) repeated.add(stamp)
            parameters?.line(item)
            val e = recent[stamp]
            if (e == null) {
                if (pending.put(stamp,item) != null) item.put("ambiguous",true)
                if (pending.size > 64) pending.remove(pending.keys.first())
            } else if (e.camera == null) e.camera = item else e.ambiguous = true
        }
    }

    fun analysis(e: Exposure, record: ArRecord, epoch: Any?) {
        if (!record.marked && !full) return
        if (arPending.incrementAndGet() > 64) {
            arPending.decrementAndGet()
            lost.incrementAndGet()
            return
        }
        val sent = enqueue {
            try {
                if (epoch != null && epoch !== previous) { segment++; previous = epoch }
                val row = record.encode(e.id,full,e.crop)
                if (full) row.put("segment",segment)
                ar.line(row)
                e.recorded = true
                e.marked = record.marked
            } finally { arPending.decrementAndGet() }
        }
        if (!sent) arPending.decrementAndGet()
    }

    fun draw(e: Exposure, width: Float, height: Float, pen: Float) {
        val stamp = SystemClock.elapsedRealtimeNanos()
        enqueue {
            if (e.marked && !e.submitted) {
                e.submitted = true
                events.line(JSONObject().put("event","DRAW").put("sourceId",e.id)
                    .put("timeNs",stamp).put("penPx",pen).put("width",width).put("height",height))
                eventCount++
            }
        }
    }

    fun event(kind: String, id: Long? = null, reason: String? = null) {
        val now = SystemClock.elapsedRealtimeNanos()
        enqueue {
            events.line(JSONObject().put("event",kind).put("timeNs",now).put("sourceId",id).put("reason",reason))
            eventCount++
        }
    }

    fun sensorStatus(type: Int, active: Boolean, intervalUs: Int) {
        val (name,unit) = MotionSource.streams.getValue(type)
        enqueue {
            sensors.put(name,JSONObject().put("unit",unit).put("registered",active).put("requestUs",intervalUs))
        }
    }

    fun sensor(type: Int, time: Long, received: Long, accuracy: Int, values: FloatArray) {
        val writer = imu ?: return
        val name = MotionSource.streams[type]?.first ?: return
        if (time < startNs) return
        enqueue {
            val bias = type == Sensor.TYPE_GYROSCOPE_UNCALIBRATED || type == Sensor.TYPE_ACCELEROMETER_UNCALIBRATED
            val vector = type == Sensor.TYPE_ROTATION_VECTOR
            fun v(i: Int) = values.getOrNull(i)?.takeIf { it.isFinite() }?.toString().orEmpty()
            val tail = if (bias) ",,${v(3)},${v(4)},${v(5)}" else ",${if (vector) v(3) else ""},,,"
            writer.write("${clip.id},1,${++sequence},$name,$time,$received,$accuracy,${v(0)},${v(1)},${v(2)}$tail\n")
            sensorCounts[name] = 1+(sensorCounts[name] ?: 0)
            val last = lastTimes.put(name,time)
            if (last != null) gaps[name] = maxOf(gaps[name] ?: 0,time-last)
        }
    }

    fun sound(entry: JSONObject, samples: Int, signal: Boolean) {
        enqueue {
            audio?.line(entry)
            audioFrames += samples
            audioSignal = audioSignal || signal
        }
    }

    fun close() {
        synchronized(this) { accepting = false }
        worker.join(8_000L)
        if (worker.isAlive) failed = true
    }

    /** 先封视频，然后回读容器内的真实 PTS，最后发布侧录清单。没有唯一对应时只保留原画。 */
    fun finish(video: File, codecTimes: List<Long>, rotation: Int, channels: Int, interrupted: Boolean): Boolean {
        event("STOP")
        close()
        if (failed) return false
        if (full) {
            val seen = mutableSetOf<Long>()
            entries.forEach { if (!seen.add(it.timeNs)) repeated.add(it.timeNs) }
            for (entry in entries) if (entry.timeNs in repeated) entry.ambiguous = true
        }
        val pts = ClipMux.timestamps(video)
        val inputs = entries.mapNotNull { e -> e.targetUs?.let { VideoInput(e.id,it) } }
        val samples = VideoTimeline.verify(inputs,codecTimes,pts)
        val mapped = samples.mapNotNull { s -> s.input?.let { it.source to s } }.toMap()
        var marks = 0
        var cameraSamples = 0
        val marked = BooleanArray(samples.size)
        file("frames.jsonl").bufferedWriter().use { index ->
            for (e in entries) {
                val sample = mapped[e.id]
                val show = sample != null && e.marked && e.submitted
                if (show) {
                    marked[sample.index] = true
                    marks++
                }
                if (!full && sample == null) continue
                val row = JSONObject().put("sourceId",e.id).put("paired",sample?.exact == true)
                    .put("sample",sample?.index).put("ptsUs",sample?.ptsUs).put("draw",show)
                if (full) {
                    val c = e.crop
                    val metadata = e.camera?.takeIf { !e.ambiguous && !it.optBoolean("ambiguous") }
                    if (metadata != null && sample != null) cameraSamples++
                    row.put("captureNs",e.timeNs).put("receivedNs",e.receivedNs)
                        .put("relativeUs",e.relativeUs).put("inputUs",e.targetUs).put("sentNs",e.sentNs).put("codecUs",sample?.codecUs)
                        .put("crop",JSONArray(listOf(c.left,c.top,c.width,c.height,c.clockwise)))
                        .put("sensorToBuffer",e.transform?.let { JSONArray(it) })
                        .put("analysis",e.recorded).put("submitted",e.submitted).put("camera",metadata)
                    if (sample == null) row.put("reason",e.skip ?: "missing_or_ambiguous")
                }
                index.line(row)
            }
            for (sample in samples) if (!sample.exact) {
                index.line(JSONObject().put("sample",sample.index).put("ptsUs",sample.ptsUs)
                    .put("paired",false).put("reason","unmapped").put("draw",false)
                    .put("unmatchedCodecUs",if (full) codecTimes.getOrNull(sample.index) else null))
            }
        }
        if (samples.isEmpty()) return false
        val summary = ClipSummary(samples.size,mapped.size,marks,eventCount)
        val complete = healthy && !interrupted && summary.paired == summary.samples &&
            (channels > 0) == options.audio && (!options.audio || audioFrames > 0)
        val sizes = JSONObject()
        val hashes = JSONObject().put("original.mp4",ClipFiles.sha256(video))
        val distance = depth?.finish(entries)
        val extra = if ((distance?.optInt("stored") ?: 0) > 0) ClipFiles.depthFiles else emptyList()
        for (name in ClipFiles.known+extra) if (file(name).isFile) {
            sizes.put(name,file(name).length())
            hashes.put(name,ClipFiles.sha256(file(name)))
        }
        // 以封装后实际可绘制的帧为准。摘要只列最早三段，完整记录保留在逐帧索引中。
        val windows = JSONArray()
        var blocks = 0
        var start = -1
        for (i in marked.indices) {
            if (!marked[i]) continue
            if (start < 0) start = i
            if (i == marked.lastIndex || !marked[i+1]) {
                blocks++
                if (blocks <= 3) windows.put(JSONArray(listOf(samples[start].ptsUs,samples[i].ptsUs)))
                start = -1
            }
        }
        val result = JSONObject().put("schemaMajor",1).put("markRuns",blocks).put("markRangesUs",windows).put("clipId",clip.id).put("options",options.json())
            .put("appVersion",appVersion).put("style",1).put("complete",complete).put("summary",summary.json())
            .put("rotation",rotation).put("bytes",video.length()).put("channels",channels)
            .put("audioSignalObserved",audioSignal).put("sizes",sizes).put("sha256",hashes)
        if (full) {
            result.putRound(clip.round)
            result.put("depth",distance).put("numbers",calibration.optJSONObject("numbers"))
                .put("startNs",startNs).put("clock",calibration.optString("clock","UNKNOWN"))
                .put("imuSync",if (realtime && entries.all { it.timeNs <= it.receivedNs })
                    "realtime_not_verified" else "unmapped")
                .put("futureExposures",entries.count { it.timeNs > it.receivedNs })
                .put("sensors",sensors).put("counts",JSONObject(sensorCounts)).put("maxGapNs",JSONObject(gaps))
                .put("queueLost",lost.get()).put("audioFrames",audioFrames)
                .put("sentCount",inputs.size).put("codecCount",codecTimes.size)
                .put("cameraSamples",cameraSamples)
                .put("alreadyTracking",preexisting).put("cameraRecords",cameraCount)
                .put("cameraMatches",entries.count { it.camera != null && !it.ambiguous })
                .put("table",JSONObject().put("widthMm",table.widthMm).put("lengthMm",table.heightMm)
                    .put("ballDiameterMm",table.ballDiameterMm))
        }
        TrainingLibrary.writeJson(file("manifest.json"),result) { android.os.StatFs(it.path).availableBytes }
        return complete
    }
}
