package io.github.dugege007.cuecontour.core

import kotlin.math.*

/**
 * 短时整组离开视野后的只读参照。它不能提供任何图元。两次新定位均验证到空间分散、
 * 色面不同的对应组，才允许同一段扫描中迁回逐球证据。半圈对称的两个桌轴都要检验。
 */
internal class ReturnLandmarks(private val table: TableSpec) {
    data class Item(val key: Long, val at: TablePoint, val color: SurfaceKey)
    private var saved = emptyList<Item>()
    private var support = 0L
    private var edges = 0
    private var tone = -1
    private var optics: CameraIntrinsics? = null
    private var proposal: Map<Long,Long> = emptyMap()
    private var additional: Map<Long,Long> = emptyMap()
    private var proposalNs = 0L
    private var segment: Any? = null
    private var flip = false
    var waiting = false
        private set

    fun keys() = saved.map { it.key }.toSet()

    fun reset() {
        saved = emptyList()
        edges = 0
        proposal = emptyMap()
        additional = emptyMap()
        optics = null
        waiting = false
        segment = null
    }

    fun retain(lock: TableAlignment, rows: List<Item>) {
        if (waiting || rows.size < 6 || lock.edges < 3) return
        // 更近的三边解可能整体偏移。身份仍有足够交集时保留最近的完整台面参照。
        if (edges == 4 && lock.edges == 3 && saved.count { a -> rows.any { it.key == a.key } } >= 5) {
            support = lock.camera.info.timestampNs
            return
        }
        edges = lock.edges
        saved = rows.toList()
        tone = lock.tone
        optics = lock.camera.optics
        support = lock.camera.info.timestampNs
    }

    fun local(time: Long, visible: Set<Long>) {
        // 只有真正画到的球能延长可追溯时间。两颗不同位置的球可证明仍在连续取景，
        // 休眠搜索窗与单球均不能续期，重定位仍需五颗分散的球通过两次核对。
        if (waiting) return
        val observed = saved.filter { it.key in visible }
        if (observed.size >= 2 && observed.any { it.at.distanceTo(observed.first().at) > table.ballDiameterMm*2 })
            support = time
    }

    fun blind(info: FrameInfo) {
        if (saved.isNotEmpty()) waiting = true
        proposal = emptyMap()
        additional = emptyMap()
        expire(info)
    }

    fun expire(info: FrameInfo) {
        val before = optics?.info ?: return
        if (info.widthPx != before.widthPx || info.heightPx != before.heightPx ||
            info.timestampNs-support !in 0..4_000_000_000L) reset()
    }

    fun resolve(lock: TableAlignment, current: List<Item>): Map<Long,Long> {
        if (!waiting) return emptyMap()
        val before = optics ?: return emptyMap()
        val now = lock.camera.info.timestampNs
        if (now-support !in 1..4_000_000_000L || abs(lock.tone-tone) > 3 ||
            abs(lock.camera.optics.fxPx/before.fxPx-1) > .055 || lock.edges < 3) {
            reset()
            return emptyMap()
        }
        val d = table.ballDiameterMm
        fun match(reverse: Boolean, verifyColor: Boolean = false): Map<Long,Long> {
            val all = mutableListOf<Pair<Long,Long>>()
            for (a in saved) {
                val p = if (reverse) TablePoint(table.widthMm-a.at.xMm,table.heightMm-a.at.yMm) else a.at
                val b = current.singleOrNull { p.distanceTo(it.at) < d*.44 } ?: continue
                val delta = a.color.difference(b.color)
                if (delta > .46) {
                    // 仅在整组已凭原条件通过后复查。色斑足够、位置更紧、两次均一致才允许接回。
                    if (!verifyColor || delta > .68 || p.distanceTo(b.at) > d*.21 ||
                        max(a.color.shadow,b.color.shadow) > .40) continue
                    val from = a.color.chroma ?: continue
                    val to = b.color.chroma ?: continue
                    if (from.dot(to) < .98) continue
                }
                all += b.key to a.key
            }
            return all.filter { pair -> all.count { it.first == pair.first } == 1 }.toMap()
        }
        val direct = match(false)
        val inverted = match(true)
        val reverse = inverted.size > direct.size
        val winner = if (reverse) inverted else direct
        val reference = saved.filter { it.key in winner.values }
        fun spread(): Boolean {
            val a = reference.first()
            val b = reference.maxBy { it.at.distanceTo(a.at) }
            val axis = b.at-a.at
            return axis.length > d*6 && reference.maxOf { abs(axis.cross(it.at-a.at)) } > d*d*13 &&
                reference.maxOf { a.color.difference(it.color) } > .38
        }
        if (winner.size < 5 || winner.size < .60*min(saved.size,current.size) ||
            abs(direct.size-inverted.size) < 3 || !spread()) {
            proposal = emptyMap()
            additional = emptyMap()
            return emptyMap()
        }
        val extended = match(reverse,verifyColor=true)
        val stable = if (lock.segment === segment && flip == reverse &&
            now-proposalNs in 35_000_000L..250_000_000L)
            winner.filter { (k,v) -> proposal[k] == v } else emptyMap()
        if (stable.size >= 5) {
            val agreed = extended.filter { (k,v) -> additional[k] == v }
            reset()
            return stable + agreed
        }
        if (proposal.isEmpty() || segment !== lock.segment || flip != reverse || now-proposalNs > 250_000_000L) {
            proposal = winner
            additional = extended
            proposalNs = now
            segment = lock.segment
            flip = reverse
        }
        return emptyMap()
    }
}
