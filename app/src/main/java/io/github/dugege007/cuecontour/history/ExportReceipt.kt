package io.github.dugege007.cuecontour.history

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

internal class ExportReadbackFailed(cause: Exception? = null) : IOException("导出文件未通过读回校验",cause)
internal class ExportSpaceLow : IOException("空间不足，请减少所选片段或换一个位置")

/** 对最终 ZIP 或 MP4 的完整字节计算摘要，包括封装结尾。关闭输出后，从所选目标独立重读。 */
internal class ExportReceipt {
    private val sent = MessageDigest.getInstance("SHA-256")
    var bytes = 0L
        private set
    private var opened = false
    private var sealed = false

    fun stream(out: OutputStream, step: (Long) -> Unit): OutputStream {
        check(!opened)
        opened = true
        return object : OutputStream() {
            private val one = ByteArray(1)
            override fun write(value: Int) {
                one[0] = value.toByte()
                write(one,0,1)
            }
            override fun write(buffer: ByteArray, offset: Int, length: Int) {
                check(!sealed)
                out.write(buffer,offset,length)
                sent.update(buffer,offset,length)
                bytes += length
                step(bytes)
            }
            override fun flush() = out.flush()
            override fun close() {
                if (!sealed) {
                    out.close()
                    sealed = true
                }
            }
        }
    }

    fun verify(input: InputStream, step: (Float) -> Unit) {
        if (!sealed || bytes <= 0L) throw ExportReadbackFailed()
        val received = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(128*1024)
        var count = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            if (n == 0 || n > bytes-count) throw ExportReadbackFailed()
            received.update(buffer,0,n)
            count += n
            step(count.toFloat()/bytes)
        }
        if (count != bytes || !sent.digest().contentEquals(received.digest())) throw ExportReadbackFailed()
    }
}
