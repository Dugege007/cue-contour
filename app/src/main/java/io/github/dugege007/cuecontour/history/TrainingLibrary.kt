package io.github.dugege007.cuecontour.history

import android.content.Context
import android.util.AtomicFile
import android.os.StatFs
import io.github.dugege007.cuecontour.capture.Origin
import io.github.dugege007.cuecontour.capture.ScanRound
import io.github.dugege007.cuecontour.ui.TrainingSession
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

internal fun newId() = UUID.randomUUID().toString()
internal fun String.validId() = length == 36 && runCatching { UUID.fromString(this).toString() == this }.getOrDefault(false)

internal fun JSONObject.putRound(round: ScanRound?) {
    if (round != null) {
        require(round.session.validId() && round.number > 0)
        put("round", JSONObject().put("session", round.session).put("number", round.number))
    }
}

internal fun JSONObject.readRound(): ScanRound? {
    if (!has("round")) return null
    val data = getJSONObject("round")
    return ScanRound(data.getString("session"), data.getInt("number")).also {
        require(it.session.validId() && it.number > 0)
    }
}

internal data class SavedGame(
    val id: String, val created: Long, val round: ScanRound?, val session: TrainingSession,
) {
    init {
        require(id.validId() && created > 0 && session.confirmed)
        require(round == null || session.origin != Origin.PRACTICE)
    }
}

internal data class LibraryIndex(
    val games: List<SavedGame>, val unreadable: Int, val clips: List<Clip> = emptyList(),
)

/** 只在 IO 线程调用，所有实例共享进程内锁。一条坏记录不应抹掉整个索引。 */
internal class TrainingLibrary(
    internal val root: File,
    // 只按当前可用空间估算，不为保存一局或一段录像要求系统清理其他缓存。
    internal val available: (File) -> Long = { StatFs(it.path).availableBytes },
) {
    constructor(context: Context) : this(File(context.noBackupFilesDir, "training"))

    private val games get() = File(root, "games")

    fun save(session: TrainingSession, round: ScanRound?): SavedGame = synchronized(lock) {
        val game = SavedGame(newId(), System.currentTimeMillis(), round, session)
        val data = JSONObject().apply {
            put("v", 1)
            put("id", game.id)
            put("created", game.created)
            putRound(game.round)
            put("snapshot", session.encode(includeTransient = false))
        }
        val file = File(games, "${game.id}.json")
        check(!file.exists())
        val checked = decode(file, data)
        writeJson(file, data, available)
        checked
    }

    fun load(): LibraryIndex = synchronized(lock) {
        val stored = mutableListOf<SavedGame>()
        var unreadable = 0
        for (file in records(games)) {
            try {
                stored += decode(file, readJson(file))
            } catch (_: Exception) {
                unreadable++
            }
        }
        val recordings = try {
            ClipArchive(this).load()
        } catch (_: IOException) {
            ClipIndex(emptyList(), 1)
        }
        LibraryIndex(stored.sortedByDescending { it.created }, unreadable + recordings.unreadable, recordings.clips)
    }

    /** 用户明确确认时才移除指定快照，保留同局所有录像。 */
    fun removeGame(id: String) = synchronized(lock) {
        require(id.validId())
        val file = File(games, "$id.json")
        decode(file, readJson(file))
        AtomicFile(file).delete()
        check(!file.exists()) { "无法删除这条球局" }
    }

    private fun decode(file: File, json: JSONObject): SavedGame {
        require(json.get("v") == 1)
        val id = json.getString("id")
        require(file.name == "$id.json")
        return SavedGame(id, json.getLong("created"), json.readRound(),
            TrainingSession.decode(json.getJSONObject("snapshot"), includeTransient = false))
    }

    companion object {
        internal val lock = Any()
        private const val MAX_BYTES = 64 * 1024

        internal fun records(directory: File): List<File> {
            if (!directory.exists()) return emptyList()
            val list = directory.listFiles() ?: throw IOException("无法读取历史目录")
            // 兼容旧版 AtomicFile 停在备份文件的情况。仅有临时写入时不会报成功。
            return list.map { File(directory, it.name.removeSuffix(".bak")) }
                .filter { it.extension == "json" }.distinct()
        }

        internal fun readJson(file: File): JSONObject {
            val bytes = AtomicFile(file).openRead().use { input ->
                require(input.channel.size() in 1..MAX_BYTES.toLong())
                input.readBytes()
            }
            return JSONObject(String(bytes, Charsets.UTF_8))
        }

        internal fun writeJson(file: File, data: JSONObject, space: (File) -> Long) {
            val bytes = data.toString().toByteArray(Charsets.UTF_8)
            require(bytes.size in 1..MAX_BYTES)
            val parent = requireNotNull(file.parentFile)
            if (!parent.isDirectory && !parent.mkdirs()) throw IOException("无法创建历史目录")
            if (space(parent) < bytes.size + 4096L) throw IOException("历史空间不足")
            val target = AtomicFile(file)
            val stream = target.startWrite()
            try {
                stream.write(bytes)
                target.finishWrite(stream)
            } catch (e: Exception) {
                target.failWrite(stream)
                throw e
            }
            check(target.openRead().use { it.readBytes() }.contentEquals(bytes)) { "写入校验失败" }
        }
    }
}
