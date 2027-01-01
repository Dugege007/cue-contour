package io.github.dugege007.cuecontour.history

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.io.IOException
import java.util.concurrent.CancellationException

internal class SavedExport(val uri: Uri, val label: String, private val mime: String) {
    fun share(context: Context) {
        val request = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM,uri)
            clipData = ClipData.newRawUri("CueContour",uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(request,"分享已选文件"))
    }
}

/** 仅在用户点击导出后写入。Android 10 起先隐藏未完成下载，失败只撤销本次插入的条目。 */
internal class ExportDestination(private val context: Context, archive: ClipArchive) {
    private val resolver = context.contentResolver
    private val exporter = ClipExport(archive,context.cacheDir)
    fun save(selection: ExportSelection, destination: Uri?, progress: (Float) -> Unit): SavedExport {
        val estimate = exporter.estimate(selection)
        val free = StatFs(context.cacheDir.path).availableBytes
        val extra = if (selection.includeAr || selection.mute) estimate else 0L
        if (free < extra + (if (destination == null) estimate else 0L) + 16L*1024*1024)
            throw ExportSpaceLow()
        val path = Environment.DIRECTORY_DOWNLOADS+"/CueContour/Exports/"
        val uri = destination ?: if (Build.VERSION.SDK_INT >= 29) {
            resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME,selection.name)
                put(MediaStore.MediaColumns.MIME_TYPE,selection.mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH,path)
                put(MediaStore.MediaColumns.IS_PENDING,1)
            }) ?: throw IOException("下载目录不可用")
        } else throw IOException("请用系统另存为")
        require(uri.scheme == "content")
        try {
            val receipt = ExportReceipt()
            var highest = 0f
            fun advance(value: Float) {
                highest = maxOf(highest,value)
                progress(highest)
            }
            val raw = requireNotNull(resolver.openOutputStream(uri,"w"))
            receipt.stream(raw) { sent -> advance(minOf(1f,sent.toFloat()/estimate)*.78f) }.use { stream ->
                exporter.write(selection,stream) { advance(it*.78f) }
            }
            try {
                val input = resolver.openInputStream(uri) ?: throw ExportReadbackFailed()
                input.use { receipt.verify(it) { step -> advance(.78f+step*.21f) } }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                throw ExportReadbackFailed(failure)
            }
            progress(1f)
            if (destination == null && Build.VERSION.SDK_INT >= 29) {
                check(resolver.update(uri,ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING,0) },
                    null,null) == 1)
            }
        } catch (error: Throwable) {
            if (destination == null) runCatching { resolver.delete(uri,null,null) }
            throw error
        }
        var title = selection.name
        var parent = if (destination == null) path else "所选位置 / "
        runCatching {
            resolver.query(uri,null,null,null,null)?.use {
                if (it.moveToFirst()) {
                    val display = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (display >= 0) title = it.getString(display) ?: title
                    if (Build.VERSION.SDK_INT >= 29) {
                        val folder = it.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                        if (folder >= 0) parent = it.getString(folder) ?: parent
                    }
                }
            }
        }
        return SavedExport(uri,parent+title,selection.mime)
    }
}
