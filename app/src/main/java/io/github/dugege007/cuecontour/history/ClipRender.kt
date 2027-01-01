package io.github.dugege007.cuecontour.history

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.StatFs
import io.github.dugege007.cuecontour.capture.*
import io.github.dugege007.cuecontour.core.VideoTimeline
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs

/** 原片只读。回放副本仅按已提交绘制、样本号、曝光来源和 PTS 全部通过的帧合成。 */
internal object ClipRender {
    private class Mark(val source: Long, val pen: Float, val time: Long)

    private fun marks(dir: File, clip: Clip, times: List<Long>): Map<Int,Mark> {
        val pens = mutableMapOf<Long,Float>()
        File(dir,"events.jsonl").forEachLine { line ->
            val event = JSONObject(line)
            if (event.getString("event") == "DRAW") {
                val pen = event.getDouble("penPx").toFloat()
                require(pen.isFinite() && pen > 0 && pens.put(event.getLong("sourceId"),pen) == null)
            }
        }
        val result = mutableMapOf<Int,Mark>()
        var last = 0L
        var index = 0
        File(dir,"frames.jsonl").forEachLine { line ->
            val row = JSONObject(line)
            if (row.has("sourceId")) {
                val id = row.getLong("sourceId")
                require(id > last)
                last = id
            }
            if (row.has("sample")) {
                require(row.getInt("sample") == index && row.getLong("ptsUs") == times[index])
                if (row.getBoolean("draw")) {
                    val id = row.getLong("sourceId")
                    require(row.getBoolean("paired"))
                    result[index] = Mark(id,pens.getValue(id),times[index])
                }
                index++
            }
        }
        require(index == times.size && result.size == clip.summary?.marks && result.isNotEmpty())
        return result
    }

    /** 按需生成独立文件。切换到原片或离开可取消，任何局部失败都不能发布为完整成片。 */
    fun render(archive: ClipArchive, clip: Clip, target: File, mute: Boolean, progress: (Float) -> Unit = {}) {
        require(!target.exists() && clip.arAvailable)
        val spec = requireNotNull(clip.spec)
        val original = archive.video(clip.id)
        val dir = archive.data(clip.id)
        require(StatFs(requireNotNull(target.parent)).availableBytes > spec.bytes+16L*1024*1024)
        ClipFiles.verified(archive,clip) { progress(0f) }
        val times = ClipMux.timestamps(original)
        val marks = marks(dir,clip,times)
        val sound = spec.channels > 0 && !mute
        var written = 0
        try {
            val reader = if (sound) MediaExtractor() else null
            try {
                ClipMux(target,spec.rotation,sound).use { mux ->
                    if (reader != null) {
                        val format = openTrack(reader,original,"audio/")
                        mux.format(true,format)
                    }
                    val format = ControlledEncoder.videoFormat(spec.width,spec.height)
                    ControlledEncoder(mux,format).use { encoder ->
                        RecordedInk(spec.width,spec.height).use { ink ->
                            File(dir,"ar.jsonl").bufferedReader().use { records ->
                                var previous = 0L
                                VideoFrames.decode(original) { frame,pts ->
                                    require(pts == times[written])
                                    val mark = marks[written]
                                    if (mark != null) {
                                        require(pts == mark.time)
                                        while (true) {
                                            val info = JSONObject(requireNotNull(records.readLine()))
                                            // 忙帧在相机线程直接登记，可早于上一张在途图像，永远不参与绘制。
                                            if (info.optJSONObject("analysis")?.optString("result") == "BUSY") continue
                                            val id = info.getLong("sourceId")
                                            require(id > previous && id <= mark.source)
                                            previous = id
                                            if (id == mark.source) {
                                                ink.paint(frame,info,mark.pen)
                                                break
                                            }
                                        }
                                    }
                                    encoder.video(frame,pts)
                                    written++
                                    progress(written.toFloat()/times.size)
                                }
                            }
                        }
                        encoder.finish()
                    }
                    require(written == times.size && mux.videoTimes == times)
                    if (reader != null) {
                        transfer(reader) { data, sample -> mux.sample(true,data,sample) }
                        require(mux.audioSamples > 0)
                    }
                }
            } finally { reader?.release() }
            verifyCopy(target,spec,sound,times)
        } catch (t: Throwable) {
            target.delete()
            throw t
        }
    }

    fun mute(source: File, spec: VideoSpec, target: File, check: () -> Unit = {}) {
        require(!target.exists() && spec.channels > 0)
        try {
            val reader = MediaExtractor()
            try {
                val format = openTrack(reader,source,"video/")
                val muxer = MediaMuxer(target.path,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                try {
                    muxer.setOrientationHint(spec.rotation)
                    val track = muxer.addTrack(format)
                    muxer.start()
                    transfer(reader) { buffer,info ->
                        check()
                        muxer.writeSampleData(track,buffer,info)
                    }
                    muxer.stop()
                } finally { muxer.release() }
            } finally { reader.release() }
            verifyCopy(target,spec,false,ClipMux.timestamps(source))
        } catch (t: Throwable) {
            target.delete()
            throw t
        }
    }

    private fun verifyCopy(target: File, source: VideoSpec, sound: Boolean, times: List<Long>) {
        val copied = ClipArchive.inspect(target,sound)
        require(copied.width == source.width && copied.height == source.height && copied.rotation == source.rotation &&
            copied.channels == if (sound) source.channels else 0)
        val actual = ClipMux.timestamps(target)
        require(times.size == actual.size && times.indices.all { abs(times[it]-actual[it]) <= VideoTimeline.QUANTUM_US })
    }

    private fun openTrack(reader: MediaExtractor, source: File, prefix: String): MediaFormat {
        reader.setDataSource(source.path)
        val track = (0 until reader.trackCount).single {
            reader.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(prefix) == true
        }
        reader.selectTrack(track)
        return reader.getTrackFormat(track)
    }

    private fun transfer(reader: MediaExtractor, consume: (ByteBuffer,MediaCodec.BufferInfo) -> Unit) {
        val info = MediaCodec.BufferInfo()
        val buffer = ByteBuffer.allocateDirect(8*1024*1024)
        while (reader.sampleTime >= 0) {
            buffer.clear()
            val n = reader.readSampleData(buffer,0)
            require(n > 0)
            val flags = if (reader.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0)
                MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
            info.set(0,n,reader.sampleTime,flags)
            consume(buffer,info)
            if (!reader.advance()) break
        }
    }
}
