package io.github.dugege007.cuecontour.core

import kotlin.math.*

enum class ViewDecision {
    ACCEPTED, REVERSED, REPEATED, STALE, UNRELIABLE, SYMMETRIC, CONFLICT, MOVED,
}

/** 补扫位置以第一张已接受视图的短边方向编号，避免手机转向后提示跟着翻转。 */
enum class TableZone { TOP_LEFT, TOP_RIGHT, MIDDLE_LEFT, MIDDLE_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT }

data class BallEvidence(val ball: Ball, val views: Int, val spreadMm: Double, val locked: Boolean)

data class FusionReport(
    val estimate: LayoutEstimate,
    val evidence: List<BallEvidence>,
    val acceptedViews: Int,
    val revisit: Set<TableZone>,
    val invalidated: Boolean,
    /** 每区通过清晰度和球径检查的不同方向数。与该区是否仍有可疑球分开。 */
    val zoneViews: Map<TableZone, Int>,
)

/** 只持有一个连续目标的一局观测，不持有图像。所有修改由同一个串行调用方执行。 */
class BallFusion(private val key: ScanKey, private val table: TableSpec) {
    private val diameter = table.ballDiameterMm
    private val tracks = mutableListOf<Track>()
    private val directions = mutableListOf<Double?>()
    private val previewEyes = mutableListOf<ModelPoint>()
    private val seen = IntArray(TableZone.entries.size)
    private var latest = -1L
    private var stopped = false
    private var nextId = 0

    private data class Sample(val at: TablePoint, val kind: BallKind, val weight: Double, val ray: BallRay?)

    private class Track(val id: String, first: Sample) {
        val samples = mutableListOf(first)
        var lock: Ball? = null
        var current = Ball(id, first.kind, first.at)
        var spread = .0

        fun update(next: Sample, diameter: Double) {
            samples += next
            val median = TablePoint(samples.map { it.at.xMm }.median(), samples.map { it.at.yMm }.median())
            // 先逐轴取中位数，再降低偏离整簇的观测权重。不同视角各最多贡献一个点。
            var total = .0
            var x = .0
            var y = .0
            val votes = DoubleArray(BallKind.entries.size)
            for (s in samples) {
                val delta = median.distanceTo(s.at) / diameter
                val w = s.weight / (1 + (delta / .31).pow(2))
                total += w
                x += w * s.at.xMm
                y += w * s.at.yMm
                votes[s.kind.ordinal] += w
            }
            val initial = TablePoint(x / total, y / total)
            val center = if (next.ray == null) initial else BallRay.fit(initial,samples.mapNotNull { it.ray },diameter)
            val best = votes.indices.filter { it != BallKind.UNKNOWN.ordinal }.maxBy { votes[it] }
            val classified = total - votes[BallKind.UNKNOWN.ordinal]
            val supported = samples.count { it.kind.ordinal == best } >= 2
            val kind = if (votes[best] > total * .55 || supported && votes[best] > classified * .75) {
                BallKind.entries[best]
            } else BallKind.UNKNOWN
            current = lock ?: Ball(id, kind, center)
            spread = samples.map { it.at.distanceTo(center) }.median()
        }
    }

    /** 仅锁已显示的本局 ID。之后的自动观测不得改动人工位置与类别。 */
    fun lock(ball: Ball) {
        check(!stopped)
        require(ball.center.xMm in .0..table.widthMm && ball.center.yMm in .0..table.heightMm)
        val track = tracks.single { it.id == ball.id }
        track.lock = ball
        track.current = ball
    }

    fun invalidate() {
        stopped = true
        tracks.clear()
        directions.clear()
        previewEyes.clear()
        seen.fill(0)
    }

    private fun reversed(hit: LocatedBall) = hit.copy(
        center = TablePoint(table.widthMm - hit.center.xMm, table.heightMm - hit.center.yMm),
    )

    private class View(
        val azimuth: Double?, val balls: List<LocatedBall>, val quality: Double,
        val visibleZones: Set<TableZone>, val oriented: Boolean, val radiusPx: (TablePoint) -> Double,
        val preview: PoseCamera? = null,
    )

    private fun sample(view: View, hit: LocatedBall, flip: Boolean): Sample {
        val original = if (flip) reversed(hit) else hit
        val pixels = view.radiusPx(original.center)
        val weight = (view.quality * hit.observation.confidence * (pixels / 12.0).coerceIn(.4, 1.5)).coerceAtLeast(.01)
        val ray = view.preview?.let { BallRay.measure(it,hit.center,diameter/2,weight) }
        return Sample(hit.center, hit.observation.kind, weight, ray)
    }

    /** 第一帧定义方向，后续角点可能从另一条短边起算。运动信号只在当前票和当前时序中有效。 */
    fun offer(view: ScanView, ballMoved: Boolean = false): ViewDecision {
        if (!accepts(view.key,view.table,view.info)) return ViewDecision.STALE
        if (!ballMoved && (view.camera.metricResidual > .15 || (view.pocketErrorMm ?: .0) > diameter * .6)) {
            return ViewDecision.UNRELIABLE
        }
        return merge(View(view.azimuth,view.balls,view.quality,view.visibleZones,false,
            view.camera::radiusPx),ballMoved)
    }

    /** 已独立定向时只按本帧原图内参求球心。球的排列不得重新决定桌轴。 */
    fun offerTracked(
        frame: TrackedFrame, nowNs: Long, info: FrameInfo, balls: List<BallObservation>,
        checked: Set<TableZone>, sharpness: Double, ballMoved: Boolean = false,
    ): ViewDecision {
        val camera = frame.camera
        if (!frame.valid(nowNs) || info != camera.info || !accepts(frame.key,frame.table,info)) return ViewDecision.STALE
        if (ballMoved) {
            invalidate()
            return ViewDecision.MOVED
        }
        if (balls.size !in 1..16 || sharpness !in .0..1.0) return ViewDecision.UNRELIABLE
        val radius = diameter/2
        val hits = balls.map { b ->
            if (!frame.owns(b.center)) return ViewDecision.UNRELIABLE
            val center = camera.ray(b.center).plane(radius) ?: return ViewDecision.UNRELIABLE
            if (center.xMm !in .0..table.widthMm || center.yMm !in .0..table.heightMm) return ViewDecision.UNRELIABLE
            LocatedBall(center,b)
        }
        val eye = camera.eye
        val dx = eye.x-table.widthMm/2
        val dy = eye.y-table.heightMm/2
        val direction = if (hypot(dx,dy) > .15*eye.z) atan2(dy,dx) else null
        val f = min(camera.optics.fxPx,camera.optics.fyPx)
        val zones = checked.filterTo(mutableSetOf()) { zone ->
            (0..24).all { i ->
                val x = table.widthMm * ((zone.ordinal%2)+(i%5+.5)/5) / 2
                val y = table.heightMm * ((zone.ordinal/2)+(i/5+.5)/5) / 3
                camera.project(ModelPoint(x,y,radius))?.let(frame::owns) == true
            }
        }
        return merge(View(direction,hits,sharpness,zones,true,{ point ->
            val depth = camera.cameraPoint(point.atHeight(radius)).z
            if (depth > radius) radius*f/depth else .0
        }),false)
    }

    /** 只用于临时预览。视角取光心看向同一桌心的空间方向，原地旋转和往返原位均不加票。 */
    internal fun hasBaseline(camera: PoseCamera): Boolean {
        if (stopped || previewEyes.size != directions.size || previewEyes.size >= 24) return false
        val center = ModelPoint(table.widthMm/2,table.heightMm/2,diameter/2)
        val ray = (camera.eye-center).unit
        return previewEyes.none { eye ->
            (eye-camera.eye).length < 150 || (eye-center).unit.dot(ray) > cos(PI/36)
        }
    }

    internal fun forgetPreview(ballId: String) {
        check(previewEyes.isNotEmpty() && previewEyes.size == directions.size)
        tracks.removeAll { it.id == ballId && it.lock == null }
    }

    /** 仍在本帧看到的单向候选可以用来检验移球，绝不作为多向结果写入草稿。 */
    internal fun previewEvidence(): List<BallEvidence> =
        tracks.sortedByDescending { it.samples.size }.take(16).map { BallEvidence(it.current,it.samples.size,it.spread,false) }

    /** 整个实例只供一次连续对齐使用，不生成 TrackedFrame 或有效区覆盖凭据。 */
    internal fun offerPreview(
        camera: PoseCamera, balls: List<LocatedBall>, quality: Double, recover: Boolean = false,
    ): ViewDecision {
        if (!accepts(key,table,camera.info)) return ViewDecision.STALE
        val unique = hasBaseline(camera)
        if (!unique && !recover) return ViewDecision.REPEATED
        if (quality !in .0..1.0 || balls.size !in 1..16) return ViewDecision.UNRELIABLE
        val f = min(camera.optics.fxPx,camera.optics.fyPx)
        val r = diameter/2
        if (balls.any { hit ->
                val p = hit.center
                p.xMm !in .0..table.widthMm || p.yMm !in .0..table.heightMm ||
                    !camera.info.includes(hit.observation.center) || camera.cameraPoint(p.atHeight(r)).z <= r
            }) return ViewDecision.UNRELIABLE
        val view = View(null,balls,quality,emptySet(),true,{ point ->
            r*f/camera.cameraPoint(point.atHeight(r)).z
        },camera)
        if (unique) return merge(view,false)
        // 单颗球被挪动后，原视角只允许发现新的空位。已累计的球不因此重复投票。
        if (previewEyes.isEmpty() || previewEyes.size != directions.size || tracks.isEmpty()) return ViewDecision.STALE
        for (hit in balls) {
            if (tracks.size >= 16) break
            if (tracks.none { it.current.center.distanceTo(hit.center) < diameter*.83 }) {
                tracks += Track("found-${nextId++}",sample(view,hit,false))
            }
        }
        return ViewDecision.REPEATED
    }

    private fun accepts(context: ScanKey, spec: TableSpec, info: FrameInfo): Boolean {
        if (stopped || context != key || !spec.sameGeometry(table) || info.timestampNs <= latest) return false
        latest = info.timestampNs
        return true
    }

    private fun merge(view: View, ballMoved: Boolean): ViewDecision {
        if (ballMoved) {
            invalidate()
            return ViewDecision.MOVED
        }
        if (view.quality < .15 || view.balls.isEmpty()) return ViewDecision.UNRELIABLE
        val original = view.balls
        var flip = false
        var offset = Vec(.0, .0)
        var matches = emptyList<BallAssociation.Match>()
        if (tracks.isNotEmpty()) {
            val refs = tracks.map { it.current }
            val forward = BallAssociation.align(refs, original, diameter)
            val reverse = if (view.oriented) null else BallAssociation.align(refs, original.map(::reversed), diameter)
            flip = reverse != null && reverse.score > forward.score
            val winner = if (flip) requireNotNull(reverse) else forward
            val count = min(refs.size,original.size)
            val required = max(if (view.oriented) min(3,count) else 3, ceil(.45 * count).toInt())
            if (winner.links.size < required) return ViewDecision.CONFLICT
            if (reverse != null && abs(forward.score - reverse.score) < max(.85, winner.score * .22)) {
                return ViewDecision.SYMMETRIC
            }
            if (winner.links.map { it.errorMm }.median() > diameter * .31) return ViewDecision.CONFLICT
            matches = winner.links
            offset = winner.offset
        }
        val direction = view.azimuth?.let { if (flip) it + PI else it }
        val active = if (flip) original.map(::reversed) else original
        // 其余球仍成簇时，已稳定的唯一母球或黑八明显换位，不能再跨杆合并。
        if (matches.size >= 3 && matches.map { it.errorMm }.median() < .2 * diameter &&
            uniqueBallMoved(active, offset)) {
            invalidate()
            return ViewDecision.MOVED
        }
        if (view.preview == null && directions.any { old ->
            old == null && direction == null || old != null && direction != null &&
                abs(atan2(sin(old - direction), cos(old - direction))) < PI / 15
        }) return ViewDecision.REPEATED
        val linked = BooleanArray(active.size)
        for (match in matches) {
            linked[match.row] = true
            tracks[match.column].update(sample(view, active[match.row], flip), diameter)
        }
        for ((i, hit) in active.withIndex()) {
            if (linked[i] || tracks.size >= (if (view.preview == null) 32 else 16)) continue
            if (tracks.any { it.current.center.distanceTo(hit.center) < .75 * diameter }) continue
            tracks += Track("found-${nextId++}", sample(view, hit, flip))
        }
        directions += direction
        view.preview?.let { previewEyes += it.eye }
        for (zone in TableZone.entries) {
            val source = if (flip) TableZone.entries[TableZone.entries.lastIndex - zone.ordinal] else zone
            if (source !in view.visibleZones) continue
            val point = TablePoint(table.widthMm * (.25 + .5 * (zone.ordinal % 2)),
                table.heightMm * ((zone.ordinal / 2) + .5) / 3.0)
            val local = if (flip) TablePoint(table.widthMm - point.xMm, table.heightMm - point.yMm) else point
            if (view.radiusPx(local) >= 6) seen[zone.ordinal]++
        }
        return if (flip) ViewDecision.REVERSED else ViewDecision.ACCEPTED
    }

    private fun uniqueBallMoved(active: List<LocatedBall>, offset: Vec): Boolean {
        for (kind in listOf(BallKind.CUE, BallKind.EIGHT)) {
            val old = tracks.singleOrNull { it.current.kind == kind } ?: continue
            if (old.samples.count { it.kind == kind } < 2) continue
            val fresh = active.singleOrNull { it.observation.kind == kind } ?: continue
            if (fresh.observation.confidence < .85) continue
            // 关联与移球判定必须共用同一个坐标系。整幅标定偏差不属于某一颗球的位移。
            if (active.any { (it.center + offset).distanceTo(old.current.center) < diameter * .7 }) continue
            val aligned = fresh.center + offset
            if (tracks.all { it.current.center.distanceTo(aligned) > diameter }) return true
        }
        return false
    }

    fun report(): FusionReport {
        val selected = tracks.filter { it.lock != null || directions.size == 1 || it.samples.size >= 2 }
            .sortedWith(compareByDescending<Track> { it.lock != null }.thenByDescending { it.samples.size }
                .thenByDescending { it.samples.sumOf { s -> s.weight } })
        val chosen = selected.take(16)
        val evidence = chosen.map { BallEvidence(it.current, it.samples.size, it.spread, it.lock != null) }
        val revisit = TableZone.entries.filterTo(mutableSetOf()) { seen[it.ordinal] < 2 }
        for (t in tracks) {
            if (t.lock != null || (t.samples.size > 1 && t.spread < diameter * .3 && t.current.kind != BallKind.UNKNOWN)) continue
            val p = t.current.center
            val row = (3 * p.yMm / table.heightMm).toInt().coerceIn(0, 2)
            revisit += TableZone.entries[row * 2 + if (p.xMm < table.widthMm / 2) 0 else 1]
        }
        val balls = evidence.map { it.ball }
        val coverage = seen.sumOf { min(2, it) } / (2.0 * seen.size)
        val score = if (chosen.isEmpty()) .0 else chosen.map {
            min(1.0, it.samples.sumOf { s -> s.weight } / 2) / (1 + it.spread / diameter)
        }.average()
        return FusionReport(
            LayoutEstimate(balls, coverage, score, stopped || directions.size < 3 || revisit.isNotEmpty() ||
                selected.size > 16 || table.issue(balls) != null),
            evidence, directions.size, revisit, stopped,
            TableZone.entries.associateWith { seen[it.ordinal] },
        )
    }
}
