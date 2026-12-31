package io.github.dugege007.cuecontour.core

import kotlin.math.abs

enum class MotionPhase { WARMING, STILL, STARTED, MOVING, STOPPING, STOPPED, LOST }

enum class MotionFault { REGISTRATION, SOURCE, STALE, GAP, MISSING, IDENTITY, UNRELIABLE, OUTSIDE, JUMP }

/**
 * pixel 是本帧去畸变、显示变换之前的实测球心，不得使用静止局面的投影。
 * identity 是独立确认的同一实体标识。遮挡、关联或球心高度存疑时须标为不可靠。
 * errorMm 是本次定位与球心量测合并后的桌面误差上界。
 */
data class MotionReading(
    val frame: TrackedFrame, val id: String, val pixel: ImagePoint, val errorMm: Double,
    val identity: String, val reliable: Boolean = true,
)

data class MotionPoint(val stampNs: Long, val center: TablePoint, val errorMm: Double)

/** points 是同一段内最近 400 ms 的快照。只有 STARTED、MOVING 允许消费新的位移。 */
data class BallMotion(
    val id: String, val segment: Long, val phase: MotionPhase, val points: List<MotionPoint>,
    val reason: MotionFault? = null, val source: ScanKey? = null,
)

/**
 * 仅消费独立于瞄准的、已核验固定桌标记的配准帧。每次换局、换桌或重新定向需新建实例。
 * 参数只用于受控序列。逐球误差上界 1 mm，启动净位移须超过 2 mm，速度至少 12 mm/s，
 * 至少三点跨 60 ms。候停速度不超过 6 mm/s，须持续 150 ms。间隔大于 100 ms 即断开。
 */
class BallMotionTracker(private val key: ScanKey, private val table: TableSpec, ids: Set<String>) {
    private val roster = ids.toList()
    private val identities = mutableMapOf<String, String>()
    private val tracks = mutableMapOf<String, Track>()
    private var counter = 0L
    private var lastStamp = -1L

    init { require(roster.size in 1..16 && roster.none { it.isBlank() }) }

    private fun lose(id: String, fault: MotionFault) =
        BallMotion(id, tracks.remove(id)?.segment ?: 0L, MotionPhase.LOST, emptyList(), fault, key)

    /** 无配准时也要提交空帧以同步清空输出。每次返回全体名册，失效与停止分开。 */
    fun observe(frame: TrackedFrame?, readings: List<MotionReading>, nowNs: Long): List<BallMotion> {
        fun reject(fault: MotionFault) = roster.map { lose(it, fault) }
        if (frame == null) return reject(MotionFault.REGISTRATION)
        if (frame.key != key || !table.sameGeometry(frame.table)) {
            return reject(MotionFault.SOURCE)
        }
        val stamp = frame.stampNs
        if (stamp <= lastStamp || nowNs < stamp || !frame.valid(nowNs)) return reject(MotionFault.STALE)
        val previous = lastStamp
        lastStamp = stamp
        if (tracks.isNotEmpty() && (frame.predecessorNs != previous || stamp - previous > 100_000_000L)) {
            return reject(MotionFault.GAP)
        }

        val grouped = readings.groupBy { it.id }
        val uses = readings.groupingBy { it.identity }.eachCount()
        val points = mutableMapOf<String, MotionPoint>()
        val faults = mutableMapOf<String, MotionFault>()
        val r = table.ballDiameterMm / 2
        for (id in roster) {
            val candidates = grouped[id]
            val sample = candidates?.singleOrNull()
            val fault = when {
                candidates == null -> MotionFault.MISSING
                sample == null -> MotionFault.IDENTITY
                sample.frame !== frame -> MotionFault.SOURCE
                !sample.reliable || sample.errorMm !in 0.0..1.0 -> MotionFault.UNRELIABLE
                sample.identity.isBlank() || uses[sample.identity] != 1 ||
                    identities[id]?.let { it != sample.identity } == true ||
                    identities.any { it.key != id && it.value == sample.identity } -> MotionFault.IDENTITY
                !frame.owns(sample.pixel) || frame.preview.screen(sample.pixel) == null -> MotionFault.OUTSIDE
                else -> null
            }
            if (fault != null) {
                faults[id] = fault
                continue
            }
            checkNotNull(sample)
            val at = frame.camera.ray(sample.pixel).plane(r)
            if (at == null || at.xMm !in r..(table.widthMm - r) || at.yMm !in r..(table.heightMm - r)) {
                faults[id] = MotionFault.OUTSIDE
                continue
            }
            val last = tracks[id]?.latest
            // 4 m/s 加两端误差。单次跳点不能积累为起跑。
            if (last != null && last.center.distanceTo(at) >
                (stamp - last.stampNs) * 4e-6 + last.errorMm + sample.errorMm + 1e-7) {
                faults[id] = MotionFault.JUMP
                continue
            }
            points[id] = MotionPoint(stamp, at, sample.errorMm)
        }
        // 重叠超过误差或交换两种身份同样合理时，拒绝这一对。其他球仍可继续。
        for ((id, a) in points) for ((other, b) in points) {
            if (id >= other) continue
            val oldA = tracks[id]?.latest
            val oldB = tracks[other]?.latest
            val swapped = if (oldA == null || oldB == null) false else {
                val linked = a.center.distanceTo(oldA.center) + b.center.distanceTo(oldB.center)
                val crossed = a.center.distanceTo(oldB.center) + b.center.distanceTo(oldA.center)
                crossed <= linked + 2 * (a.errorMm + b.errorMm + oldA.errorMm + oldB.errorMm)
            }
            if (swapped || a.center.distanceTo(b.center) + a.errorMm + b.errorMm + 1e-7 < table.ballDiameterMm) {
                faults[id] = MotionFault.IDENTITY
                faults[other] = MotionFault.IDENTITY
            }
        }
        return roster.map { id ->
            val fault = faults[id]
            if (fault != null) lose(id, fault) else {
                identities[id] = grouped.getValue(id).single().identity
                tracks.getOrPut(id) { Track(++counter) }.push(id, points.getValue(id))
            }
        }
    }

    private inner class Track(val segment: Long) {
        private val history = ArrayDeque<MotionPoint>()
        val latest get() = history.last()
        private var warmed = false
        private var running = false
        private var slowing: Long? = null

        fun push(id: String, point: MotionPoint): BallMotion {
            history.addLast(point)
            while (point.stampNs - history.first().stampNs > 400_000_000L || history.size > 128) {
                history.removeFirst()
            }
            val phase = when {
                history.size < 3 || point.stampNs - history.first().stampNs < 60_000_000L ->
                    if (warmed) MotionPhase.STILL else MotionPhase.WARMING
                !running && starts(point) -> {
                    running = true
                    MotionPhase.STARTED
                }
                !running -> MotionPhase.STILL
                else -> advance(point)
            }
            if (phase != MotionPhase.WARMING) warmed = true
            val event = BallMotion(id, segment, phase, history.toList(), source = key)
            if (phase == MotionPhase.STOPPED) {
                // 旧的移动段不再参与下一次起跑判定。
                history.clear()
                history.addLast(point)
            }
            return event
        }

        private fun starts(end: MotionPoint): Boolean {
            for (i in history.size - 3 downTo 0) {
                val a = history[i]
                val dt = end.stampNs - a.stampNs
                if (dt < 60_000_000L) continue
                val delta = end.center - a.center
                val distance = delta.length
                if (distance <= 2.0 + 1e-7 || distance + 1e-7 < dt * 12e-9) continue
                // 只认持续前进。中间点也要给出超出静态误差的证据，单帧偏移不启动。
                val axis = delta.unit
                for (j in i + 1 until history.lastIndex) {
                    val mid = history[j]
                    val progress = (mid.center - a.center).dot(axis)
                    if (progress > maxOf(distance * .2, a.errorMm + mid.errorMm) &&
                        distance - progress > maxOf(distance * .2, mid.errorMm + end.errorMm)) return true
                }
            }
            return false
        }

        private fun advance(end: MotionPoint): MotionPhase {
            val ref = history.minBy { abs((end.stampNs - it.stampNs) - 200_000_000L) }
            val distance = end.center.distanceTo(ref.center)
            val limit = maxOf(ref.errorMm + end.errorMm, (end.stampNs - ref.stampNs) * 6e-9)
            if (distance > limit + 1e-7) {
                slowing = null
                return MotionPhase.MOVING
            }
            val since = slowing ?: end.stampNs.also { slowing = it }
            if (end.stampNs - since < 150_000_000L) return MotionPhase.STOPPING
            slowing = null
            running = false
            return MotionPhase.STOPPED
        }
    }
}
