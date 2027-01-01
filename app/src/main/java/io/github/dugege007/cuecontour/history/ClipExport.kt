package io.github.dugege007.cuecontour.history

import io.github.dugege007.cuecontour.history.ClipFiles.copy
import io.github.dugege007.cuecontour.history.ClipFiles.hex
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal class ExportClipFailure(val clip: Clip, cause: Exception) : java.io.IOException("片段核验失败",cause)

internal data class ExportSelection(
    val clips: List<Clip>, val mute: Boolean, val includeAr: Boolean, val movie: Boolean = false,
    val recoverInterrupted: Boolean = false, val part: ExportPart? = null,
) {
    init {
        require(clips.isNotEmpty() && clips.map { it.id }.distinct().size == clips.size)
        require(!movie || (clips.size == 1 && part == null))
        require(part == null || clips.size <= part.clips-part.count+1)
        require(!movie || !includeAr || clips.single().let { it.arAvailable && !it.interrupted })
        require(clips.all { it.spec != null && (recoverInterrupted || !it.interrupted) })
    }

    val exportId = newId()
    val name: String get() {
        val key = clips.map { it.options?.batch?.id }.distinct().singleOrNull()?.take(8) ?: "video"
        return "CC_${key}_${part?.suffix ?: exportId.take(12)}." + if (movie) "mp4" else "zip"
    }
    val sound get() = !mute && clips.any { (it.spec?.channels ?: 0) > 0 }
    val mime get() = if (movie) "video/mp4" else "application/zip"
}

/** 文件来自已确定归属的私有片段，外部包中的路径只由 UUID 和固定名称构造。 */
internal class ClipExport(private val archive: ClipArchive, private val cache: File) {
    private inline fun <T> checkClip(clip: Clip, read: () -> T): T = try {
        read()
    } catch (cancel: java.util.concurrent.CancellationException) {
        throw cancel
    } catch (failure: Exception) {
        throw ExportClipFailure(clip,failure)
    }

    fun estimate(selection: ExportSelection): Long = selection.clips.sumOf { clip ->
        val spec = requireNotNull(clip.spec)
        val rendered = if (selection.includeAr && !clip.interrupted && clip.arAvailable) maxOf(spec.bytes,spec.durationMs*2000L) else 0L
        val extra = if (clip.interrupted || selection.movie) 0L else
            (ClipFiles.known+ClipFiles.depthFiles+"manifest.json").sumOf { File(archive.data(clip.id),it).length() }
        (if (selection.movie && rendered > 0) 0L else spec.bytes) + rendered + extra + 65536L
    }

    fun write(selection: ExportSelection, output: OutputStream, progress: (Float) -> Unit = {}) {
        val current = archive.load().clips.associateBy { it.id }
        for (clip in selection.clips) {
            progress(0f)
            checkClip(clip) {
                require(clip == current[clip.id])
                val actual = ClipArchive.inspect(archive.video(clip.id),clip.options?.audio == true)
                require(actual == clip.spec)
            }
        }
        val work = File(cache,"export-${selection.exportId}")
        check(work.mkdir())
        try {
            if (selection.movie) {
                val clip = selection.clips.single()
                val source = if (selection.includeAr) {
                    require(clip.arAvailable)
                    File(work,"ar.mp4").also { ClipRender.render(archive,clip,it,selection.mute,progress) }
                } else clean(clip,selection.mute,work) { progress(0f) }
                source.inputStream().use { it.copyTo(output,128*1024) }
                output.flush()
                progress(1f)
            } else {
                pack(selection,output,work,progress)
            }
        } finally {
            // 仅清理本次新建的缓存成片，私有录像与已有导出独立。
            work.listFiles()?.forEach { if (it.isFile) it.delete() }
            work.delete()
        }
    }

    private fun clean(clip: Clip, mute: Boolean, temp: File, check: () -> Unit): File {
        val source = archive.video(clip.id)
        val spec = requireNotNull(clip.spec)
        if (!mute || spec.channels == 0) return source
        return File(temp,"${clip.id}-muted.mp4").also { ClipRender.mute(source,spec,it,check) }
    }

    private fun pack(request: ExportSelection, destination: OutputStream, work: File, progress: (Float) -> Unit) {
        val digests = StringBuilder()
        val content = JSONArray()
        val count = request.clips.size
        ZipOutputStream(destination.buffered(128*1024)).use { zip ->
            fun bytes(path: String, text: String, checksum: Boolean = true) {
                val buffer = text.toByteArray()
                zip.putNextEntry(ZipEntry(path))
                zip.write(buffer)
                zip.closeEntry()
                if (checksum) {
                    val hash = MessageDigest.getInstance("SHA-256").apply { update(buffer) }.hex()
                    digests.append("$hash  $path\n")
                }
            }
            fun add(path: String, file: File): String {
                val hash = MessageDigest.getInstance("SHA-256")
                zip.setLevel(if (file.extension == "mp4") 0 else 3)
                zip.putNextEntry(ZipEntry(path))
                file.inputStream().use { input -> hash.copy(input) { data,n -> zip.write(data,0,n) } }
                zip.closeEntry()
                val value = hash.hex()
                digests.append("$value  $path\n")
                return value
            }
            for ((index,clip) in request.clips.withIndex()) {
                progress(index.toFloat()/count)
                val spec = requireNotNull(clip.spec)
                val options = clip.options
                val path = "clips/${clip.id}/"
                val linked = !clip.interrupted && options?.ar == true
                val root = archive.data(clip.id)
                val info = if (linked) checkClip(clip) {
                    ClipFiles.verified(archive,clip) { progress(index.toFloat()/count) }
                } else
                    JSONObject().put("schemaMajor",1).put("clipId",clip.id).put("rotation",spec.rotation)
                        .put("complete",!clip.interrupted).put("rawOnly",true)
                val files = JSONObject()
                val hashes = JSONObject()
                fun part(name: String, file: File) {
                    require(file.isFile && file.length() >= 0)
                    val written = add(path+name,file)
                    if (linked && (name != "original.mp4" || file.parentFile != work) && name != "preview-ar.mp4") {
                        require(written == info.getJSONObject("sha256").getString(name))
                    }
                    hashes.put(name,written)
                    files.put(name,file.length())
                }
                val video = clean(clip,request.mute,work) { progress(index.toFloat()/count) }
                part("original.mp4",video)
                val actual = ClipArchive.inspect(video,!request.mute && spec.channels > 0)
                info.put("channels",actual.channels).put("sampleRate",actual.audioHz)
                    .put("bytes",actual.bytes).put("durationMs",actual.durationMs)
                    .put("width",actual.width).put("height",actual.height)
                    .put("mutedCopy",request.mute && spec.channels > 0)
                if (video.parentFile == work) video.delete()
                if (linked) {
                    require(info.getBoolean("complete"))
                    for (name in ClipFiles.known+ClipFiles.depthFiles) {
                        if (name == "audio.jsonl" && request.mute) continue
                        if (info.getJSONObject("sizes").has(name)) part(name,File(root,name))
                    }
                    if (request.mute) {
                        info.remove("audioSignalObserved")
                        info.remove("audioFrames")
                    }
                    if (request.includeAr && clip.arAvailable) {
                        val preview = File(work,"${clip.id}-ar.mp4")
                        ClipRender.render(archive,clip,preview,request.mute) { progress((index+it*.95f)/count) }
                        part("preview-ar.mp4",preview)
                        preview.delete()
                    }
                }
                info.put("sizes",files).put("sha256",hashes)
                bytes(path+"manifest.json",info.toString())
                content.put(JSONObject().put("clipId",clip.id).put("batchId",options?.batch?.id)
                    .put("channels",actual.channels).put("ar",linked && clip.arAvailable))
            }
            val batch = JSONObject().put("schemaMajor",1).put("exportId",request.exportId).put("clips",content)
            request.part?.let {
                batch.put("setId",it.group).put("part",it.index).put("parts",it.count).put("totalClips",it.clips)
            }
            bytes("batch.json",batch.toString())
            bytes("checksums.sha256",digests.toString(),false)
            progress(1f)
        }
    }
}
