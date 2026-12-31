package io.github.dugege007.cuecontour.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.dugege007.cuecontour.capture.PhotoReview
import io.github.dugege007.cuecontour.core.TableZone

private val TableZone.label get() = when (this) {
    TableZone.TOP_LEFT -> "左上"
    TableZone.TOP_RIGHT -> "右上"
    TableZone.MIDDLE_LEFT -> "左中"
    TableZone.MIDDLE_RIGHT -> "右中"
    TableZone.BOTTOM_LEFT -> "左下"
    TableZone.BOTTOM_RIGHT -> "右下"
}

@Composable
internal fun PhotoReviewPanel(
    review: PhotoReview, preview: Boolean, toggle: () -> Unit, request: () -> Unit,
) {
    var explain by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val report = review.report
    if (preview) {
        Text("多图对照 · 只读", style = MaterialTheme.typography.titleMedium, color = colors.primary,
            modifier = Modifier.testTag("readOnlyComparison"))
        Text("仅显示由多角度相互印证的候选。漏球和错位仍需核对，当前球局保持原样。",
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        if (report.revisit.isNotEmpty()) {
            val labels = report.revisit.sortedBy { it.ordinal }.joinToString("、") { it.label }
            Text("建议核对平面图的$labels 区域", style = MaterialTheme.typography.bodySmall)
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (review.available) {
            OutlinedButton(toggle, modifier = Modifier.weight(1f)) {
                Text(if (preview) "返回当前球位" else "查看多图对照")
            }
        }
        if (review.canAdd) {
            TextButton({ explain = true }) { Text(if (review.available) "再补一张" else "补一张照片") }
        }
        if (!review.available) Text("同一局，换个角度核对", Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
    if (explain) {
        AlertDialog(
            onDismissRequest = { explain = false },
            title = { Text("选择同一局的照片") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("请确认球没有动过，换个角度拍全同一张桌的四角。最多对照 8 张照片。")
                    Spacer(Modifier.height(10.dp))
                    Text("只用于本次核对，不保存照片，也不会替换已经调整的球位。")
                }
            },
            confirmButton = { TextButton({ explain = false; request() }) { Text("选择对照图") } },
            dismissButton = { TextButton({ explain = false }) { Text("取消") } },
        )
    }
}
