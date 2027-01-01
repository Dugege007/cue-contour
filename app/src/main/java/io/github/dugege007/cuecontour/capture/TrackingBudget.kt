package io.github.dugege007.cuecontour.capture

/** 只在找桌阶段降载。一次卡顿不切换，已经稳定显示过的球图保持原采样尺度。 */
internal class TrackingBudget {
    var edge = 800
        private set
    private var pressure = 0
    private var locked = false

    fun finished(elapsedNs: Long, showing: Boolean) {
        if (showing) locked = true
        if (locked || edge == 416) return
        val threshold = if (edge == 800) 180_000_000L else 225_000_000L
        pressure = if (elapsedNs >= threshold) pressure+1 else (pressure-2).coerceAtLeast(0)
        if (pressure >= 5) {
            edge = if (edge == 800) 640 else 416
            pressure = 0
        }
    }
}
