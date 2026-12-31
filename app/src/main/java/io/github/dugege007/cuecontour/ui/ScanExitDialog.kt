package io.github.dugege007.cuecontour.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

internal enum class ScanExit(val title: String) {
    CALIBRATE("重新标定"), RESCAN("重新取景"), SWITCH("换一张桌"), REBUILD("重新建桌"), HOME("返回首页"),
}

/** 当前片段有自己的局号。用户先停止并看到封装结果，才能选择下一局。 */
@Composable
internal fun ScanExitDialog(
    action: ScanExit, record: RecordControls, tableLabel: String, edited: Boolean,
    dismiss: () -> Unit, accept: (ScanExit) -> Unit,
) {
    val busy = record.active || record.preparing || record.saving
    var hadClip by remember { mutableStateOf(record.active) }
    if (record.active && !hadClip) SideEffect { hadClip = true }
    val mustFinish = action != ScanExit.CALIBRATE && busy
    val colors = MaterialTheme.colorScheme
    @Composable
    fun details(modifier: Modifier) {
        Column(modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(action.title, style = MaterialTheme.typography.titleLarge)
            if (busy) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RecordingStatus(record,Modifier.weight(1f))
                    RecordButton(record)
                }
            } else if (hadClip && record.clipResult != null) {
                Text(record.clipResult,style = MaterialTheme.typography.bodySmall,color = colors.onSurfaceVariant)
            }
            if (mustFinish) Text("先停止录像，保存完成后才能换局。",style = MaterialTheme.typography.bodyMedium)
            if (edited) Text("离开会放弃当前未保存的球位调整。",color = colors.error,
                style = MaterialTheme.typography.bodyMedium)
            when (action) {
                ScanExit.RESCAN -> {
                    Text(tableLabel,color = colors.primary,style = MaterialTheme.typography.titleMedium)
                    Text("重扫保留桌型，换桌解除手选。两种操作都要重拍四角和球位。",
                        style = MaterialTheme.typography.bodyMedium)
                }
                ScanExit.REBUILD -> Text("保留原档和已存球局。重新拍摄并核对后，可以另存球桌。")
                ScanExit.SWITCH -> Text("清空当前画面和手选，重新选择球桌。已存记录不会改变。")
                else -> Unit
            }
        }
    }
    @Composable
    fun buttons(modifier: Modifier) {
        Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Button({ accept(action) },Modifier.fillMaxWidth(),enabled = !mustFinish) {
                Text(if (action == ScanExit.RESCAN) "重扫本局" else "继续")
            }
            if (action == ScanExit.RESCAN) {
                OutlinedButton({ accept(ScanExit.SWITCH) }, Modifier.fillMaxWidth(),enabled = !mustFinish) {
                    Text("换一张桌")
                }
            }
            TextButton(dismiss,Modifier.fillMaxWidth()) { Text(if (busy) "返回本局" else "取消") }
        }
    }
    Dialog(onDismissRequest = dismiss,properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.padding(16.dp)) {
            val wide = maxWidth >= 470.dp && maxWidth > maxHeight
            val width = if (wide) 590.dp else 380.dp
            Surface(modifier = Modifier.widthIn(max = width).fillMaxWidth(),
                shape = MaterialTheme.shapes.extraLarge,color = colors.surfaceContainerHigh) {
                if (wide) {
                    Row(Modifier.padding(18.dp),horizontalArrangement = Arrangement.spacedBy(20.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        details(Modifier.weight(1f))
                        buttons(Modifier.width(164.dp))
                    }
                } else {
                    Column(Modifier.padding(22.dp),verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        details(Modifier.weight(1f,fill = false))
                        buttons(Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }
}
