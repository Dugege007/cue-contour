package io.github.dugege007.cuecontour.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import io.github.dugege007.cuecontour.history.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

private val previews = Semaphore(1)

@Composable
internal fun clipPicture(archive: ClipArchive, clip: Clip): ImageBitmap? {
    return produceState<ImageBitmap?>(null,archive,clip.id,clip.spec) {
        if (clip.spec != null) value = withContext(Dispatchers.IO) {
            previews.withPermit { archive.thumbnail(clip.id)?.asImageBitmap() }
        }
    }.value
}

@Composable
internal fun ClipInfo(archive: ClipArchive, clip: Clip) {
    if (clip.interrupted) {
        Text("资料不完整 · 仅可导出原画",style=MaterialTheme.typography.bodySmall,
            color=MaterialTheme.colorScheme.error)
        return
    }
    if (clip.options?.ar != true) return
    val details by produceState<ClipHealth?>(null,archive,clip) {
        value = withContext(Dispatchers.IO) { ClipHealth.read(archive,clip) }
    }
    details?.let { item ->
        val style = MaterialTheme.typography.bodySmall
        Text(item.coverage,style=style)
        item.sensors?.let { Text(it,style=style,color=MaterialTheme.colorScheme.onSurfaceVariant) }
        if (item.issues.isNotEmpty())
            Text(item.issues.joinToString(" · "),style=style,color=MaterialTheme.colorScheme.error)
    }
}
