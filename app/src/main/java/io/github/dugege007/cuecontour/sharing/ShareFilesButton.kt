package io.github.dugege007.cuecontour.sharing

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.dugege007.cuecontour.R
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

/** 不依赖历史索引。退出确认页就丢弃临时地址，重建后不能自行重开选择器。 */
@Composable
internal fun ShareFilesButton(enabled: Boolean = true) {
    var open by remember { mutableStateOf(false) }
    BoxWithConstraints {
        val compact = maxWidth < (248 * LocalDensity.current.fontScale).dp
        TextButton({ open = true }, enabled = enabled && !open,
            modifier = Modifier.testTag("shareFiles").semantics {
                if (compact) contentDescription = "选择文件分享"
            }) {
            Icon(painterResource(R.drawable.ic_share), null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(if (compact) "分享" else "选择文件分享")
        }
    }
    if (open) FileShareDialog { open = false }
}

@Composable
private fun FileShareDialog(dismiss: () -> Unit) {
    val review = remember { ShareReview(emptyList()) }
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var picking by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (picking) {
            picking = false
            review.busy = false
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                review.add(uris) { ShareAttachment.inspect(resolver, it) }
            }
        }
    }

    fun pick(all: Boolean) {
        if (review.busy) return
        picking = true
        review.busy = true
        review.message = null
        try {
            picker.launch(if (all) arrayOf("*/*") else arrayOf(
                "application/zip", "application/x-zip-compressed", "application/x-zip", "video/*", "image/*",
            ))
        } catch (_: Exception) {
            picking = false
            review.busy = false
            review.message = "无法打开文件选择器，请检查系统文件应用。"
        }
    }

    LaunchedEffect(Unit) { pick(false) }
    val types = review.chosen.mapNotNull { it.kind }.toSet()
    val summary = buildString {
        if (review.files.isEmpty()) {
            append("可从下载目录或相册选择 ZIP、视频和截图，支持分次添加。找不到文件时试试「显示所有文件」。")
        } else {
            if (ShareKind.ZIP in types) append("ZIP 包内容未核验，可能含原画、声音和传感器资料。")
            if (ShareKind.VIDEO in types) append("视频按原样分享，可能含声音。")
            if (ShareKind.IMAGE in types) append("请确认图片中没有需要遮挡的个人信息。")
            if (types.isEmpty()) append("请勾选要分享的文件。")
        }
    }
    ShareDialog(review, "选择文件分享", summary, emptyMap(), onAdd = ::pick, dismiss = dismiss)
}
