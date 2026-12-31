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
    onCatalog: (TableCatalog?) -> Unit = {}, update: TableUpdate? = null,
) {
    val store = rememberTables()
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    var list by remember { mutableStateOf<TableCatalog?>(null) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var editor by rememberSaveable { mutableStateOf(false) }
    var editingGeneration by rememberSaveable { mutableStateOf<String?>(null) }
    var action by remember { mutableStateOf<String?>(null) }
    var shoulder by rememberSaveable { mutableStateOf(false) }
    var pendingReview by remember { mutableStateOf(false) }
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
                    shoulder = false
                    pendingReview = false
                }
                val updated = withContext(Dispatchers.IO) { store.catalog() }
                list = updated
                onCatalog(updated)
                if ((editor || shoulder) && selected != null &&
                    updated.entries.none { it.head.id == selected && it.head.generation == editingGeneration }) {
                    editor = false
                    shoulder = false
                    error = "球桌档案已变化，已关闭旧版编辑。请核对当前版。"
                }
                if (selected != null && updated.entries.none { it.head.id == selected }) {
                    selected = null
                    editor = false
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: ExpiredTableUpdate) {
                error = "球桌或取景已变，未采纳。请刷新档案并重新对齐。"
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
            if (current != null) TextButton({ editingGeneration=current.head.generation; editor=true },
                enabled = !busy && current.head.condition != TableChange.REPAIR) { Text("修改") }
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
                    if (pick == null) {
                        FamilySettings(index.families,busy) { enabled ->
                            refresh {
                                store.allowFamily(index.families.consent,enabled)
                                null
                            }
                        }
                    }
                } else {
                    val suggested = update?.takeIf { it.base.head == current.head }
                    TableDetails(current, store, busy,
                        editShoulder = { editingGeneration=current.head.generation; shoulder=true },
                        proposal = suggested?.let { { pendingReview=true } },
                        details = { enabled -> refresh { store.allowDetails(current.head,enabled).head.id } },
                        change = { condition -> action = if (condition == TableChange.CLOTH) "换布" else "维修" },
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
                        contribution = {
                            if (pick == null && index.families.consent.enabled) {
                                ContributionSetting(current,index.families,busy) { enabled ->
                                    refresh {
                                        store.contribute(current.head,index.families.consent,enabled).head.id
                                    }
                                }
                            }
                        },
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
    if (shoulder && current != null) {
        ShoulderEditor(current.current.shape,busy,error,{ shoulder=false }) { model ->
            refresh { store.revise(current.head,current.current.name,model).head.id }
        }
    }
    if (pendingReview && update != null && update.base.head == current?.head) {
        RevisionPanel(update.base.current.shape,update.next,update.evidence,busy,error,{ pendingReview=false }) {
            refresh { store.accept(update,confirmed=true).head.id }
        }
    }
    if ((action == "换布" || action == "维修") && current != null) {
        val repair = action == "维修"
        AlertDialog(
            onDismissRequest = { if (!busy) action=null },
            title = { Text(if (repair) "已更换库边或修袋？" else "这张桌换过台呢？") },
            text = {
                Text(if (repair) "停用这张桌的识别和标定，保留档案与历史。请复测后另建球桌。撤回旧版也不会解除停用。"
                else "停用旧定位细节，仍可手选尺寸。原始记录和历史保留，撤回参数不会恢复旧定位。")
            },
            confirmButton = {
                TextButton({ refresh {
                    store.markChanged(current.head,if (repair) TableChange.REPAIR else TableChange.CLOTH).head.id
                } },enabled=!busy) { Text("确认停用") }
            },
            dismissButton = { TextButton({ action=null },enabled=!busy) { Text("取消") } },
        )
    } else if (action != null && current != null) {
        val deleting = action == "忘记"
        AlertDialog(
            onDismissRequest = { if (!busy) action = null },
            title = { Text(if (deleting) "忘记这张桌？" else "撤回本次修改？") },
            text = { Text(if (deleting)
                "移除「${current.current.name}」的所有版本、定位细节和同型贡献。保留历史球局和录像，忘记后无法恢复。"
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
    undo: () -> Unit, forget: () -> Unit, editShoulder: () -> Unit, proposal: (() -> Unit)?,
    details: (Boolean) -> Unit, change: (TableChange) -> Unit,
    contribution: @Composable () -> Unit,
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
    if (comparing) {
        Text("上一版 · ${shown.name}", color = colors.primary)
        Text("从上一版到当前版",style=MaterialTheme.typography.labelLarge)
        DimensionChanges(shown.shape,active.shape,profile=true)
    }
    when (entry.head.condition) {
        TableChange.CLOTH -> Text("已换台呢 · 旧定位已停用，尺寸仍可手选。")
        TableChange.REPAIR -> Text("已维修 · 请复测后另建球桌，旧档仅供查阅。",color=colors.error)
        else -> Unit
    }
    TablePreview(model)
    if (select != null) {
        Button(select, enabled = !busy && !comparing && entry.head.condition != TableChange.REPAIR &&
            active.forCalibration() != null, modifier = Modifier.fillMaxWidth()) {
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
    RevisionResult(shown.evidence)
    if (!comparing) contribution()
    if (!comparing && entry.head.condition != TableChange.REPAIR) {
        OutlinedButton(editShoulder,enabled=!busy,modifier=Modifier.fillMaxWidth()) { Text("校对袋肩") }
        if (proposal != null) Button(proposal,enabled=!busy,modifier=Modifier.fillMaxWidth()) {
            Text("查看补测建议")
        }
        if (active.landmarks != null) {
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("允许自动补充定位细节")
                    Text("仅限已独立复核的缺失位置。改尺寸仍需确认。",style=MaterialTheme.typography.bodySmall)
                }
                Switch(entry.head.automaticDetails,details,enabled=!busy,modifier=Modifier.testTag("autoDetails"))
            }
            TextButton({ change(TableChange.CLOTH) },enabled=!busy) { Text("已更换台呢") }
        }
        TextButton({ change(TableChange.REPAIR) },enabled=!busy) { Text("已换库或修袋") }
    }
    if (badParent) Text("上一版无法读取，当前版本已保留。", color = colors.error)
    if (prior != null) OutlinedButton(undo, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("撤回到上一版") }
    TextButton(forget, enabled = !busy && !comparing, modifier = Modifier.fillMaxWidth()) { Text("忘记这张桌", color = colors.error) }
}
