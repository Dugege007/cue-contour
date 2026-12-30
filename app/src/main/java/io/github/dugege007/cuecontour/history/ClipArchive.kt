package io.github.dugege007.cuecontour.history

import android.graphics.Bitmap
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.AtomicFile
import androidx.core.graphics.scale
import io.github.dugege007.cuecontour.capture.ScanRound
import io.github.dugege007.cuecontour.history.TrainingLibrary.Companion.lock
import io.github.dugege007.cuecontour.history.TrainingLibrary.Companion.readJson
import io.github.dugege007.cuecontour.history.TrainingLibrary.Companion.records
import io.github.dugege007.cuecontour.history.TrainingLibrary.Companion.writeJson
import org.json.JSONObject
import java.io.File
import java.io.IOException

internal data class VideoSpec(
    val durationMs: Long, val width: Int, val height: Int, val rotation: Int,
    val bytes: Long, val declaredFps: Int?,
) {
    init {
        require(durationMs in 1..Int.MAX_VALUE.toLong() && width in 1..16384 && height in 1..16384)
        require(rotation in listOf(0, 90, 180, 270) && bytes > 0)
    }

    val rotated get() = rotation == 90 || rotation == 270
    val displayWidth get() = if (rotated) height else width
    val displayHeight get() = if (rotated) width else height
}

internal data class Clip(
    val id: String, val round: ScanRound, val created: Long,
    val spec: VideoSpec? = null, val interrupted: Boolean = false,
) {
    init { require(id.validId() && created > 0) }
}

internal data class ClipTicket(val clip: Clip, val file: File, val byteLimit: Long)
internal data class ClipIndex(val clips: List<Clip>, val unreadable: Int)

internal class NoClipSpace : IOException()

/** 先写原始局次，再交给录制器。用固定目录和验证过的 UUID 推导路径，索引不接受外部文件名。 */
internal class ClipArchive(private val store: TrainingLibrary) {
    private val directory get() = File(store.root, "clips")
    private fun path(id: String, extension: String): File {
        require(id.validId())
        return File(directory, "$id.$extension")
    }
    fun video(id: String) = path(id, "mp4")
    private fun record(id: String) = path(id, "json")

    fun prepare(round: ScanRound): ClipTicket = synchronized(lock) {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("录像目录不可用")
        // 给索引、容器收尾和并行球局写入留出空间。文件上限随本次可用空间确定。
        val limit = store.available(directory) - 8L * 1024 * 1024
        if (limit < 1024 * 1024) throw NoClipSpace()
        val clip = Clip(newId(), round, System.currentTimeMillis())
        check(!record(clip.id).exists() && !video(clip.id).exists())
        persist(clip)
        active.add(clip.id)
        ClipTicket(clip, video(clip.id), limit)
    }

    /** 页面关闭也要执行收尾。重复回调只返回首次结果。无有效文件不会提示保存成功。 */
    fun finish(id: String, interrupted: Boolean): Clip? = synchronized(lock) {
        try {
            if (!record(id).exists()) return@synchronized null
            val clip = read(record(id))
            if (clip.spec != null) return@synchronized clip
            resolve(clip, interrupted)
        } finally {
            active.remove(id)
        }
    }

    private fun resolve(clip: Clip, interrupted: Boolean): Clip? {
        val file = video(clip.id)
        if (file.length() == 0L) {
            if (file.exists() && !file.delete()) throw IOException("空片段无法回收")
            AtomicFile(record(clip.id)).delete()
            return null
        }
        val metadata = try {
            inspect(file)
        } catch (_: Exception) {
            // 可能是中断的片段。保留原文件和局次，允许在历史中单独移除。
            return null
        }
        return clip.copy(spec = metadata, interrupted = interrupted).also { persist(it) }
    }

    fun load(): ClipIndex = synchronized(lock) {
        val clips = mutableListOf<Clip>()
        var errors = 0
        for (file in records(directory)) {
            try {
                val clip = read(file)
                if (clip.id in active) continue
                val media = video(clip.id)
                when {
                    clip.spec == null -> {
                        val recovered = resolve(clip, interrupted = true)
                        if (recovered != null) clips.add(recovered)
                        else if (media.exists()) clips.add(clip)
                        else errors++
                    }
                    !media.isFile || media.length() != clip.spec.bytes -> clips.add(clip.copy(spec = null))
                    else -> clips.add(clip)
                }
            } catch (_: Exception) {
                errors++
            }
        }
        ClipIndex(clips.sortedByDescending { it.created }, errors)
    }

    /** 缩略图只在历史卡片可见时读取，不单独创建照片文件。 */
    fun thumbnail(id: String): Bitmap? {
        val source = MediaMetadataRetriever()
        return try {
            source.setDataSource(video(id).path)
            firstFrame(source)
        } catch (_: Exception) {
            null
        } finally {
            source.release()
        }
    }

    /** 只删除所选片段，不删除同局其他片段或球局。索引删除失败时允许下次重试。 */
    fun remove(id: String) = synchronized(lock) {
        check(id !in active)
        val index = record(id)
        read(index)
        val file = video(id)
        if (file.exists() && !file.delete()) throw IOException("录像文件无法移除")
        AtomicFile(index).delete()
        check(!index.exists())
    }

    private fun persist(clip: Clip) {
        val data = JSONObject().apply {
            put("v", 1)
            put("id", clip.id)
            put("created", clip.created)
            putRound(clip.round)
            put("interrupted", clip.interrupted)
            clip.spec?.let { spec ->
                put("video", JSONObject().apply {
                    put("duration", spec.durationMs)
                    put("width", spec.width)
                    put("height", spec.height)
                    put("rotation", spec.rotation)
                    put("bytes", spec.bytes)
                    put("fps", spec.declaredFps)
                })
            }
        }
        writeJson(record(clip.id), data, store.available)
    }

    private fun read(file: File): Clip {
        val data = readJson(file)
        require(data.get("v") == 1 && file.nameWithoutExtension == data.getString("id"))
        val metadata = if (!data.has("video")) null else data.getJSONObject("video").let {
            VideoSpec(it.getLong("duration"), it.getInt("width"), it.getInt("height"),
                it.getInt("rotation"), it.getLong("bytes"), it.optInt("fps").takeIf { fps -> fps > 0 })
        }
        return Clip(data.getString("id"), requireNotNull(data.readRound()), data.getLong("created"),
            metadata, data.getBoolean("interrupted"))
    }

    companion object {
        private val active = mutableSetOf<String>()

        private fun firstFrame(reader: MediaMetadataRetriever): Bitmap? {
            if (Build.VERSION.SDK_INT >= 27) {
                return reader.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 256, 256)
            }
            val full = reader.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return null
            val scale = 256f / maxOf(full.width, full.height)
            if (scale >= 1) return full
            val small = full.scale((full.width * scale).toInt().coerceAtLeast(1),
                (full.height * scale).toInt().coerceAtLeast(1), true)
            if (small !== full) full.recycle()
            return small
        }

        /** 检查实际媒体轨道和可解码帧。封装内帧率仅作标称参考，不能代替真机逐帧测量。 */
        internal fun inspect(file: File): VideoSpec {
            val extractor = MediaExtractor()
            val fps = try {
                extractor.setDataSource(file.path)
                val tracks = List(extractor.trackCount) { extractor.getTrackFormat(it) }
                require(tracks.none { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true })
                val video = tracks.first { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
                runCatching { video.getInteger(MediaFormat.KEY_FRAME_RATE) }.getOrNull()?.takeIf { it > 0 }
            } finally {
                extractor.release()
            }
            val reader = MediaMetadataRetriever()
            try {
                reader.setDataSource(file.path)
                fun value(key: Int) = requireNotNull(reader.extractMetadata(key))
                val spec = VideoSpec(
                    value(MediaMetadataRetriever.METADATA_KEY_DURATION).toLong(),
                    value(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toInt(),
                    value(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toInt(),
                    reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toInt() ?: 0,
                    file.length(), fps,
                )
                requireNotNull(firstFrame(reader)).recycle()
                return spec
            } finally {
                reader.release()
            }
        }
    }
}
