package io.github.dugege007.cuecontour.sharing

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.util.concurrent.CancellationException

internal enum class ShareKind(val label: String) { ZIP("ZIP"), VIDEO("视频"), IMAGE("图片") }

/** 名称和大小用于用户复核。只有通过检查的内容地址才能进入系统请求。 */
internal data class ShareAttachment(
    val uri: Uri,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long?,
    val problem: String? = null,
) {
    val kind: ShareKind? get() = when {
        mimeType == "application/zip" -> ShareKind.ZIP
        mimeType.startsWith("video/") -> ShareKind.VIDEO
        mimeType.startsWith("image/") -> ShareKind.IMAGE
        else -> null
    }
    val usable get() = problem == null && uri.isContentFile() && kind != null &&
        concrete.matches(mimeType) && (sizeBytes == null || sizeBytes > 0)

    companion object {
        private val concrete = Regex("[a-z0-9.+-]+/[a-z0-9.+_-]+")
        private val controls = Regex("[\\p{Cc}\\u202A-\\u202E\\u2066-\\u2069]")

        private fun normalize(type: String?): String = when (val mime = type.orEmpty()
            .substringBefore(';').trim().lowercase()) {
            "application/x-zip", "application/x-zip-compressed" -> "application/zip"
            "image/jpg", "image/pjpeg" -> "image/jpeg"
            "image/x-png" -> "image/png"
            "video/x-m4v" -> "video/mp4"
            else -> mime
        }

        internal fun resolveType(name: String, declared: String?): String? {
            val type = normalize(declared)
            val extension = name.substringAfterLast('.', "").lowercase()
            val guessed = normalize(MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension))
            return when (type) {
                "", "*/*", "application/octet-stream", "binary/octet-stream" -> guessed.ifEmpty { null }
                "image/*", "video/*" -> guessed.takeIf { it.startsWith(type.removeSuffix("*")) }
                else -> type.takeIf { guessed.isEmpty() || guessed == it }
            }
        }

        /** 在 IO 线程只探读一个字节，不为大包创建副本。缺失大小与零字节要分开处理。 */
        fun inspect(resolver: ContentResolver, uri: Uri): ShareAttachment {
            var name = "未命名文件"
            var size: Long? = null
            var type = ""
            fun failed(reason: String) = ShareAttachment(uri, name, type, size, reason)
            if (!uri.isContentFile()) return failed("请从系统文件选择器重新选择")
            return try {
                val fields = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
                resolver.query(uri, fields, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val title = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val length = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (title >= 0) name = cursor.getString(title)?.replace(controls, " ")
                            ?.trim()?.takeIf { it.isNotBlank() } ?: name
                        if (length >= 0 && !cursor.isNull(length))
                            size = cursor.getLong(length).takeIf { it >= 0 }
                    }
                }
                type = resolveType(name, resolver.getType(uri))
                    ?: return failed("类型不明或与文件名不符，请重新选择")
                val item = ShareAttachment(uri, name, type, size)
                when {
                    size == 0L -> failed("文件为空")
                    !item.usable -> failed("仅支持 ZIP、视频和图片")
                    (resolver.openInputStream(uri)?.use { it.read() } ?: -1) < 0 -> failed("文件为空或不可读")
                    else -> item
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: SecurityException) {
                failed("读取权限已失效，请重新选择")
            } catch (_: Exception) {
                failed("文件不可读，请检查位置或重新选择")
            }
        }
    }
}

private fun Uri.isContentFile() = scheme == ContentResolver.SCHEME_CONTENT && !authority.isNullOrBlank()
