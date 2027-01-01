package io.github.dugege007.cuecontour.sharing

import android.content.ClipData
import android.content.Intent

/** 只从最终勾选项构造。调用方之后改变选择不会改变本次授权。 */
internal class ShareRequest(selected: List<ShareAttachment>) {
    val files = selected.toList()
    init {
        require(files.isNotEmpty() && files.all { it.usable })
        require(files.distinctBy { it.uri }.size == files.size)
    }

    val mimeType = files.map { it.mimeType }.distinct().singleOrNull() ?: when (
        files.map { it.kind }.distinct().singleOrNull()
    ) {
        ShareKind.VIDEO -> "video/*"
        ShareKind.IMAGE -> "image/*"
        else -> "*/*"
    }
}

internal object SystemShare {
    /** 选择器和接收端用同一组 URI。不转发文件选择器的权限或其他 extras。 */
    fun chooser(request: ShareRequest): Intent {
        val uris = request.files.mapTo(ArrayList()) { it.uri }
        val send = Intent().apply {
            type = request.mimeType
            if (uris.size == 1) {
                action = Intent.ACTION_SEND
                putExtra(Intent.EXTRA_STREAM, uris.first())
            } else {
                action = Intent.ACTION_SEND_MULTIPLE
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            }
            clipData = ClipData("CueContour", arrayOf(request.mimeType), ClipData.Item(uris.first())).apply {
                for (index in 1 until uris.size) addItem(ClipData.Item(uris[index]))
            }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, null)
    }
}
