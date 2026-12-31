package io.github.dugege007.cuecontour.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.dugege007.cuecontour.core.*
import io.github.dugege007.cuecontour.history.*
import kotlinx.coroutines.*

internal val LocalTables = staticCompositionLocalOf<TableArchive?> { null }

@Composable
internal fun rememberTables(): TableArchive {
    val context = LocalContext.current.applicationContext
    return LocalTables.current ?: remember(context) { TableArchive(context) }
}

private val Dimension.description get() = when (source) {
    Evidence.TEMPLATE -> "模板推定"
    Evidence.FIT -> "拟合"
    Evidence.MANUAL -> "手动指定"
    Evidence.MEASURED -> "独立测量"
} + if (locked) " · 已锁定" else ""

private val TableShape.sizeLabel get() = "${length.mm.mmText()} × ${width.mm.mmText()} mm"

@Composable
internal fun TableShelf(
    profile: TableProfiles, back: () -> Unit, pick: ((ArchivedTable) -> Unit)? = null,
    onCatalog: (TableCatalog?) -> Unit = {},
) {
    val store = rememberTables()
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    var list by remember { mutableStateOf<TableCatalog?>(null) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var editor by rememberSaveable { mutableStateOf(false) }
    var action by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val current = list?.entries?.firstOrNull { it.head.id == selected }
    val template = remember(profile) { TableShape.template(profile.table) }

    fun refresh(change: (() -> String?)? = null) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                if (change != null) {
                    selected = withContext(Dispatchers.IO) { change() }
                    editor = false
                    action = null
                }
                val updated = withContext(Dispatchers.IO) { store.catalog() }
                list = updated
                onCatalog(updated)
                if (selected != null && updated.entries.none { it.head.id == selected }) {
                    selected = null
                    editor = false
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                onCatalog(null)
                action = null
                error = "未能读取或保存球桌，请检查存储空间后刷新。"
            } finally {
                busy = false
            }
        }
    }
    LaunchedEffect(store) { refresh() }
    fun leave() {
        if (busy) return
        if (selected != null) {
            selected = null
            error = null
        } else back()
    }
    BackHandler { leave() }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(
            current?.let { "球桌详情" } ?: "我的球桌",
            current?.let { "本机 · ${it.head.id.take(6)}" } ?: "仅保存在这台设备",
            ::leave, backLabel = if (current == null) "返回" else "返回球桌列表",
        ) {
            if (current != null) TextButton({ editor = true }, enabled = !busy) { Text("修改") }
            else TextButton({ editor = true }, enabled = list != null && !busy) { Text("添加球桌") }
        }
        key(selected) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) body@{
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let {
                    Text(it, color = colors.error)
                    TextButton({ refresh() }, enabled = !busy) { Text("刷新") }
                }
                val index = list ?: return@body
                if (index.unreadable > 0) Text("有 ${index.unreadable} 份档案无法读取，已保留原件。", color = colors.error)
                if (index.pendingCleanup > 0) {
                    Text("已停止使用 ${index.pendingCleanup} 张桌，仍有本机文件待清理。", color = colors.error)
                    TextButton({ refresh() }, enabled = !busy) { Text("重试清理") }
                }
                if (current == null) {
                    Text("可为常用球桌起名、记录尺寸。下次扫描时手动选择，仍需核对四角和球位。",
                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                    if (index.entries.isEmpty()) {
                        TablePreview(template)
                        Text("还没有保存球桌", style = MaterialTheme.typography.titleLarge)
                        Text("示例来自 ${profile.title}，不代表实桌测量。", color = colors.onSurfaceVariant)
                    }
                    for (entry in index.entries) {
                        Surface(
                            onClick = { selected = entry.head.id }, enabled = !busy,
                            shape = MaterialTheme.shapes.large, color = colors.surfaceContainer,
                            modifier = Modifier.fillMaxWidth().testTag("table-${entry.head.id}"),
                        ) {
                            Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Text(entry.current.name, fontWeight = FontWeight.SemiBold)
                                    Text(entry.current.shape.sizeLabel, color = colors.onSurfaceVariant)
                                    Text("编号 ${entry.head.id.take(6)} · 第 ${entry.current.number} 版",
                                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                                }
                                Text("查看", color = colors.primary)
                            }
                        }
                    }
                } else {
                    TableDetails(current, store, busy,
                        select = pick?.let { callback ->
                            {
                                if (!busy) {
                                    busy = true
                                    scope.launch {
                                        try {
                                            val checked = withContext(Dispatchers.IO) { store.open(current.head) }
                                            callback(checked)
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (_: Exception) {
                                            error = "桌档已变化，请刷新后再选。"
                                        } finally { busy = false }
                                    }
                                }
                            }
                        },
                        undo = { action = "撤回" },
                        forget = { action = "忘记" },
                    )
                }
            }
        }
    }
    if (editor && list != null) {
        TableEditor(current?.current?.shape ?: template, current?.current?.name, busy, error, { editor = false }) { name, model ->
            refresh {
                if (current == null) store.create(name, model).head.id
                else store.revise(current.head, name, model).head.id
            }
        }
    }
    if (action != null && current != null) {
        val deleting = action == "忘记"
        AlertDialog(
            onDismissRequest = { if (!busy) action = null },
            title = { Text(if (deleting) "忘记这张桌？" else "撤回本次修改？") },
            text = { Text(if (deleting)
                "移除「${current.current.name}」的所有版本和本机参考数据。保留历史球局和录像，忘记后无法恢复。"
            else "恢复上一版的名称和参数，已保存的球局保持原样。") },
            confirmButton = {
                TextButton({
                    refresh {
                        if (deleting) {
                            store.forget(current.head)
                            null
                        } else store.undo(current.head).head.id
                    }
                }, enabled = !busy) { Text(if (deleting) "确认忘记" else "确认撤回") }
            },
            dismissButton = { TextButton({ action = null }, enabled = !busy) { Text("取消") } },
        )
    }
}

@Composable
private fun TableDetails(
    entry: ArchivedTable, store: TableArchive, busy: Boolean, select: (() -> Unit)?,
    undo: () -> Unit, forget: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var prior by remember(entry.head) { mutableStateOf<TableVersion?>(null) }
    var comparing by remember(entry.head) { mutableStateOf(false) }
    var badParent by remember(entry.head) { mutableStateOf(false) }
    LaunchedEffect(entry.head) {
        try {
            prior = withContext(Dispatchers.IO) { store.previous(entry.head) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { badParent = true }
    }
    val active = entry.current
    val shown = prior?.takeIf { comparing } ?: active
    val model = shown.shape
    Text(active.name, style = MaterialTheme.typography.titleLarge)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("第 ${shown.number} 版", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        if (prior != null) TextButton({ comparing = !comparing }) { Text(if (comparing) "查看当前版" else "对比上一版") }
    }
    if (comparing) Text("上一版 · ${shown.name}", color = colors.primary)
    TablePreview(model)
    if (select != null) {
        Button(select, enabled = !busy && !comparing && active.forCalibration() != null, modifier = Modifier.fillMaxWidth()) {
            Text("本局使用当前版")
        }
    }
    Text(model.sizeLabel, style = MaterialTheme.typography.titleLarge)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stacked = maxWidth < 290.dp * LocalDensity.current.fontScale
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for ((label, dim) in listOf("内沿宽" to model.width, "内沿长" to model.length, "球径" to model.ball)) {
                Column {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(label, Modifier.widthIn(min = 56.dp), color = colors.onSurfaceVariant)
                        Text(dim?.let { "${it.mm.mmText()} mm" } ?: "未测", Modifier.weight(1f))
                        if (!stacked && dim != null) Text(dim.description, style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant)
                    }
                    if (stacked && dim != null) Text(dim.description, style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant)
                }
            }
        }
    }
    val shoulders = model.rails.values.flatMap { listOfNotNull(it.start, it.end) }
    val verified = shoulders.count { it.radius.source == Evidence.MEASURED && it.tangent.source == Evidence.MEASURED }
    Text("袋肩实测 $verified / 12 · ${if (model.slate == null) "石板未测" else "含石板参数"}",
        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
    Text("仅供辅助标定。预览包含推定外观，未验证实桌身份和进袋几何。", style = MaterialTheme.typography.bodySmall,
        color = colors.onSurfaceVariant)
    if (badParent) Text("上一版无法读取，当前版本已保留。", color = colors.error)
    if (prior != null) OutlinedButton(undo, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("撤回到上一版") }
    TextButton(forget, enabled = !busy && !comparing, modifier = Modifier.fillMaxWidth()) { Text("忘记这张桌", color = colors.error) }
}
