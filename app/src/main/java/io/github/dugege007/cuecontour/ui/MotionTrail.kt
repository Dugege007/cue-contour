package io.github.dugege007.cuecontour.ui

import io.github.dugege007.cuecontour.core.*
import kotlin.math.floor
import kotlin.math.roundToLong

internal data class SmokePoint(
    val id: String, val segment: Long, val bornNs: Long, val center: TablePoint,
) {
    companion object { const val LIFE_NS = 360_000_000L }
}

/**
 * 受控片段的逐球采样器。只保存毫米锚点，不使用相机像素差、静态瞄准结果或预计球路。
 * 每个被接受的新帧必须给出全部仍可信的球，缺项立刻断流，显示重绘不经过此入口。
 */
internal class MotionTrail(private val key: ScanKey, private val table: TableSpec, actors: Set<String>) {
    private val ids = actors.toSet()
    private val spacing = table.ballDiameterMm * .35
    private val live = mutableListOf<SmokePoint>()
    private var stamp = -1L
    private val states = mutableMapOf<String, Track>()

    private class Track(val segment: Long, var point: MotionPoint, var phase: MotionPhase) {
        var carry = 0.0
        var lastDirection: Vec? = null
        var movingSince = 0L
        var stoppedAt: Long? = null
    }

    fun clear() {
        states.clear()
        live.clear()
    }

    fun omit(id: String) {
        states.remove(id)
        live.removeAll { it.id == id }
    }

    fun direction(id: String) = states[id]?.lastDirection
    fun since(id: String) = states[id]?.movingSince
    fun stoppedAt(id: String) = states[id]?.stoppedAt
    fun present(id: String) = id in states

    fun remaining(nowNs: Long): List<SmokePoint> {
        live.removeAll { nowNs - it.bornNs >= SmokePoint.LIFE_NS }
        return live.filter { nowNs >= it.bornNs }
    }

    /** 返回本帧真正发射的点，累计出生与受总预算约束的存活数分开计。 */
    fun sample(stampNs: Long, motions: List<BallMotion>): List<SmokePoint> {
        if (stampNs <= stamp) return emptyList()
        if (stamp >= 0 && stampNs - stamp > MAX_GAP_NS) clear()
        stamp = stampNs
        val born = mutableListOf<SmokePoint>()
        val groups = motions.groupBy { it.id }
        for (id in ids) {
            val motion = groups[id]?.singleOrNull()
            val point = motion?.points?.lastOrNull()
            if (motion == null || motion.source != key || motion.reason != null || motion.segment <= 0 ||
                motion.phase == MotionPhase.LOST || motion.phase == MotionPhase.WARMING ||
                point == null || point.stampNs != stampNs || point.errorMm < 0 || !point.errorMm.isFinite() ||
                !table.allowed(point.center)) {
                omit(id)
                continue
            }
            val old = states[id]
            if (old != null && (motion.segment != old.segment ||
                    motion.phase == MotionPhase.MOVING && motion.points.getOrNull(motion.points.lastIndex - 1) != old.point)) {
                omit(id)
            }
            val track = states.getOrPut(id) { Track(motion.segment, point, motion.phase) }
            val before = track.point
            when (motion.phase) {
                MotionPhase.STARTED -> {
                    track.carry = 0.0
                    track.movingSince = stampNs
                    track.stoppedAt = null
                    track.lastDirection = null
                }
                MotionPhase.MOVING -> {
                    // 新见的 MOVING 帧、候停后恢复、跳帧均从实测位置重新起算。
                    if (before.stampNs != stampNs && (track.phase == MotionPhase.STARTED ||
                            track.phase == MotionPhase.MOVING)) {
                        val displacement = point.center - before.center
                        val distance = displacement.length
                        if (distance > 0.0) {
                            track.lastDirection = displacement.unit
                            val traversed = track.carry + distance
                            val count = floor(traversed / spacing + 1e-10).toInt()
                            // 只取本段末端最多四个间隔，帧率骤降时不在一个显示帧补发长串。
                            for (i in maxOf(1, count - 3)..count) {
                                val t = ((spacing * i - track.carry) / distance).coerceIn(.0, 1.0)
                                val anchor = before.center + displacement * t
                                if (table.allowed(anchor)) {
                                    val birth = before.stampNs + ((stampNs - before.stampNs) * t).roundToLong()
                                    born += SmokePoint(id, track.segment, birth, anchor)
                                }
                            }
                            track.carry = (traversed - count * spacing).coerceAtLeast(.0)
                        }
                    } else {
                        track.movingSince = stampNs
                        track.stoppedAt = null
                        track.lastDirection = null
                        track.carry = .0
                    }
                }
                MotionPhase.STOPPING -> track.carry = .0
                MotionPhase.STOPPED -> {
                    if (track.phase != MotionPhase.STOPPED) track.stoppedAt = stampNs
                    track.carry = .0
                }
                else -> track.carry = .0
            }
            track.point = point
            track.phase = motion.phase
        }
        live.removeAll { stampNs - it.bornNs >= SmokePoint.LIFE_NS }
        born.sortBy { it.bornNs }
        for (puff in born) {
            if (live.count { it.id == puff.id } >= 8) live.removeAt(live.indexOfFirst { it.id == puff.id })
            live += puff
        }
        if (live.size > 32) live.subList(0, live.size - 32).clear()
        return born
    }

    private companion object { const val MAX_GAP_NS = 100_000_000L }
}
