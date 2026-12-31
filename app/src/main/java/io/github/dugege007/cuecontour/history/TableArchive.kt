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
    val automaticDetails: Boolean = false, val condition: TableChange = TableChange.NONE,
    val familyToken: String? = null,
) {
    init {
        require(id.validId() && version.validId() && generation.validId() && sequence > 0)
        require(condition != TableChange.RELOCATED && (!automaticDetails || condition == TableChange.NONE))
        require(familyToken == null || familyToken.validId() && condition == TableChange.NONE)
    }
}

internal data class ArchivedTable(val head: TableHead, val current: TableVersion)
internal class ExpiredTableUpdate : IllegalStateException()
internal class TableCatalog(
    val entries: List<ArchivedTable>, val unreadable: Int, val pendingCleanup: Int, consent: FamilyConsent,
    val current: () -> Boolean,
) {
    val families = FamilyIndex(consent,entries,unreadable == 0,current)
}

/** 只在 IO 线程访问。索引由有效指针重建，不扫描未提交的修订，也不加载网格。 */
internal class TableArchive(
    private val root: File,
    private val available: (File) -> Long = { StatFs(it.path).availableBytes },
    private val validate: (TableShape) -> Unit = { ShapeBuilder().build(it) },
) {
    constructor(context: Context) : this(File(context.noBackupFilesDir, "tables"))

    private val heads get() = File(root, "heads")
    private val removed get() = File(root, "forgotten")
    private val usage get() = File(root,"family-use.json")
    private fun revoked(token: String) = File(root,"family-off/$token")
    private fun markRevoked(token: String, failure: IOException) {
        val marker = revoked(token)
        if (!marker.isDirectory && !marker.mkdirs()) throw failure
    }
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
        TableCatalog(tables.sortedWith(compareBy({ it.current.name }, { it.head.id })), errors, pending,readConsent()) {
            index == generation
        }
    }

    fun open(head: TableHead): ArchivedTable = synchronized(lock) { requireCurrent(head) }

    fun previous(head: TableHead): TableVersion? = synchronized(lock) {
        val current = requireCurrent(head).current
        current.parent?.let { readVersion(head.id, it).also { prior -> require(prior.number < current.number) } }
    }

    fun create(
        name: String, shape: TableShape, landmarks: LandmarkSet? = null, family: TableFamily? = null,
    ): ArchivedTable = synchronized(lock) {
        val id = newId()
        check(!archive(id).exists() && !pointer(id).exists() && !forgotten(id))
        append(id, null, name, shape, landmarks,family=family)
    }

    fun revise(base: TableHead, name: String, shape: TableShape): ArchivedTable = synchronized(lock) {
        val old = requireCurrent(base)
        require(base.condition != TableChange.REPAIR)
        val unchanged = shape.changedRails(old.current.shape).isEmpty() && shape.slate == old.current.shape.slate
        val retained = if (unchanged) RevisionEvidence(old.current.evidence.parts) else RevisionEvidence()
        append(base.id, old, name, shape, old.current.landmarks.takeIf { unchanged },retained)
    }

    /** 开关只允许补充静态定位细节，不允许自动修改计算尺寸。更改开关同时撤销旧请求。 */
    fun allowDetails(base: TableHead, enabled: Boolean): ArchivedTable = synchronized(lock) {
        val entry = requireCurrent(base)
        require(!enabled || entry.current.landmarks != null)
        if (base.automaticDetails == enabled) entry
        else activate(base.id,entry.current,base.sequence,enabled,base.condition,base.familyToken)
    }

    private fun readConsent(): FamilyConsent {
        if (!usage.exists() && !File(usage.path+".bak").exists()) return FamilyConsent()
        return try {
            val policy = readJson(usage)
            require(policy.get("v") == 1)
            val policyState = FamilyConsent(policy.get("token") as String,policy.get("enabled") as Boolean)
            if (policyState.enabled && revoked(requireNotNull(policyState.token)).exists())
                policyState.copy(enabled=false) else policyState
        } catch (_: Exception) {
            FamilyConsent(unreadable=true)
        }
    }

    fun allowFamily(base: FamilyConsent, enabled: Boolean): FamilyConsent = synchronized(lock) {
        require(!base.unreadable && base == readConsent())
        if (base.enabled == enabled) return@synchronized base
        val consent = FamilyConsent(newId(),enabled)
        val data = JSONObject().put("v",1).put("token",consent.token).put("enabled",enabled)
        generation++
        try {
            writeJson(usage,data,available)
        } catch (e: IOException) {
            // 停用优先。与忘记桌档相同，常规写入缺空间时可只写不含几何的撤权标记。
            if (enabled) throw e
            markRevoked(requireNotNull(base.token),e)
            return@synchronized readConsent().also { check(!it.enabled) }
        }
        readConsent().also { check(it == consent) }
    }

    fun contribute(base: TableHead, consent: FamilyConsent, enabled: Boolean): ArchivedTable = synchronized(lock) {
        val entry = requireCurrent(base)
        require(consent.enabled && consent == readConsent())
        if (enabled) requireNotNull(entry.reviewedDesk(consent,granting=true))
        val token = if (enabled) consent.token else null
        if (base.familyToken == token) return@synchronized entry
        try {
            activate(base.id,entry.current,base.sequence,base.automaticDetails,base.condition,token)
        } catch (e: IOException) {
            if (enabled) throw e
            markRevoked(base.generation,e)
            readCurrent(base.id).also { check(it.head.familyToken == null) }
        }
    }

    fun accept(update: TableUpdate, confirmed: Boolean): ArchivedTable = synchronized(lock) {
        if (!update.active()) throw ExpiredTableUpdate()
        val base = requireCurrent(update.base.head)
        require(base.head.condition == TableChange.NONE && (confirmed || !update.critical && base.head.automaticDetails))
        append(base.head.id,base,base.current.name,update.next,update.marks,update.evidence,update.active)
    }

    /** 实桌变化独立于参数版本。切回旧版不能恢复失效的特征或已经维修的结构。 */
    fun markChanged(base: TableHead, change: TableChange): ArchivedTable = synchronized(lock) {
        require(change == TableChange.CLOTH || change == TableChange.REPAIR)
        val original = requireCurrent(base)
        if (base.condition == TableChange.REPAIR || base.condition == change) return@synchronized original
        activate(base.id,original.current,base.sequence,false,change)
    }

    private fun append(
        id: String, base: ArchivedTable?, name: String, shape: TableShape, landmarks: LandmarkSet?,
        evidence: RevisionEvidence = RevisionEvidence(), active: () -> Boolean = { true },
        family: TableFamily? = base?.current?.family?.takeIf { landmarks != null && it.supports(shape) },
    ): ArchivedTable {
        val version = TableVersion(newId(), base?.current?.id, (base?.head?.sequence ?: 0) + 1,
            name.trim(), shape, landmarks, evidence,family)
        validate(shape)
        val body = version.toJson(id)
        val file = File(archive(id), "${version.id}.json")
        check(!file.exists())
        writeJson(file, body, available)
        val checked = readVersion(id, version.id)
        validate(checked.shape)
        if (base != null) requireCurrent(base.head)
        if (!active()) throw ExpiredTableUpdate()
        return activate(id,checked,version.number,base?.head?.automaticDetails == true && landmarks != null,
            base?.head?.condition ?: TableChange.NONE)
    }

    fun undo(base: TableHead): ArchivedTable = synchronized(lock) {
        val prior = requireNotNull(previous(base)) { "没有可撤回的版本" }
        validate(prior.shape)
        activate(base.id,prior,base.sequence,base.automaticDetails && prior.landmarks != null,base.condition)
    }

    private fun activate(
        id: String, version: TableVersion, sequence: Int, auto: Boolean, condition: TableChange,
        familyToken: String? = null,
    ): ArchivedTable {
        check(!forgotten(id))
        val head = TableHead(id, version.id, newId(), sequence,auto,condition,familyToken)
        val pointer = JSONObject().put("v", 1).put("table", id).put("version", head.version)
            .put("generation", head.generation).put("sequence", sequence).put("autoDetails",auto)
            .put("condition",condition.name).put("contribution",familyToken)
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
        val saved = TableHead(id, json.getString("version"), json.getString("generation"), json.getInt("sequence"),
            if (json.has("autoDetails")) json.get("autoDetails") as Boolean else false,
            if (json.has("condition")) TableChange.valueOf(json.getString("condition")) else TableChange.NONE,
            if (json.has("contribution")) json.get("contribution") as String else null)
        val head = if (saved.familyToken != null && revoked(saved.generation).exists())
            saved.copy(familyToken=null) else saved
        val record = readVersion(id, head.version)
        require(record.number <= head.sequence && (!head.automaticDetails || record.landmarks != null))
        val usable = if (head.condition == TableChange.NONE) record
            else record.copy(landmarks=null,evidence=RevisionEvidence(),family=null)
        return ArchivedTable(head,usable)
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
