package io.github.dugege007.cuecontour.capture

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import io.github.dugege007.cuecontour.core.StripeCalibration
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** 只存校验后的参数。临时写入与原值同目录，提交前发生异常时继续使用上一版。 */
internal class StripeStore(private val file: File) {
    private val selected = MutableStateFlow<StripeCalibration?>(try {
        if (file.isFile) file.inputStream().use { read(it) } else null
    } catch (_: Exception) { null })
    val selection = selected.asStateFlow()
    val custom get() = selected.value

    val current: StripeCalibration get() = custom ?: bundled

    @Synchronized fun save(next: StripeCalibration?) {
        val data = if (next == null) "bundled\n" else "cuecontour-stripe-v1 ${next.whitePercent}\n"
        val staging = File(file.parentFile, file.name + ".pending")
        staging.outputStream().use {
            it.write(data.toByteArray(Charsets.US_ASCII))
            it.fd.sync()
        }
        Files.move(staging.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        selected.value = next
    }

    companion object {
        @Volatile private var process: StripeStore? = null
        val bundled get() = FrozenFrame.calibration ?: StripeCalibration.DEFAULT
        val active get() = process?.current ?: bundled

        @Synchronized fun open(context: Context): StripeStore =
            process ?: StripeStore(File(context.noBackupFilesDir, "stripe-v1.txt")).also { process = it }

        /** 不信任提供方的文件大小或 available()。第 33 字节即拒绝。 */
        fun read(input: InputStream): StripeCalibration? {
            val bytes = ByteArray(32)
            var size = 0
            while (true) {
                val next = input.read()
                if (next == -1) return StripeCalibration.parse(String(bytes, 0, size, Charsets.US_ASCII))
                if (size == bytes.size) return null
                bytes[size++] = next.toByte()
            }
        }
    }
}
