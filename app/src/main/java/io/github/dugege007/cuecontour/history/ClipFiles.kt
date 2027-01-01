package io.github.dugege007.cuecontour.history

import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** 本机 UUID 决定文件归属。清单只可确认已知文件，不可指定任意读取路径。 */
internal object ClipFiles {
    val known = listOf("frames.jsonl","ar.jsonl","events.jsonl","calibration.json","imu.csv","audio.jsonl","camera.jsonl")
    val depthFiles = listOf("depth/index.jsonl","depth/D0001.bin")
    fun sha256(file: File, check: () -> Unit = {}) = file.inputStream().buffered().use { input ->
        val digest = MessageDigest.getInstance("SHA-256")
        digest.copy(input) { _,_ -> check() }
        digest.hex()
    }

    fun MessageDigest.copy(input: InputStream, output: ((ByteArray,Int) -> Unit)? = null) {
        val buffer = ByteArray(128*1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            update(buffer,0,n)
            output?.invoke(buffer,n)
        }
    }

    fun MessageDigest.hex(): String = digest().joinToString("") { (it.toInt() and 255).toString(16).padStart(2,'0') }

    fun required(meta: JSONObject, options: ClipOptions): Set<String> {
        val files = known.take(3).toMutableSet()
        if (options.full) {
            files += listOf("calibration.json","imu.csv")
            if (meta.has("cameraRecords")) files += "camera.jsonl"
            if (options.audio) files += "audio.jsonl"
            if ((meta.optJSONObject("depth")?.optInt("stored") ?: 0) > 0) files += depthFiles
        }
        return files
    }

    fun verified(archive: ClipArchive, clip: Clip, check: () -> Unit = {}): JSONObject {
        require(clip.spec != null && clip.options?.ar == true && clip.summary != null)
        val dir = archive.data(clip.id)
        val file = archive.video(clip.id)
        val meta = TrainingLibrary.readJson(File(dir,"manifest.json"))
        require(meta.getString("clipId") == clip.id && meta.getInt("schemaMajor") == 1 &&
            meta.getBoolean("complete") && meta.getInt("style") == 1 && meta.getLong("bytes") == file.length() &&
            file.length() == clip.spec.bytes && meta.getInt("rotation") == clip.spec.rotation &&
            meta.getInt("channels") == clip.spec.channels &&
            ClipOptions.read(meta.getJSONObject("options")) == clip.options &&
            ClipSummary.read(meta.getJSONObject("summary")) == clip.summary)
        val sizes = meta.getJSONObject("sizes")
        val hashes = meta.getJSONObject("sha256")
        val required = required(meta,clip.options)
        require(sizes.keys().asSequence().toSet() == required &&
            hashes.keys().asSequence().toSet() == required + "original.mp4")
        require(hashes.getString("original.mp4") == sha256(file,check))
        for (name in required) {
            val side = File(dir,name)
            require(side.canonicalFile == File(dir.canonicalFile,name) && side.isFile &&
                sizes.getLong(name) == side.length() && hashes.getString(name) == sha256(side,check))
        }
        return meta
    }
}
