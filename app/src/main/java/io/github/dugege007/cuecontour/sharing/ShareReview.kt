package io.github.dugege007.cuecontour.sharing

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** 只属于当前确认页。选择与文件一一对应，不保存到进程恢复状态。 */
internal class ShareReview(
    initial: List<ShareAttachment>,
    checked: Set<Uri> = initial.map { it.uri }.toSet(),
) {
    var files by mutableStateOf(initial.toList())
        private set
    var selected by mutableStateOf(checked.toSet())
        private set
    var message by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
    val chosen get() = files.filter { it.uri in selected }
    val ready get() = !busy && selected.isNotEmpty() && chosen.all { it.usable }

    init {
        val addresses = files.map { it.uri }.toSet()
        require(addresses.size == files.size && addresses.containsAll(selected))
    }

    fun select(uris: Set<Uri>) {
        if (busy) return
        selected = files.map { it.uri }.filter { it in uris }.toSet()
        message = null
    }

    fun keepOnly(kind: ShareKind) {
        select(chosen.filter { it.kind == kind }.map { it.uri }.toSet())
    }

    fun remove(uri: Uri) {
        if (busy) return
        files = files.filterNot { it.uri == uri }
        selected = selected - uri
        message = null
    }

    /** 多次打开选择器时，只勾选新添加的文件，不恢复之前取消的勾选。 */
    suspend fun add(uris: List<Uri>, inspect: (Uri) -> ShareAttachment) {
        if (busy || uris.isEmpty()) return
        val known = files.mapTo(mutableSetOf()) { it.uri }
        val fresh = uris.filter { known.add(it) }
        if (fresh.isEmpty()) {
            message = "文件已在清单中，请直接勾选。"
            return
        }
        busy = true
        message = null
        try {
            val added = withContext(Dispatchers.IO) {
                fresh.map { uri ->
                    ensureActive()
                    inspect(uri)
                }
            }
            files = files + added
            selected = selected + fresh
        } finally {
            busy = false
        }
    }

    /** 调用者锁定操作后只检查已勾选的文件，失效和变化均须明确处理。 */
    suspend fun verify(inspect: (Uri) -> ShareAttachment): ShareRequest? {
        val snapshot = chosen
        if (snapshot.isEmpty() || snapshot.any { !it.usable }) return null
        val errors = withContext(Dispatchers.IO) {
            buildMap {
                for (old in snapshot) {
                    ensureActive()
                    val fresh = inspect(old.uri)
                    when {
                        !fresh.usable -> put(old.uri, fresh.problem ?: "请重新选择文件")
                        fresh.uri != old.uri || fresh.displayName != old.displayName ||
                            fresh.mimeType != old.mimeType ||
                            (old.sizeBytes != null && fresh.sizeBytes != null && old.sizeBytes != fresh.sizeBytes) ->
                            put(old.uri, "文件信息已变化，请重新选择")
                    }
                }
            }
        }
        if (errors.isNotEmpty()) {
            files = files.map { old -> errors[old.uri]?.let { old.copy(problem = it) } ?: old }
            message = "请取消勾选异常文件，或返回重新选择。"
            return null
        }
        return ShareRequest(snapshot)
    }
}
