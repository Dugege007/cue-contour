package io.github.dugege007.cuecontour.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.dugege007.cuecontour.capture.ScanState
import io.github.dugege007.cuecontour.core.TableShape
import kotlinx.coroutines.*

/** 球局确认不会隐式同意记桌。单图只允许显式保存一个没有定位特征的参考。 */
@Composable
internal fun RememberTable(scan: ScanState, recording: Boolean) {
    val session = scan.session ?: return
    val table = session.draft.table
    val archive = rememberTables()
    val scope = rememberCoroutineScope()
    var editor by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val reference = scan.reference
    val choice = scan.tableChoice
    if (reference != null || choice != null) {
        Text(
            if (reference != null) "手动参考 · ${reference.current.name} · 第 ${reference.current.number} 版"
            else choice.orEmpty(),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton({ editor = true }, enabled = !recording) { Text("记住这张桌") }
        TextButton({ scan.tableDecision("仅本次 · 未保存球桌") }) { Text("仅本次") }
    }
    if (recording) Text("停止录像后可保存桌型参考。", style = MaterialTheme.typography.bodySmall)
    if (editor && !recording) {
        val shape = remember(table) { TableShape.template(table) }
        TableEditor(shape, null, busy, error, { editor = false; error = null }) { name, model ->
            if (!busy) {
                busy = true
                val round = scan.round
                scope.launch {
                    try {
                        val saved = withContext(Dispatchers.IO) { archive.create(name, model) }
                        if (scan.round == round && scan.session === session) {
                            scan.tableDecision("已保存手动参考 · ${saved.current.name}")
                        }
                        editor = false
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        error = "未保存，请检查本机存储空间。"
                    } finally { busy = false }
                }
            }
        }
    }
}
