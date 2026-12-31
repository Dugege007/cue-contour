package io.github.dugege007.cuecontour.history

import android.content.Context
import android.os.StatFs
import android.util.AtomicFile
import io.github.dugege007.cuecontour.core.*
import io.github.dugege007.cuecontour.history.TrainingLibrary.Companion.readJson
import io.github.dugege007.cuecontour.history.TrainingLibrary.Companion.records
import io.github.dugege007.cuecontour.history.TrainingLibrary.Companion.writeJson
import org.json.JSONObject
import java.io.File
import java.io.IOException

/** 修订不可变。撤回也要发放新写票，防止旧请求在 A → B → A 后重新命中。 */
internal data class TableHead(
    val id: String, val version: String, val generation: String, val sequence: Int,
) {
    init { require(id.validId() && version.validId() && generation.validId() && sequence > 0) }
}

internal data class ArchivedTable(val head: TableHead, val current: TableVersion)
internal class TableCatalog(
    val entries: List<ArchivedTable>, val unreadable: Int, val pendingCleanup: Int, val current: () -> Boolean,
)

/** 只在 IO 线程访问。索引由有效指针重建，不扫描未提交的修订，也不加载网格。 */
internal class TableArchive(
    private val root: File,
    private val available: (File) -> Long = { StatFs(it.path).availableBytes },
    private val validate: (TableShape) -> Unit = { ShapeBuilder().build(it) },
) {
    constructor(context: Context) : this(File(context.noBackupFilesDir, "tables"))

    private val heads get() = File(root, "heads")
    private val removed get() = File(root, "forgotten")
    private fun pointer(id: String) = File(heads, "$id.json")
    private fun archive(id: String) = File(root, "versions/$id")
    private fun forgotten(id: String) = File(removed, id).exists()

    fun catalog(): TableCatalog = synchronized(lock) {
        val pending = if (removed.exists()) {
            val markers = removed.listFiles() ?: throw IOException("无法读取撤销清单")
            markers.count { it.name.validId() && !purge(it.name) }
        } else 0
        var errors = 0
        val tables = records(heads).mapNotNull { file ->
            val id = file.nameWithoutExtension
            if (forgotten(id)) return@mapNotNull null
            try {
                readCurrent(id)
            } catch (_: Exception) {
                errors++
                null
            }
        }
        val index = generation
        TableCatalog(tables.sortedWith(compareBy({ it.current.name }, { it.head.id })), errors, pending) {
            index == generation
        }
    }

    fun open(head: TableHead): ArchivedTable = synchronized(lock) { requireCurrent(head) }

    fun previous(head: TableHead): TableVersion? = synchronized(lock) {
        val current = requireCurrent(head).current
        current.parent?.let { readVersion(head.id, it).also { prior -> require(prior.number < current.number) } }
    }

    fun create(name: String, shape: TableShape, landmarks: LandmarkSet? = null): ArchivedTable = synchronized(lock) {
        val id = newId()
        check(!archive(id).exists() && !pointer(id).exists() && !forgotten(id))
        append(id, null, name, shape, landmarks)
    }

    fun revise(base: TableHead, name: String, shape: TableShape): ArchivedTable = synchronized(lock) {
        val old = requireCurrent(base)
        val unchanged = shape.changedRails(old.current.shape).isEmpty() && shape.slate == old.current.shape.slate
        append(base.id, old, name, shape, old.current.landmarks.takeIf { unchanged })
    }

    private fun append(
        id: String, base: ArchivedTable?, name: String, shape: TableShape, landmarks: LandmarkSet?,
    ): ArchivedTable {
        val version = TableVersion(newId(), base?.current?.id, (base?.head?.sequence ?: 0) + 1, name.trim(), shape, landmarks)
        validate(shape)
        val body = version.toJson(id)
        val file = File(archive(id), "${version.id}.json")
        check(!file.exists())
        writeJson(file, body, available)
        val checked = readVersion(id, version.id)
        validate(checked.shape)
        if (base != null) requireCurrent(base.head)
        return activate(id, checked, version.number)
    }

    fun undo(base: TableHead): ArchivedTable = synchronized(lock) {
        val prior = requireNotNull(previous(base)) { "没有可撤回的版本" }
        validate(prior.shape)
        activate(base.id, prior, base.sequence)
    }

    private fun activate(id: String, version: TableVersion, sequence: Int): ArchivedTable {
        check(!forgotten(id))
        val head = TableHead(id, version.id, newId(), sequence)
        val pointer = JSONObject().put("v", 1).put("table", id).put("version", head.version)
            .put("generation", head.generation).put("sequence", sequence)
        generation++
        writeJson(pointer(id), pointer, available)
        return readCurrent(id).also { check(it.head == head) }
    }

    /** 先持久撤权，再清理本桌版本。中断后以不含名称、测点的随机标识继续清理。 */
    fun forget(base: TableHead): Boolean = synchronized(lock) {
        requireCurrent(base)
        generation++
        val marker = File(removed, base.id)
        if (!marker.mkdirs() && !marker.isDirectory) throw IOException("未能忘记这张球桌")
        purge(base.id)
    }

    private fun purge(id: String): Boolean = runCatching {
        require(id.validId() && forgotten(id))
        val head = pointer(id)
        AtomicFile(head).delete()
        val folder = archive(id)
        if (folder.exists()) {
            val files = folder.listFiles() ?: return false
            for (file in files) {
                val name = file.name.removeSuffix(".bak").removeSuffix(".new")
                if (!file.isFile || !name.endsWith(".json") || !name.removeSuffix(".json").validId()) return false
                if (!file.delete() && file.exists()) return false
            }
            if (!folder.delete() && folder.exists()) return false
        }
        !head.exists() && !File(head.path + ".bak").exists() && !File(head.path + ".new").exists()
    }.getOrDefault(false)

    private fun requireCurrent(base: TableHead): ArchivedTable =
        readCurrent(base.id).also { check(it.head == base) { "球桌已变更，请重新打开" } }

    private fun readCurrent(id: String): ArchivedTable {
        require(id.validId() && !forgotten(id))
        val json = readJson(pointer(id))
        require(json.get("v") == 1 && json.getString("table") == id)
        val head = TableHead(id, json.getString("version"), json.getString("generation"), json.getInt("sequence"))
        val record = readVersion(id, head.version)
        require(record.number <= head.sequence)
        return ArchivedTable(head, record)
    }

    private fun readVersion(table: String, version: String): TableVersion {
        require(table.validId() && version.validId() && !forgotten(table))
        return readJson(File(archive(table), "$version.json")).readVersion(table, version)
    }

    private companion object {
        val lock = Any()
        // 单进程私有存储。先撤下所有旧索引，再提交指针，失败时同样要求重新加载。
        @Volatile var generation = 0L
    }
}
