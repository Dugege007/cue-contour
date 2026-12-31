package io.github.dugege007.cuecontour.ui

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import io.github.dugege007.cuecontour.capture.StripeStore
import kotlinx.coroutines.*

private class LocalProfile : ActivityResultContract<Unit, Uri?>() {
    override fun createIntent(context: Context, input: Unit): Intent =
        Intent(Intent.ACTION_GET_CONTENT).setType("text/plain").addCategory(Intent.CATEGORY_OPENABLE)
            .putExtra(Intent.EXTRA_LOCAL_ONLY, true)

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? =
        if (resultCode == android.app.Activity.RESULT_OK) intent?.data else null
}

@Composable
internal fun StripeSettings(store: StripeStore = StripeStore.open(LocalContext.current)) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var expanded by rememberSaveable { mutableStateOf(false) }
    val active by store.selection.collectAsState()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    fun change(uri: Uri?) {
        if (busy) return
        busy = true
        message = null
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val next = if (uri == null) null else {
                        require(uri.scheme == ContentResolver.SCHEME_CONTENT)
                        requireNotNull(context.contentResolver.openInputStream(uri)?.use { StripeStore.read(it) })
                    }
                    ensureActive()
                    store.save(next)
                }
                message = "已保存，下次扫桌生效。"
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message = "未更改，请检查校准文件和可用空间。"
            } finally {
                busy = false
            }
        }
    }

    val picker = rememberLauncherForActivityResult(remember { LocalProfile() }) { uri ->
        if (uri != null) change(uri)
    }
    Column {
        TextButton({ expanded = !expanded }) { Text(if (expanded) "识球校准  −" else "识球校准  ＋") }
        if (expanded) {
            val source = if (active == null) "随包" else "本机"
            Text("$source · 白面分界 ${(active ?: StripeStore.bundled).whitePercent}% · 只影响全色与花色初检",
                style = MaterialTheme.typography.bodySmall)
            Row {
                TextButton({
                    try {
                        picker.launch(Unit)
                    } catch (_: android.content.ActivityNotFoundException) {
                        message = "未找到文件选择器。"
                    }
                }, enabled = !busy) { Text("导入校准文件") }
                TextButton({ change(null) }, enabled = !busy && active != null) { Text("恢复随包值") }
            }
            val note = if (busy) "正在核对…" else message
            if (note != null) Text(note, style = MaterialTheme.typography.bodySmall)
        }
    }
}
