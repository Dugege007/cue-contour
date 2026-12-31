package io.github.dugege007.cuecontour.core

/** 每个已确认方案单独持有。窗口旋转不改变站位或重新起播。 */
class AimFade {
    private var lastFrame = -1L
    private var lastTick = -1L
    private var previous: Boolean? = null
    private var visible = false
    private var started = 0L
    private var from = .0

    fun reset() {
        lastFrame = -1L
        lastTick = -1L
        previous = null
        visible = false
        started = 0L
        from = .0
    }

    /** 只有新帧参与站位去抖。显示刷新可多次读取同一过渡。 */
    fun sample(stance: StanceSample?, nowNs: Long, reduced: Boolean = false): Double {
        if (stance == null || !stance.tracking || !stance.inView || stance.timestampNs > nowNs ||
            nowNs < lastTick || stance.timestampNs < lastFrame) {
            reset()
            return .0
        }
        lastTick = nowNs
        if (stance.timestampNs > lastFrame) {
            lastFrame = stance.timestampNs
            val want = stance.eligible
            if (previous == want && visible != want) {
                from = value(nowNs)
                visible = want
                started = nowNs
            }
            previous = want
        }
        if (reduced) from = if (visible) 1.0 else .0
        return value(nowNs)
    }

    private fun value(nowNs: Long): Double {
        val duration = if (visible) 240_000_000.0 else 260_000_000.0
        val goal = if (visible) 1.0 else .0
        val t = ((nowNs-started)/duration).coerceIn(.0,1.0)
        return from + (goal-from)*t*t*(3-2*t)
    }
}
