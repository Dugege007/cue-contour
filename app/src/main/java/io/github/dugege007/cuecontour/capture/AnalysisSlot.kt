package io.github.dugege007.cuecontour.capture

import java.io.Closeable
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 最多一帧分析在途。忙时不取图、不认领快门、不排旧帧。
 * 相机线程仍可送下一张原画给编码器。后台任务只持有已经复制的分析像素。
 */
internal class AnalysisSlot : Closeable {
    private val busy = AtomicBoolean()
    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var closed = false
    val available: Boolean get() = !closed && !busy.get()

    fun dispatch(background: Boolean, prepare: () -> Runnable?): Boolean {
        if (closed || !busy.compareAndSet(false,true)) return false
        var handedOff = false
        try {
            if (closed) return false
            val work = prepare() ?: return true
            if (background) {
                try {
                    worker.execute {
                        try { if (!closed) work.run() } finally { busy.set(false) }
                    }
                    handedOff = true
                } catch (_: RejectedExecutionException) {
                    return false
                }
            } else if (!closed) work.run()
            return true
        } finally {
            if (!handedOff) busy.set(false)
        }
    }

    override fun close() {
        closed = true
        worker.shutdown()
    }
}
