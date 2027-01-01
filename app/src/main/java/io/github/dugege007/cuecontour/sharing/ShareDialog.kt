package io.github.dugege007.cuecontour.sharing

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.Locale
import kotlinx.coroutines.*

@Composable
internal fun ShareDialog(
    review: ShareReview,
    title: String,
    summary: String,
    labels: Map<Uri, String>,
    onAdd: ((Boolean) -> Unit)? = null,
    dismiss: () -> Unit,
) {
    val resolver = LocalContext.current.contentResolver
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf<Job?>(null) }
    val chooser = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        // 返回只解除操作锁，不能据此认定已发送或已收到。
        review.busy = false
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) checking?.cancel()
        }
        lifecycle.addObserver(observer)
        onDispose {
            checking?.cancel()
            lifecycle.removeObserver(observer)
        }
    }

    fun close() {
        checking?.cancel()
        dismiss()
    }

    fun confirm() {
        if (!review.ready || lifecycle.currentState != Lifecycle.State.RESUMED) return
        review.busy = true
        review.message = null
        // 立即进入 try/finally。即使下一帧前就切到后台，取消也能解除锁定。
        checking = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var opened = false
            try {
                val request = review.verify { ShareAttachment.inspect(resolver, it) } ?: return@launch
                ensureActive()
                if (lifecycle.currentState != Lifecycle.State.RESUMED) return@launch
                chooser.launch(SystemShare.chooser(request))
                opened = true
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                review.message = "无法打开系统分享，请重新选择或减少文件数量。"
            } finally {
                checking = null
                if (!opened) review.busy = false
            }
        }
    }

    val all = review.files.map { it.uri }.toSet()
    val scroll = rememberLazyListState()
    var selectedOnly by remember { mutableStateOf(false) }
    val rows = review.files.withIndex().filter { !selectedOnly || it.value.uri in review.selected }
    fun showSelected(only: Boolean) {
        selectedOnly = only
        scroll.requestScrollToItem(0)
    }
    val colors = MaterialTheme.colorScheme
    Dialog(onDismissRequest = ::close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.widthIn(max = 600.dp).fillMaxSize(),
            color = colors.background,
        ) {
            Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(::close) { Text("返回") }
                    Text(if (selectedOnly) "已选文件" else title, Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium)
                    TextButton({
                        if (selectedOnly) showSelected(false)
                        else review.select(if (all == review.selected) emptySet() else all)
                    }, enabled = !review.busy && all.isNotEmpty()) {
                        Text(when {
                            selectedOnly -> "显示全部"
                            all.isEmpty() -> "全选"
                            all == review.selected -> "清空选择"
                            onAdd != null -> "全选"
                            else -> "全选已完成"
                        })
                    }
                }
                LazyColumn(
                    state = scroll,
                    modifier = Modifier.weight(1f).testTag("shareList"),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item {
                        Text(summary, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                    }
                    if (onAdd != null && !selectedOnly) item {
                        FileActions(review, onAdd)
                    }
                    items(rows, key = { it.value.uri }) { (index, file) ->
                        val checked = file.uri in review.selected
                        Surface(
                            color = if (checked) colors.secondaryContainer else colors.surfaceContainer,
                            shape = MaterialTheme.shapes.medium,
                        ) {
                            Row(
                                Modifier.fillMaxWidth().testTag("shareItem-$index")
                                    .toggleable(checked, !review.busy, Role.Checkbox) {
                                        review.select(if (it) review.selected + file.uri else review.selected - file.uri)
                                        if (selectedOnly && review.selected.isEmpty()) showSelected(false)
                                    }.padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(checked, onCheckedChange = null, enabled = !review.busy)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(file.displayName, style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium)
                                    val label = labels[file.uri] ?: "第 ${index + 1} 项"
                                    Text("$label · ${file.kind?.label ?: "未知类型"} · ${file.sizeBytes?.let(::sizeLabel) ?: "大小未知"}",
                                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                                    file.problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.error) }
                                }
                                if (onAdd != null && !selectedOnly) {
                                    TextButton({ review.remove(file.uri) }, enabled = !review.busy) {
                                        Text("移除")
                                    }
                                }
                            }
                        }
                    }
                }
                ShareFooter(review, selectedOnly, { showSelected(true) }, ::confirm)
            }
        }
    }
}

@Composable
private fun ShareFooter(review: ShareReview, selectedOnly: Boolean, show: () -> Unit, confirm: () -> Unit) {
    val chosen = review.chosen
    val mixed = chosen.mapNotNull { it.kind }.distinct().size > 1
    val problem = review.message ?: if (chosen.any { !it.usable }) "请处理勾选的异常文件。" else null
    val colors = MaterialTheme.colorScheme
    @Composable fun details(modifier: Modifier) {
        Column(modifier) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(selectionLabel(chosen), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                if (!selectedOnly && chosen.isNotEmpty() && review.files.size > 1) {
                    TextButton(show, enabled = !review.busy) { Text("查看已选") }
                }
            }
            if (problem != null) Text(problem, color = colors.error, style = MaterialTheme.typography.bodySmall)
            else if (mixed) Text("部分应用不接收混合类型，可改选同类文件。",
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
    @Composable fun action(modifier: Modifier) {
        Button(confirm, modifier.testTag("shareConfirm"), enabled = review.ready) {
            Text(when {
                review.busy -> "正在核对…"
                mixed -> "继续混选并分享（${chosen.size}）"
                else -> "打开系统分享（${chosen.size}）"
            })
        }
    }
    BoxWithConstraints {
        // 横握和放大字体时保留清单滚动区，提示过长也能滚动到确认按钮。
        Surface(color = colors.surface) {
            val area = Modifier.fillMaxWidth().heightIn(max = maxHeight * .58f)
                .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)
            if (maxWidth >= 460.dp && maxHeight < 360.dp) {
                Row(area, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    details(Modifier.weight(1f))
                    action(Modifier.widthIn(max = 208.dp))
                }
            } else {
                Column(area, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    details(Modifier.fillMaxWidth())
                    action(Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun FileActions(review: ShareReview, onAdd: (Boolean) -> Unit) {
    val kinds = review.files.mapNotNull { it.kind }.distinct()
    Column {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ onAdd(false) }, enabled = !review.busy) { Text("添加文件") }
            TextButton({ onAdd(true) }, enabled = !review.busy) { Text("显示所有文件") }
        }
        if (kinds.size > 1) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (kind in kinds) {
                val selected = review.chosen.any { it.kind == kind }
                AssistChip(onClick = { review.keepOnly(kind) }, enabled = !review.busy && selected,
                    label = { Text(if (kind == ShareKind.ZIP) "只选 ZIP" else "只选${kind.label}") })
            }
        }
    }
}

private fun sizeLabel(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> String.format(Locale.ROOT, "%.1f KiB", bytes / 1024.0)
    else -> String.format(Locale.ROOT, "%.1f MiB", bytes / 1048576.0)
}

internal fun selectionLabel(files: List<ShareAttachment>): String {
    val known = files.mapNotNull { it.sizeBytes }
    val unknown = files.size - known.size
    val total = known.fold(0L) { sum, bytes -> (sum + bytes).takeIf { it >= 0 }
        ?: return "已选 ${files.size} 个文件 · 总大小未知" }
    return "已选 ${files.size} 个文件" + when {
        files.isEmpty() -> ""
        unknown == 0 -> " · ${sizeLabel(total)}"
        known.isEmpty() -> " · 大小未知"
        else -> " · 已知 ${sizeLabel(total)}，另有 ${unknown} 件大小未知"
    }
}
