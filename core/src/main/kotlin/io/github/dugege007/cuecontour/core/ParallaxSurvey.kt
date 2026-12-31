package io.github.dugege007.cuecontour.core

import kotlin.math.*

/**
 * 独立运动量测。共用重力向上的局部坐标，原点任意，不能按每张桌单独定尺度。
 * camera.eye.z 是相对于局部原点的读数，不提供桌面的高度。坐标重定位须更换 scale。
 * bearingErrorRad 包含姿态与去畸变后视线方向的误差上界。
 */
data class SurveyMotion(
    val camera: PoseCamera, val scale: String, val positionErrorMm: Double, val bearingErrorRad: Double,
) {
    init {
        require(scale.isNotBlank())
        require(positionErrorMm.isFinite() && positionErrorMm >= 0 && bearingErrorRad in .0..PI)
    }
}

/**
 * 无深度的粗选。使用整幅台布轮廓和独立量测，不读桌型档案，不保留相机图像。
 * 单张裁切和缺边时没有足够约束，宁可暂停。由上游同步排除前景，不能从残差推断无遮挡。
 */
class ParallaxSurvey(private val selector: NearestTable) {
    private data class Interval(val low: Double, val high: Double) {
        fun intersect(minimum: Double, maximum: Double): Interval? {
            val a = max(low, minimum)
            val b = min(high, maximum)
            return if (a <= b && a.isFinite() && b.isFinite()) Interval(a, b) else null
        }
    }

    /** 单位下降高度在水平面上的位移，及位移误差上界。 */
    private data class Slope(val v: Vec, val error: Double)

    private data class Surface(val id: Long, val corners: List<Slope>, val height: Interval) {
        fun rotated(start: Int) = copy(corners = List(4) { corners[(it + start) % 4] })

        fun distance(level: Interval): DistanceBand {
            var nearest = Double.POSITIVE_INFINITY
            var inside = true
            for (i in corners.indices) {
                val a = corners[i].v
                val side = corners[(i + 1) % 4].v - a
                if (a.cross(side) < 0) inside = false
                val t = (-a.dot(side) / side.dot(side)).coerceIn(.0, 1.0)
                nearest = min(nearest, (a + side * t).length)
            }
            if (inside) nearest = .0
            val error = corners.maxOf { it.error }
            return DistanceBand(level.low * hypot(1.0, max(.0, nearest - error)),
                level.high * hypot(1.0, nearest + error))
        }
    }

    private data class Frame(val motion: SurveyMotion, val surfaces: List<Surface>)
    private val source = NearestTable.Source()
    private val frames = ArrayDeque<Frame>()
    private var track = 0L
    private var latest = -1L
    private var last: Pair<TableDecision.Selected, DistanceBand>? = null

    fun reset() {
        last = null
        frames.clear()
        selector.pause()
    }

    /** 诊断只随当前最近桌的票生效。 */
    fun distance(target: TableDecision.Selected, nowNs: Long): DistanceBand? =
        last?.takeIf { it.first === target && selector.accepts(target, nowNs) }?.second

    fun observe(photo: TablePhoto, motion: SurveyMotion?, clear: TableMask?, nowNs: Long): TableDecision {
        fun reject(reason: PauseReason): TableDecision.Paused {
            reset()
            return TableDecision.Paused(reason)
        }
        last = null
        val info = photo.info
        val stamp = info.timestampNs
        if (stamp <= latest || !selector.timely(info, nowNs)) return reject(PauseReason.STALE)
        latest = stamp
        if (motion == null) return reject(PauseReason.SCALE)
        if (clear == null || clear.isEmpty) return reject(PauseReason.OCCLUDED)
        if (info != motion.camera.info || info != clear.info) return reject(PauseReason.STALE)
        if (motion.bearingErrorRad > .01 || motion.positionErrorMm > 25) return reject(PauseReason.UNRELIABLE)
        val prior = frames.lastOrNull()?.motion
        if (prior == null || prior.scale != motion.scale || !selector.timely(prior.camera.info, stamp)) reset()
        while (frames.isNotEmpty() && (frames.size >= 24 ||
                stamp - frames.first().motion.camera.info.timestampNs > 900_000_000L)) frames.removeFirst()
        val patches = ClothAssist.regions(photo)
        if (patches.isEmpty()) return reject(PauseReason.MISSING)
        if (patches.size > 8 || patches.any { it.clipped }) return reject(PauseReason.UNRELIABLE)
        val previous = frames.lastOrNull()
        if (previous != null && previous.surfaces.size != patches.size) return reject(PauseReason.UNRELIABLE)
        val surfaces = patches.map { patch ->
            val raw = surface(patch, motion) ?: return reject(PauseReason.UNRELIABLE)
            if (previous == null) raw.copy(id = ++track)
            else associate(raw, motion, previous) ?: return reject(PauseReason.UNRELIABLE)
        }
        if (surfaces.distinctBy { it.id }.size != surfaces.size) return reject(PauseReason.UNRELIABLE)

        // 至少三个相互分离的光心。同一机位的重复图和纯转动都不能补足视差。
        val witnesses = mutableListOf<Frame>()
        for (old in frames) {
            fun apart(m: SurveyMotion): Boolean {
                val shift = old.motion.camera.eye - m.camera.eye
                return hypot(shift.x, shift.y) >= 120 + old.motion.positionErrorMm + m.positionErrorMm
            }
            if (apart(motion) && witnesses.all { apart(it.motion) }) witnesses += old
        }
        frames.addLast(Frame(motion, surfaces))
        if (witnesses.size < 2) {
            selector.pause()
            return TableDecision.Paused(PauseReason.STABILIZING)
        }
        val sights = surfaces.mapIndexed { index, current ->
            var level = current.height
            var measurable = false
            for (old in witnesses) {
                val past = old.surfaces.single { it.id == current.id }
                val pair = commonLevel(current, motion, past, old.motion) ?: return reject(PauseReason.UNRELIABLE)
                level = level.intersect(pair.low, pair.high) ?: return reject(PauseReason.UNRELIABLE)
                val resolved = current.corners.indices.count { i ->
                    val a = current.corners[i]
                    val b = past.corners[i]
                    (a.v - b.v).length > a.error + b.error
                }
                if (resolved >= 2) measurable = true
            }
            if (!measurable) return reject(PauseReason.UNRELIABLE)
            val mask = TableMask.polygon(info, patches[index].outline)
            // 粗分用降采样网格，网格中心不一定落在被取样的原始像素中心。
            // 保留完整凸包排除邻桌，自己的可用区域则向内留出一个网格的定位误差。
            val guard = ceil(max(info.widthPx, info.heightPx) / 384.0).toInt()
            val visible = mask.intersect(clear).retaining { x, y ->
                photo.visible(x, y) && mask.contains(x - guard, y - guard) && mask.contains(x + guard, y - guard) &&
                    mask.contains(x + guard, y + guard) && mask.contains(x - guard, y + guard)
            }
            TableSight(current.id, motion.scale, current.distance(level), true, mask, visible)
        }
        val decision = selector.observe(info, sights, nowNs, source)
        if (decision is TableDecision.Selected) {
            last = decision to requireNotNull(sights.single { it.track == decision.track }.distance)
        }
        return decision
    }

    /** 只接受有充分台布支持的完整矩形。尺寸范围只用于拒识和约束尺度。 */
    private fun surface(patch: ClothPatch, motion: SurveyMotion): Surface? {
        val points = ClothAssist.quad(patch.outline)
        if (points.size != 4) return null
        val camera = motion.camera
        val info = camera.info
        val area = points.indices.sumOf { i ->
            val a = points[i]
            val b = points[(i + 1) % 4]
            a.xPx * b.yPx - a.yPx * b.xPx
        } * .5
        if (area <= 0 || patch.support * info.widthPx * info.heightPx / area !in .78..1.15) return null
        val grid = max(1.0, max(info.widthPx, info.heightPx) / 384.0)
        val rayError = motion.bearingErrorRad + 1.5 * grid / min(camera.optics.fxPx, camera.optics.fyPx)
        val corners = points.map {
            val u = camera.ray(it).unit
            val down = -u.z
            if (down <= rayError + .15) return null
            val v = Vec(u.x / down, u.y / down)
            Slope(v, rayError * hypot(1.0, v.length) / (down - rayError))
        }
        val sides = List(4) { corners[(it + 1) % 4].v - corners[it].v }
        if (sides.any { it.length < .05 }) return null
        val short = if (sides[0].length < sides[1].length) 0 else 1
        var level = Interval(.0, Double.POSITIVE_INFINITY)
        var resolved = 0
        for (i in sides.indices) {
            val next = (i + 1) % 4
            val length = sides[i].length
            if (abs(sides[i].unit.dot(sides[next].unit)) > .12) return null
            val err = corners[i].error + corners[next].error
            // 远端短边常受透视压缩。它的宽区间仍须与其余三边相容，不可替代可靠近边。
            if (err >= length * .5) return null
            if (err < length * .25) resolved++
            val small = i % 2 == short
            val near = (if (small) 1110.0 else 2390.0) / (length + err)
            val far = (if (small) 1410.0 else 2690.0) / (length - err)
            level = level.intersect(near, far) ?: return null
        }
        return if (resolved >= 3) Surface(0, corners, level) else null
    }

    private fun associate(current: Surface, motion: SurveyMotion, previous: Frame): Surface? {
        var match: Surface? = null
        for (past in previous.surfaces) for (start in 0..3) {
            val aligned = current.rotated(start)
            if (commonLevel(aligned, motion, past, previous.motion) == null) continue
            if (match != null) return null
            match = aligned.copy(id = past.id)
        }
        return match
    }

    /** 同一角的两次反投影应重合。解四个误差圆对当前光心到台面高度的公共约束。 */
    private fun commonLevel(a: Surface, now: SurveyMotion, b: Surface, old: SurveyMotion): Interval? {
        val delta = old.camera.eye - now.camera.eye
        val shift = Vec(delta.x, delta.y)
        val drift = now.positionErrorMm + old.positionErrorMm
        var band = a.height.intersect(b.height.low - delta.z - drift, b.height.high - delta.z + drift) ?: return null
        for (i in a.corners.indices) {
            val p = a.corners[i]
            val q = b.corners[i]
            val direction = p.v - q.v
            val target = shift + q.v * delta.z
            val tolerance = p.error * band.high + q.error * (band.high + delta.z) +
                drift * (1 + q.v.length + q.error)
            if (direction.length < 1e-9) {
                if (target.length > tolerance) return null
                continue
            }
            val dot = direction.dot(direction)
            val level = target.dot(direction) / dot
            val perpendicular = (target - direction * level).length
            if (perpendicular > tolerance) return null
            val half = sqrt((tolerance - perpendicular) * (tolerance + perpendicular) / dot)
            band = band.intersect(level - half, level + half) ?: return null
        }
        return band
    }
}
