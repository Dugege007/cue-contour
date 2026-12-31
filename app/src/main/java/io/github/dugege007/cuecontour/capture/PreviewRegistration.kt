package io.github.dugege007.cuecontour.capture

import io.github.dugege007.cuecontour.core.*

/**
 * 串行接收已核准的同帧测点与预览变换，不开相机，不接收录像缓冲。
 * 仅有定格四角、陀螺仪或桌边估计时不能进入这里。相机来源变化要重新申请会话。
 */
internal class PreviewRegistration(
    private val nearest: NearestTable,
    private val lifetimeNs: Long,
    tolerancePx: Double,
    private val recording: () -> Boolean = { ClipRecorder.phase != RecordingPhase.IDLE },
) {
    private val fitter = PoseFitter(tolerancePx)
    private var active: Lease? = null

    sealed interface Result {
        class Open(val lease: Lease) : Result
        data object RecordingConflict : Result
        data object NoTarget : Result
    }

    class Solved internal constructor(
        internal val source: Lease, internal val ticket: TableDecision.Selected, val fit: PoseFit,
    )

    inner class Lease internal constructor(
        val key: ScanKey, val table: TableSpec, internal val shared: Boolean, private val available: () -> Boolean,
    ) {
        private val tracker = SpatialTracker(key,table,nearest,lifetimeNs) {
            active === this && available() && (shared || !recording())
        }

        /** 计算在帧线程执行。不得持有 ImageProxy 或在求解完成后套用下一帧的裁剪。 */
        fun solve(
            ticket: TableDecision.Selected, k: CameraIntrinsics, samples: List<PoseAnchor>,
            checks: List<PoseAnchor>, nowNs: Long,
        ): Solved? {
            if (!accepts(ticket,nowNs) || k.info != ticket.mask.info) return null
            if ((samples + checks).any { !ticket.mask.contains(it.pixel) }) return null
            return fitter.fit(table,k,samples,checks)?.let { Solved(this,ticket,it) }
        }

        fun display(
            ticket: TableDecision.Selected, pose: Solved?, transform: PreviewTransform,
            nowNs: Long, oriented: Boolean, moved: Boolean = false, opening: RevisitResult? = null,
        ): TrackedFrame? {
            if (!accepts(ticket,nowNs)) return null
            if (pose != null && (pose.source !== this || pose.ticket !== ticket)) return null
            if (moved) {
                close()
                return null
            }
            if (opening != null && oriented) {
                return tracker.beginReturn(opening,ticket,pose?.fit,transform,nowNs,fitter)
            }
            return tracker.observe(key,ticket,pose?.fit,transform,nowNs,oriented)
        }

        fun current(nowNs: Long): TrackedFrame? {
            if (active !== this) return null
            if (!available() || !shared && recording()) {
                close()
                return null
            }
            return tracker.active(nowNs)
        }

        fun realign() { tracker.pause() }

        private fun accepts(ticket: TableDecision.Selected, nowNs: Long): Boolean {
            if (active !== this || key.targetEpoch != ticket.epoch) return false
            if (!available() || !shared && recording()) {
                close()
                return false
            }
            return nearest.accepts(ticket,nowNs)
        }

        fun close() {
            tracker.close()
            if (active === this) active = null
        }
    }

    fun begin(
        key: ScanKey, table: TableSpec, ticket: TableDecision.Selected, nowNs: Long,
        sharesRecordingCamera: Boolean, available: () -> Boolean = { true },
    ): Result {
        if (!available() || ticket.epoch != key.targetEpoch || !nearest.accepts(ticket,nowNs)) return Result.NoTarget
        if (!sharesRecordingCamera && recording()) return Result.RecordingConflict
        stop()
        return Result.Open(Lease(key,table,sharesRecordingCamera,available).also { active = it })
    }

    fun stop() { active?.close() }
}
