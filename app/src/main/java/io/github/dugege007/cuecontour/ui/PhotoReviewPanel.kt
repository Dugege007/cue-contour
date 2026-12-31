package io.github.dugege007.cuecontour.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.dugege007.cuecontour.capture.PhotoReview
import io.github.dugege007.cuecontour.capture.Origin
import io.github.dugege007.cuecontour.capture.CaptureRequest

@Composable
internal fun PhotoReviewPanel(
    review: PhotoReview, preview: Boolean, toggle: () -> Unit, request: (manual: Boolean, choose: Boolean) -> Unit,
    recording: RecordControls? = null,
) {
    var explain by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val shooting = review.origin == Origin.STILL
    val report = review.report
    if (preview) {
        Text("多图对照 · 只读", style = MaterialTheme.typography.titleMedium, color = colors.primary,
            modifier = Modifier.testTag("readOnlyComparison"))
        Text("仅显示由多角度相互印证的候选。漏球和错位仍需核对，当前球局保持原样。",
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
    if (preview || review.count > 1 || report.zoneViews.containsValue(0)) PhotoCoverage(report)
    if (review.manualSupplements > 0) {
        Text("共 ${review.count} 张 · ${review.manualSupplements} 张补图经手动标定",
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
    review.lastSelection?.let {
        val detail = if (it.eligible == 1) "仅 1 帧可用" else "从 ${it.eligible} 帧中选 1 张"
        Text("上次补拍共 ${it.examined} 帧 · $detail", Modifier.testTag("lastFrameChoice"),
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
    if (review.available) {
        OutlinedButton(toggle, modifier = Modifier.fillMaxWidth()) {
            Text(if (preview) "返回当前球位" else "查看多图对照")
        }
    }
    if (review.canAdd) {
        Text(if (shooting) "球位不变，换角度拍全四角。最多 ${CaptureRequest.LIMIT} 帧择一，只供对照。"
            else "选同一静止球局的另一角度，只供对照。",
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton({ request(false, shooting) }, Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 8.dp)) {
                Text(when {
                    shooting -> if (review.available) "再补拍" else "换角度补拍"
                    review.available -> "再补一张"
                    else -> "补一张照片"
                })
            }
            TextButton({ explain = true }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                Text(if (shooting) "补拍选项" else "补图选项")
            }
        }
    }
    if (explain) {
        var manual by remember { mutableStateOf(false) }
        var choose by remember { mutableStateOf(shooting) }
        AlertDialog(
            onDismissRequest = { explain = false },
            title = {
                if (shooting && recording != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RecordingStatus(recording,Modifier.weight(1f))
                        RecordButton(recording)
                    }
                } else Text(if (shooting) "换个角度补拍同一局" else "选择同一局的照片")
            },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("请确认球没有动过，换个角度拍全同一张桌的四角。最多对照 8 张照片。")
                    Spacer(Modifier.height(10.dp))
                    Text(if (shooting) "补拍只用于核对，保留当前球位和撤销。录像仍由你单独控制。"
                        else "只用于本次核对，不保存照片，也不会替换已经调整的球位。")
                    Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically) {
                        Text("先核对补图四角",Modifier.weight(1f))
                        Switch(manual,{ manual = it },Modifier.testTag("manualSupplement").semantics {
                            contentDescription = "先核对补图四角"
                        })
                    }
                    if (shooting) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("连拍选清晰帧", Modifier.weight(1f))
                            Switch(choose, { choose = it }, Modifier.testTag("chooseFrame").semantics {
                                contentDescription = "连拍选清晰帧"
                            })
                        }
                        if (choose) Text("按下快门后请握稳。最多比较 ${CaptureRequest.LIMIT} 帧，只用 1 张。",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = { TextButton({ explain = false; request(manual, choose) }) {
                Text(if (shooting) "开始补拍" else "选择对照图")
            } },
            dismissButton = { TextButton({ explain = false }) { Text("取消") } },
        )
    }
}
