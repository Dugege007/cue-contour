package io.github.dugege007.cuecontour.core

import kotlin.math.*

/**
 * 实时扫描的会话状态。整桌识别器仍独立工作，短时离开库边时才在当前画面寻找已见过的球。
 * 不把局部跟随变成整桌定位，也不拿球号作为关联线索。
 */
class ScanContinuity(
    private val table: TableSpec, private val keepRelations: Boolean = true,
    private val applyRelations: Boolean = true,
) {
    private val whole = LiveBallTracker(table)
    private val relations = BallRelationMap(table)
    private val search = LocalBallPose(table)
    private val landmarks = ReturnLandmarks(table)
    private val diameter = table.ballDiameterMm
    private var counter = 0L
    private var stamp = -1L
    private var optics: CameraIntrinsics? = null
    private var tone = -1
    private var anchorViews = 0
    private var anchorSegment: Any? = null
    private var locked = 0
    private var away = false
    private var records = emptyList<Track>()

    private class Track(
        val key: Long, val anchor: LiveBall, val anchorNs: Long, val signature: SurfaceKey,
        val clearance: RailClearance?, val recovered: Boolean = false,
    ) {
        var p = anchor.image
        var radius = anchor.radiusPx
        var previous = signature
        var speed = Vec(.0,.0)
        var scale = 1.0
        var quality = 1.0
        var clean = 0
        fun mark(time: Long) = BallTrack(key,quality,time,anchorNs,clearance,recovered)
    }

    private fun clear(blind: FrameInfo? = null) {
        if (blind == null) landmarks.reset() else landmarks.blind(blind)
        records = emptyList()
        search.reset(null)
        optics = null
        tone = -1
        locked = 0
        away = false
        anchorSegment = null
        relations.retain(landmarks.keys())
        anchorViews = 0
    }

    @JvmOverloads
    fun update(
        photo: TablePhoto, result: AlignmentResult, motion: CameraMotion? = null, degrees: Int = 0,
        launch: ((() -> Unit) -> Unit) = { it() },
    ): LiveBallFrame? {
        val raw = whole.update(photo,result.alignment,launch)
        return combine(photo,result,raw,motion,degrees)
    }

    internal fun combine(
        photo: TablePhoto, result: AlignmentResult, raw: LiveBallFrame?,
        motion: CameraMotion? = null, degrees: Int = 0,
    ): LiveBallFrame? {
        val info = photo.info
        val now = info.timestampNs
        val previous = stamp
        val dt = now-previous
        val lock = result.alignment
        if (now <= previous || lock != null && (lock.camera.info != info || !lock.table.sameGeometry(table)) ||
            raw != null && raw.info != info) {
            clear()
            return null
        }
        stamp = now
        landmarks.expire(info)
        val old = optics
        val sensors = motion?.read(previous,now,degrees)
        if (raw?.moved == true || sensors?.fast == true || result.state == AlignmentState.TOO_FAST ||
            result.state == AlignmentState.MULTIPLE || result.state == AlignmentState.INCONSISTENT) {
            clear()
            return raw?.takeIf { raw.moved }
        }
        if (dt !in 1..250_000_000L || old != null && (old.info.widthPx != info.widthPx ||
                old.info.heightPx != info.heightPx || lock != null &&
                abs(old.fxPx/lock.camera.optics.fxPx-1) > .08) ||
            lock != null && tone >= 0 && abs(lock.tone-tone) > 4) clear()
        // 三边解仍存在也可能沿纵深偏移。出现整组突降时先在本帧独立复核球缘。
        val collapse = lock != null && raw != null && locked >= 2 && records.size >= 4 &&
            2*raw.visible.size < records.size
        if (!collapse && lock != null && raw != null && raw.visible.isNotEmpty()) {
            return anchored(photo,lock,raw)
        }
        // 若同段明确看见空台，不用上一帧的球覆盖。重新对齐的首帧须等整桌重检返回。
        if (!collapse && lock != null && lock.segment === anchorSegment && !away && raw != null) {
            clear()
            return raw
        }
        val lens = optics
        if (records.isEmpty() || lens == null || locked < 2) {
            clear(info)
            return raw
        }
        val cloth = Grid(photo,128).felt(null)
        if (cloth == null || abs(cloth.tone-tone) > 4) {
            clear(info)
            return raw
        }
        val k = lens.copy(info=info)
        val guessed = records.map { predict(it,k,sensors?.turn,dt) }
        val found = BallOutline.candidates(photo,k,cloth) { p,r ->
            guessed.any { p.span(it.point) < it.limit+r && r/it.radius in .52..1.74 }
        }
        search.prepare(k,sensors?.turn)
        val direct = assign(guessed,found)
        val known = direct.map { it.observation() }
        val pose = search.advance(known)
        val pairs = if (pose == null) direct else
            support(photo,cloth,pose,guessed,direct)
        if (collapse && raw.visible.isNotEmpty() && pairs.size <= raw.visible.size)
            return anchored(photo,lock,raw)
        if (pairs.isEmpty()) {
            clear(info)
            return raw
        }
        val dropped = records.size-pairs.size
        val matches = mutableListOf<BallRelationMap.Observation>()
        val next = mutableListOf<Track>()
        val dots = mutableListOf<LiveBall>()
        for (pair in pairs) {
            val record = pair.guess.record
            val hit = pair.hit
            val shift = hit.point.span(pair.guess.point)
            val r = hit.radius
            val speed = Vec(hit.point.xPx-pair.guess.rotated.xPx,hit.point.yPx-pair.guess.rotated.yPx)
            // 大位移跟到当前实测球缘。小位移只消除亚像素闪动，不平滑到旧相机画面上。
            val epsilon = min(.35,r*.025)
            val d = hit.point.span(record.p)
            val gain = if (d <= epsilon) .24 else (1-.65*epsilon/d).coerceIn(.0,1.0)
            record.p = ImagePoint(record.p.xPx+gain*(hit.point.xPx-record.p.xPx),
                record.p.yPx+gain*(hit.point.yPx-record.p.yPx))
            record.speed = speed*(1e8/dt)
            record.scale = (r/record.radius).coerceIn(.91,1.12)
            record.previous = hit.key
            record.radius = r
            record.quality = hit.quality
            record.clean = if (shift < .76*r+3 && hit.quality > .52 && speed.length < r*1.7) record.clean+1 else 0
            next += record
            if (record.clean >= 2 && keepRelations) matches += BallRelationMap.Observation(
                record.key,hit,record.anchor.evidence.ball.center,record.anchor.radiusPx)
            val direction = pose?.let {
                (it.eye-record.anchor.evidence.ball.center.atHeight(diameter*.5)).unit
            }
            dots += LiveBall(record.p,r,record.anchor.evidence,record.mark(now).copy(direction=direction))
        }
        records = next
        away = true
        optics = k
        val keys = records.map { it.key }.toSet()
        landmarks.local(now,keys)
        relations.retain(keys+landmarks.keys())
        val accepted = relations.record(k,sensors?.up,matches) { a,b -> search.independent(known,a,b) }
        val reason = when {
            dots.size == 1 -> "SINGLE_EDGE"
            accepted > 0 -> "RELATIVE_SAMPLE"
            else -> "EDGE_ONLY"
        }
        return LiveBallFrame(info,dots,anchorViews,false,false,table,continuity=FrameContinuity(
            true,sensors?.turn != null,relations.version,dropped,
            relations.evidence().filter { it.first in keys && it.second in keys },0,reason))
    }

    private fun anchored(photo: TablePhoto, lock: TableAlignment, raw: LiveBallFrame): LiveBallFrame {
        val time = photo.info.timestampNs
        val k = lock.camera.optics
        val returning = away || anchorSegment !== lock.segment
        val old = records
        val current = raw.visible.map { it to SurfaceKey.read(photo,it.image,it.radiusPx) }
        fun compatible(record: Track, ball: LiveBall, color: SurfaceKey?): Boolean {
            if (color == null || record.signature.difference(color) > .52) return false
            if (record.anchor.evidence.ball.center.distanceTo(ball.evidence.ball.center) > diameter*.40) return false
            if (returning && (record.p.span(ball.image) > 3.1*ball.radiusPx+6 ||
                    ball.radiusPx/record.radius !in .64..1.52)) return false
            return returning || record.anchor.evidence.ball.id == ball.evidence.ball.id
        }
        val links = current.map { (ball,color) -> old.singleOrNull { compatible(it,ball,color) } }
        // 换段后只有独立定位、至少两个物理球同时一致、且前后向唯一，才沿用旧身份与相对关系。
        val unique = links.filterNotNull().groupingBy { it.key }.eachCount()
        val recover = returning && lock.edges >= 3 && unique.count { it.value == 1 } >= 2
        val tracked = mutableListOf<Track>()
        val marks = mutableListOf<LiveBall>()
        for ((i,item) in current.withIndex()) {
            val (dot,color) = item
            if (color == null) {
                marks += dot
                continue
            }
            val prior = links[i]?.takeIf { unique[it.key] == 1 && (!returning || recover) }
            val evidence = dot.evidence
            val track = Track(prior?.key ?: ++counter,dot,time,color,
                relations.clearance(evidence,time,dot.radiusPx),prior != null && recover)
            if (prior != null && !returning) {
                val shift = Vec(dot.image.xPx-prior.p.xPx,dot.image.yPx-prior.p.yPx)
                val delta = time-prior.anchorNs
                if (delta > 0 && shift.length < dot.radiusPx*2.5) track.speed = shift*(1e8/delta)
                track.scale = (dot.radiusPx/prior.radius).coerceIn(.91,1.12)
            }
            tracked += track
            val direction = (lock.camera.eye-evidence.ball.center.atHeight(diameter*.5)).unit
            marks += LiveBall(dot.image,dot.radiusPx,evidence,track.mark(time).copy(direction=direction))
        }
        fun snapshots() = tracked.map {
            ReturnLandmarks.Item(it.key,it.anchor.evidence.ball.center,it.signature)
        }
        val restored = landmarks.resolve(lock,snapshots())
        if (restored.isNotEmpty()) {
            for (i in tracked.indices) {
                val next = tracked[i]
                val previous = restored[next.key] ?: continue
                val replacement = Track(previous,next.anchor,time,next.signature,next.clearance,true)
                val j = marks.indexOfFirst { it.track?.key == next.key }
                val dot = marks[j]
                marks[j] = LiveBall(dot.image,dot.radiusPx,dot.evidence,replacement.mark(time).copy(direction=dot.track?.direction))
                tracked[i] = replacement
            }
        }
        records = tracked
        anchorSegment = lock.segment
        search.reset(lock.camera)
        anchorViews = raw.views
        locked = if (returning && !recover) 1 else min(3,locked+1)
        tone = lock.tone
        optics = k
        away = false
        if (locked >= 2) landmarks.retain(lock,snapshots())
        val active = tracked.map { it.key }.toSet()
        relations.retain(active+landmarks.keys())
        val constraints = relations.evidence().filter { it.first in active && it.second in active }
        val anchors = tracked.associate { it.key to it.anchor.evidence.ball.center }
        val changes = if (keepRelations && applyRelations && lock.edges == 4) relations.correct(anchors,constraints) else emptyMap()
        var applied = 0
        val output = marks.map { dot ->
            val key = dot.track?.key
            val p = changes[key] ?: return@map dot
            val shifted = lock.camera.project(p.atHeight(diameter*.5)) ?: return@map dot
            val base = dot.evidence.ball.center
            val before = lock.camera.project(base.atHeight(diameter*.5)) ?: return@map dot
            if (shifted.span(dot.image) > dot.radiusPx*.48 || shifted.span(dot.image) > before.span(dot.image)+.85)
                return@map dot
            val corrected = dot.evidence.copy(ball=dot.evidence.ball.copy(center=p))
            val d = shifted.span(dot.image)
            val mix = .45/(1+d*d*.65)
            val at = ImagePoint(dot.image.xPx*(1-mix)+shifted.xPx*mix,dot.image.yPx*(1-mix)+shifted.yPx*mix)
            applied++
            LiveBall(at,dot.radiusPx,corrected,dot.track)
        }
        // 组内一端没通过复核时整版撤回，不让半次修正平移组心。
        val accepted = applied == changes.size
        return LiveBallFrame(raw.info,if (accepted) output else marks,raw.views,raw.sampled,raw.moved,table,
            raw.rackHints,FrameContinuity(false,lock.gyro,relations.version,old.count { unique[it.key] != 1 },
                constraints,if (accepted) applied else 0,when {
                    restored.isNotEmpty() -> "RELOCALIZED"
                    recover -> "REANCHORED"
                    else -> "MEASURED"
                }))
    }

    private class Guess(
        val record: Track, val point: ImagePoint, val rotated: ImagePoint, val radius: Double, val limit: Double,
    )

    private fun predict(record: Track, k: CameraIntrinsics, turn: Vec3?, dt: Long): Guess {
        var p = record.p
        if (turn != null && turn.length > 1e-8) {
            val uv = k.normalized(p)
            val ray = Vec3(uv.x,uv.y,1.0)
            val axis = turn.unit*(-1.0)
            val v = ray+axis.cross(ray)*sin(turn.length)+axis.cross(axis.cross(ray))*(1-cos(turn.length))
            if (v.z > .35) p = ImagePoint(k.cxPx+k.fxPx*v.x/v.z,k.cyPx+k.fyPx*v.y/v.z)
        }
        val speed = record.speed*min(1.5,dt*1e-8)*.82
        val r = record.radius*record.scale
        val point = ImagePoint(p.xPx+speed.x,p.yPx+speed.y)
        val range = min(.105*max(k.info.widthPx,k.info.heightPx),r*2.05+5+.38*speed.length)
        return Guess(record,point,p,r,range)
    }

    private class Link(val guess: Guess, val hit: BallOutline, val cost: Double)

    private fun Link.observation() = BallRelationMap.Observation(
        guess.record.key,hit,guess.record.anchor.evidence.ball.center,guess.record.anchor.radiusPx)

    /** 由其他球预测漏检者的窗口。只有当前图像里独立出现且归属唯一的球缘才能补回。 */
    private fun support(
        photo: TablePhoto, cloth: Cloth, pose: PoseCamera, predicted: List<Guess>, direct: List<Link>,
    ): List<Link> {
        val extra = mutableListOf<Link>()
        for (g in predicted) {
            if (direct.any { it.guess === g }) continue
            val world = g.record.anchor.evidence.ball.center.atHeight(diameter*.5)
            val p = pose.project(world) ?: continue
            val r = pose.optics.fxPx*diameter*.5/pose.cameraPoint(world).z
            if (p.span(g.point) > max(g.limit*1.5,4*r) || r/g.radius !in .72..1.38) continue
            val hit = BallOutline.at(photo,pose.optics,cloth,p,r) ?: continue
            if (hit.quality < .45 || hit.point.span(p) > .38*r || hit.radius/r !in .78..1.24 ||
                hit.key.difference(g.record.previous) > .35 || hit.key.difference(g.record.signature) > .48 ||
                direct.any { it.hit.point.span(hit.point) < .82*(hit.radius+it.hit.radius) }) continue
            extra += Link(g,hit,.0)
        }
        return direct + extra.filter { a ->
            extra.none { b -> a !== b && a.hit.point.span(b.hit.point) < .85*(a.hit.radius+b.hit.radius) }
        }
    }

    /** 可空双向匹配。相似的两种解释过于接近时两者都撤下，不能借号码消歧。 */
    private fun assign(predicted: List<Guess>, found: List<BallOutline>): List<Link> {
        val candidates = mutableListOf<Link>()
        for (g in predicted) for (h in found) {
            val shift = g.point.span(h.point)
            val ratio = h.radius/g.radius
            val appearance = g.record.previous.difference(h.key)
            val first = g.record.signature.difference(h.key)
            if (shift > g.limit || ratio !in .71..1.36 || appearance > .36 || first > .56) continue
            val cost = .63*shift/g.limit+1.05*abs(ln(ratio))+appearance+.34*first+.13*(1-h.quality)
            if (cost < .88) candidates += Link(g,h,cost)
        }
        val best = candidates.filter { a ->
            candidates.none { b -> a !== b && (a.hit === b.hit || a.guess === b.guess) && b.cost < a.cost+.135 }
        }
        if (best.size < 3) return best
        val dx = best.map { it.hit.point.xPx-it.guess.point.xPx }.median()
        val dy = best.map { it.hit.point.yPx-it.guess.point.yPx }.median()
        return best.filter {
            val diff = hypot(it.hit.point.xPx-it.guess.point.xPx-dx,it.hit.point.yPx-it.guess.point.yPx-dy)
            diff <= max(6.0,it.hit.radius*1.07)+hypot(dx,dy)*.7
        }
    }
}
