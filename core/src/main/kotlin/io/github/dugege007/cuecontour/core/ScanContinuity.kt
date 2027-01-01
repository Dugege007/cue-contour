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
    private var interrupted = false
    private var records = emptyList<Track>()
    // 仅用于同一整桌段内短暂漏检后的身份核对。遮挡期间不进入绘制、运动预测或球号采样。
    private var covered = emptyList<Track>()
    private var partialAt = -1L
    // 只保留先前实见的数量，提示复检。不会按数量恢复坐标或编号。
    private var recentCount = 0
    private var countAt = -1L

    private class Track(
        val key: Long, val anchor: LiveBall, val anchorNs: Long, val signature: SurfaceKey,
        val clearance: RailClearance?, val recovered: Boolean = false,
    ) {
        var p = anchor.image
        var radius = anchor.radiusPx
        var previous = signature
        var stencil: BallStencil? = null
        var measuredNs = anchorNs
        var seenNs = anchorNs
        var missed = false
        var speed = Vec(.0,.0)
        var scale = 1.0
        var quality = 1.0
        var clean = 0
        fun mark(time: Long) = BallTrack(key,quality,time,anchorNs,clearance,recovered)
    }

    private fun clear(blind: FrameInfo? = null) {
        if (blind == null) landmarks.reset() else landmarks.blind(blind)
        records = emptyList()
        covered = emptyList()
        partialAt = -1L
        search.reset(null)
        optics = null
        tone = -1
        locked = 0
        away = false
        interrupted = false
        anchorSegment = null
        relations.retain(landmarks.keys())
        anchorViews = 0
    }

    /** 已经连续看见一组球时，先用上一批实测位置检查三边解是否整体跳错。 */
    private fun supported(photo: TablePhoto, lock: TableAlignment): Boolean {
        val dt = photo.info.timestampNs-stamp
        if (lock.edges >= 4 || locked < 2 || dt !in 1..250_000_000L || records.size < 4 ||
            anchorSegment !== lock.segment || abs(tone-lock.tone) > 4) return true
        var tested = 0
        var consistent = 0
        for (track in records) {
            if (track.missed) continue
            val ball = track.anchor.evidence.ball
            val center = ball.center.atHeight(diameter*.5)
            val p = lock.camera.project(center) ?: continue
            if (!photo.info.includes(p)) continue
            val r = lock.camera.optics.fxPx*diameter*.5/lock.camera.cameraPoint(center).z
            if (r !in 4.0..110.0) continue
            tested++
            val key = SurfaceKey.read(photo,p,r) ?: continue
            if (track.previous.difference(key) <= .38 && track.signature.difference(key) <= .55) consistent++
        }
        return tested < 4 || consistent*3 >= tested*2
    }

    var alignmentAccepted = true
        private set

    @JvmOverloads
    fun update(
        photo: TablePhoto, result: AlignmentResult, motion: CameraMotion? = null, degrees: Int = 0,
        launch: ((() -> Unit) -> Unit) = { it() },
    ): LiveBallFrame? {
        alignmentAccepted = result.alignment?.let { supported(photo,it) } != false
        val current = if (alignmentAccepted) result else AlignmentResult(AlignmentState.STABILIZING)
        val raw = whole.update(photo,current.alignment,launch)
        val now = photo.info.timestampNs
        if (countAt < 0 || now-countAt !in 1..2_500_000_000L || raw?.moved == true ||
            current.state in setOf(AlignmentState.TOO_FAST,AlignmentState.MULTIPLE,AlignmentState.INCONSISTENT))
            recentCount = 0
        if (raw != null && !raw.moved && current.alignment != null && raw.visible.isNotEmpty()) {
            if (raw.visible.size >= recentCount) {
                recentCount = raw.visible.size
                countAt = now
            } else if (current.alignment.edges >= 3) whole.recheckMissing(recentCount,now)
        }
        return combine(photo,current,raw,motion,degrees)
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
        // 仅对已经在连续近景中的球群保留一帧复核机会。两组整桌解、连续歧义或重定位一律重置。
        val ambiguous = result.state == AlignmentState.MULTIPLE
        val pause = ambiguous && result.extraCloth && !interrupted && away && lock == null &&
            raw == null && records.count { !it.missed } >= 6 && dt in 1..125_000_000L
        if (raw?.moved == true || sensors?.fast == true || result.state == AlignmentState.TOO_FAST ||
            ambiguous && !pause || result.state == AlignmentState.INCONSISTENT ||
            interrupted && (dt !in 1..125_000_000L || lock != null)) {
            clear()
            return raw?.takeIf { raw.moved }
        }
        if (dt !in 1..250_000_000L || old != null && (old.info.widthPx != info.widthPx ||
                old.info.heightPx != info.heightPx || lock != null &&
                abs(old.fxPx/lock.camera.optics.fxPx-1) > .08) ||
            lock != null && tone >= 0 && abs(lock.tone-tone) > 4) clear()
        // 三边解仍存在也可能沿纵深偏移。出现整组突降时先在本帧独立复核球缘。
        val count = records.count { !it.missed }
        if (!away || lock == null || lock.edges != 3) partialAt = -1L
        else if (partialAt < 0 && raw != null && raw.visible.isNotEmpty()) partialAt = now
        // 三边刚恢复而整桌识球尚少一两颗时，最多再比较一个整桌检测周期。
        // 仅当本帧独立找到更多球缘时才沿用局部显示，任何完整四边解都优先按原条件处理。
        val early = partialAt >= 0 && now-partialAt <= LiveBallTracker.READ_INTERVAL_NS && count >= 6
        val collapse = lock != null && raw != null && locked >= 2 && records.size >= 4 &&
            (if (early) 1.0 else if (away && lock.edges < 4) 1.26 else 2.0)*raw.visible.size < count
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
            if (pause || interrupted) clear() else clear(info)
            return raw
        }
        val cloth = Grid(photo,128).felt(null)
        if (cloth == null || abs(cloth.tone-tone) > 4) {
            if (pause || interrupted) clear() else clear(info)
            return raw
        }
        val k = lens.copy(info=info)
        // 短暂补点能接住遮挡。贴球合成的弱弧不能靠每帧重复采样无限续期。
        val guessed = records.filter { now-it.measuredNs <= 450_000_000L }
            .map { predict(it,k,sensors?.turn,dt) }
        val found = BallOutline.candidates(photo,k,cloth) { p,r ->
            guessed.any { p.span(it.point) < it.limit+r && r/it.radius in .52..1.74 }
        }
        search.prepare(k,sensors?.turn)
        val direct = assign(guessed.filterNot { it.record.missed },found)
        val known = direct.map { it.observation() }
        val pose = search.advance(known)
        val measured = if (pose == null) direct else support(photo,cloth,pose,guessed,direct)
        val readings = if (measured.size == guessed.size) measured else
            complete(photo,k,cloth,guessed,measured,found)
        val adjusted = if (dt > 125_000_000L || readings.size < 3) readings else readings.mapNotNull { link ->
            val g = link.guess
            val previous = g.record
            val stencil = previous.stencil
            if (stencil == null || previous.missed || link.hit.quality >= .65) return@mapNotNull link
            val check = stencil.recheck(photo,cloth,k,link.hit,g.point,g.radius,previous.previous,previous.signature)
                ?: return@mapNotNull null
            if (check === link.hit) return@mapNotNull link
            if (readings.any { it !== link && check.point.span(it.hit.point) < .83*(it.hit.radius+check.radius) })
                return@mapNotNull null
            Link(g,check,link.cost)
        }
        // 两个独立的局部纹理纠正也可能收敛到同一个圆。
        val suggestions = if (adjusted === readings) readings else adjusted.filter { link ->
            link in readings || adjusted.none { other -> other !== link &&
                link.hit.point.span(other.hit.point) < .83*(link.hit.radius+other.hit.radius) }
        }
        val filtered = if (suggestions.size < 3) suggestions else suggestions.filter { link ->
            // 高频取景时还要复核补点和重捕。两颗球投影相交时，单帧跨越半个半径很容易认错。
            val g = link.guess
            val r = link.hit.radius
            val fast = dt <= 65_000_000L
            val jump = link.hit.point.span(g.point) >= .48*r+1.2
            // 轮廓合并时拟合中心会突然向两球中间移动，帧间距小也要独立复核。
            if (fast && link.hit.quality < .50) {
                val clear = suggestions.filter { it !== link && it.hit.quality >= .52 }
                val check = groupMotion(clear)?.displacement(g.rotated)
                if (check != null) {
                    val at = ImagePoint(g.rotated.xPx+check.x,g.rotated.yPx+check.y)
                    if (link.hit.point.span(at) > .32*r+1.2) return@filter false
                }
            }
            if (!jump && (fast || link.hit.quality > .42)) return@filter true
            val others = suggestions.filterNot { it === link }
            val model = if (!fast) groupMotion(others)?.displacement(g.rotated) else null
            if (!fast && model == null) return@filter true
            val flow = if (model == null) estimate(g,others) else Offset(model.x,model.y,1.0)
            val offset = ImagePoint(g.rotated.xPx+flow.x,g.rotated.yPx+flow.y)
            link.hit.point.span(offset) <= r*.44+1.2
        }
        val outlines = filtered.map { it.hit }
        val pairs = if (outlines.size < 6) filtered else
            filtered.filter { BallPlaneScale.consistent(it.hit,outlines) }
        if (pause || interrupted) {
            // 前后两帧都必须独立看见六个以上运动一致的球缘。只保留本组的搜索信息。
            val strong = pairs.filter { !it.guess.record.missed &&
                it.hit.key.difference(it.guess.record.previous) < .29 && it.hit.quality >= .40 }
            val group = groupMotion(strong)
            if (group == null || group.count < 6 || group.count*3 < records.count { !it.missed }*2) {
                clear()
                return null
            }
        }
        interrupted = pause
        if (collapse && raw.visible.isNotEmpty() && pairs.size <= raw.visible.size)
            return anchored(photo,lock,raw)
        if (pairs.isEmpty()) {
            if (pause || interrupted) clear() else clear(info)
            return raw
        }
        val dropped = records.count { r -> !r.missed && pairs.none { it.guess.record === r } }
        val waiting = predictMissing(photo,cloth,guessed,pairs,dt)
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
            record.speed = if (record.missed) record.speed*.68+speed*(.32e8/dt) else speed*(1e8/dt)
            record.missed = false
            record.seenNs = now
            record.scale = (.62+.38*r/record.radius).coerceIn(.92,1.09)
            if (hit.quality >= .43) record.measuredNs = now
            record.stencil = BallStencil.read(photo,record.p,r)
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
        records = next+waiting
        away = true
        optics = k
        if (pause) {
            // 不显示歧义帧，不累计球距和返回观测，也不恢复丢失的号码。
            return null
        }
        val keys = records.map { it.key }.toSet()
        landmarks.local(now,next.map { it.key }.toSet())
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

    /** 三边再定位常有整组同向误差。只用共同位移核对身份，不能反向平移整桌或写入毫米观测。 */
    private fun groupOffset(old: List<Track>, current: List<Pair<LiveBall,SurfaceKey?>>, k: CameraIntrinsics): Vec {
        val zero = Vec(.0,.0)
        if (min(old.size,current.size) < 5) return zero
        // 手机平移时刚刚追踪的小球会一起超出旧位置的半径。只允许用一帧运动估计
        // 选取参照，偏移量仍须由足够分散、双向唯一且同向的真实观测共同支持。
        val targets = old.associateWith {
            val dt = k.info.timestampNs-it.seenNs
            if (dt in 1..125_000_000L && it.quality >= .40) predict(it,k,null,dt).point else it.p
        }
        val links = current.mapNotNull { (dot,key) ->
            if (key == null) return@mapNotNull null
            val prior = old.singleOrNull {
                min(it.p.span(dot.image),targets.getValue(it).span(dot.image)) <= .85*dot.radiusPx+2 &&
                    it.p.span(dot.image) <= 3.1*dot.radiusPx+6 && dot.radiusPx/it.radius in .77..1.30 &&
                    it.previous.difference(key) <= .32 && it.signature.difference(key) <= .46
            } ?: return@mapNotNull null
            prior to (dot.evidence.ball.center-prior.anchor.evidence.ball.center)
        }
        val unique = links.filter { a -> links.count { it.first.key == a.first.key } == 1 }
        if (unique.size < 5) return zero
        val offset = Vec(unique.map { it.second.x }.median(),unique.map { it.second.y }.median())
        if (offset.length !in diameter*.16..diameter*.88) return zero
        val stable = unique.filter { (it.second-offset).length < diameter*.23 }.map { it.first }
        if (stable.size < max(5.0,.7*unique.size) || stable.size < .5*min(old.size,current.size)) return zero
        val a = stable.first()
        val p = a.anchor.evidence.ball.center
        val axis = stable.maxBy { it.anchor.evidence.ball.center.distanceTo(p) }.anchor.evidence.ball.center-p
        if (axis.length < diameter*4 || stable.maxOf { abs(axis.cross(it.anchor.evidence.ball.center-p)) } <
            diameter*diameter*7 || stable.maxOf { a.signature.difference(it.signature) } < .32) return zero
        return offset
    }

    private fun anchored(photo: TablePhoto, lock: TableAlignment, raw: LiveBallFrame): LiveBallFrame {
        val time = photo.info.timestampNs
        val k = lock.camera.optics
        val returning = away || anchorSegment !== lock.segment
        val visible = records.filterNot { it.missed }
        val hidden = if (returning) emptyList() else covered.filter { time-it.anchorNs in 1..180_000_000L }
        val old = visible + hidden
        val current = raw.visible.map { it to SurfaceKey.read(photo,it.image,it.radiusPx) }
        val offset = if (returning) groupOffset(old,current,k) else Vec(.0,.0)
        fun compatible(record: Track, ball: LiveBall, color: SurfaceKey?): Boolean {
            if (color == null || record.signature.difference(color) > .52) return false
            if (record in hidden && (record.signature.difference(color) > .32 ||
                    record.anchor.evidence.ball.center.distanceTo(ball.evidence.ball.center) > diameter*.25))
                return false
            if ((record.anchor.evidence.ball.center+offset).distanceTo(ball.evidence.ball.center) > diameter*.40) return false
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
        for (record in tracked) record.stencil = BallStencil.read(photo,record.p,record.radius)
        // 同一段内的融合器不会复用已删除的球 ID。只留未观测的身份，拒绝在同名异色后续接。
        covered = if (returning || tracked.size < 3 || restored.isNotEmpty()) emptyList() else old.filter { track ->
            time-track.anchorNs <= 180_000_000L && raw.visible.none {
                it.evidence.ball.id == track.anchor.evidence.ball.id ||
                    it.evidence.ball.center.distanceTo(track.anchor.evidence.ball.center) < diameter*.60
            }
        }.take(16)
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
        relations.retain(active+landmarks.keys()+covered.map { it.key })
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
            raw.rackHints,FrameContinuity(false,lock.gyro,relations.version,visible.count { unique[it.key] != 1 },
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
            if (g.record.missed || direct.any { it.guess === g }) continue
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

    // 从周围实际命中的球预测局部运动。重复观测不足时不跨遮挡传递身份。
    private class Offset(val x: Double,val y: Double,val gain: Double)
    private fun estimate(g: Guess, pairs: List<Link>): Offset {
        val group = pairs.filterNot { it.guess.record.missed }.sortedBy { it.guess.rotated.span(g.rotated) }.take(5)
        if (group.size < 2) return Offset(g.point.xPx-g.rotated.xPx,g.point.yPx-g.rotated.yPx,1.0)
        val dx = group.map { it.hit.point.xPx-it.guess.rotated.xPx }.median()
        val dy = group.map { it.hit.point.yPx-it.guess.rotated.yPx }.median()
        val scale = group.map { it.hit.radius/it.guess.record.radius }.median().coerceIn(.94,1.06)
        return Offset(dx,dy,scale)
    }

    private fun groupMotion(pairs: List<Link>): GroupMotion? {
        if (pairs.size < 5) return null
        return GroupMotion.fit(pairs.filterNot { it.guess.record.missed }.map { link ->
            GroupMotion.Match(link.guess.rotated,link.hit.point,link.hit.radius,link.hit.radius/link.guess.record.radius)
        })
    }

    private fun predictMissing(
        photo: TablePhoto,cloth: Cloth,guessed: List<Guess>,pairs: List<Link>,dt: Long,
    ): List<Track> {
        if (pairs.size < 2 || pairs.size == guessed.size) return emptyList()
        val waiting = mutableListOf<Track>()
        val group = groupMotion(pairs)
        for (g in guessed) {
            val record = g.record
            if (pairs.any { it.guess === g }) continue
            val projected = group?.displacement(g.rotated)
            val limit = if (projected != null && group.count >= 6) 450_000_000L else 185_000_000L
            if (photo.info.timestampNs-record.seenNs > limit) continue
            val flow = if (projected != null) Offset(projected.x,projected.y,group.gain) else estimate(g,pairs)
            val x = g.rotated.xPx+flow.x
            val y = g.rotated.yPx+flow.y
            val r = record.radius*flow.gain
            if (x < r || y < r || x+r > photo.info.widthPx || y+r > photo.info.heightPx) continue
            // 明确见到空台面即失效。没有命中时只保留下一次的搜索窗，严禁在此帧绘制或量距。
            if ((-1..1).all { i -> (-1..1).all { j ->
                cloth.background(photo.pixel((x+.62*r*i).toInt(),(y+.62*r*j).toInt()))
            } }) continue
            record.speed = Vec(flow.x,flow.y)*(1e8/dt)
            record.p = ImagePoint(x,y)
            record.scale = flow.gain
            record.radius = r
            record.clean = 0
            record.missed = true
            waiting += record
        }
        return waiting
    }

    /** 只搜索刚刚漏掉的候选。先排除已有对应和竞争解释，再接受本帧的独立边缘。 */
    private fun complete(
        photo: TablePhoto, k: CameraIntrinsics, cloth: Cloth, predicted: List<Guess>, direct: List<Link>,
        found: List<BallOutline>,
    ): List<Link> {
        val group = groupMotion(direct)
        val pending = predicted.filter { g -> direct.none { it.guess === g } &&
            (photo.info.timestampNs-g.record.measuredNs in 1..185_000_000L ||
                group != null && group.count >= 6 && group.displacement(g.rotated) != null &&
                    photo.info.timestampNs-g.record.seenNs in 1..450_000_000L) &&
            (!g.record.missed || direct.size >= 2) }
        val extras = mutableListOf<Link>()
        for (g in pending) {
            val rec = g.record
            val projected = group?.displacement(g.rotated)
            val flow = if (projected != null) Offset(projected.x,projected.y,group.gain) else estimate(g,direct)
            val mix = if (rec.missed || projected != null) 1.0 else .5
            val seed = ImagePoint(g.point.xPx*(1-mix)+(g.rotated.xPx+flow.x)*mix,
                g.point.yPx*(1-mix)+(g.rotated.yPx+flow.y)*mix)
            val radius = .5*(g.radius+rec.radius*flow.gain)
            val linked = if (rec.missed) found.singleOrNull {
                it.quality >= .46 && it.point.span(seed) < .55*radius && it.radius/radius in .81..1.19 &&
                    it.key.difference(rec.previous) < .25 && it.key.difference(rec.signature) < .43
            } else null
            val fit = if (linked != null || rec.missed && projected == null) null else
                rec.stencil?.find(photo,cloth,k,seed,radius,rec.previous,rec.signature)
            val hit = linked ?: fit ?: continue
            if (rec.missed && fit != null && (hit.point.span(seed) > .46*radius ||
                    hit.key.difference(rec.previous) > .22 || hit.key.difference(rec.signature) > .35)) continue
            if (rec.missed && photo.info.timestampNs-rec.seenNs > 185_000_000L &&
                (hit.quality < .50 || hit.point.span(seed) > .35*radius || hit.key.difference(rec.previous) > .19)) continue
            if (direct.any { it.hit.point.span(hit.point) < .83*(hit.radius+it.hit.radius) }) continue
            if (pending.any { other -> other !== g && other.point.span(hit.point) < 1.2*hit.radius &&
                    other.record.previous.difference(hit.key) < .36 }) continue
            extras += Link(g,hit,.0)
        }
        return direct+extras.filter { a ->
            extras.none { b -> a !== b && a.hit.point.span(b.hit.point) < .85*(a.hit.radius+b.hit.radius) }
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
            // 贴近时跳到另一颗球的轮廓也可能符合半径，要求相对整组运动没有突然横跳。
            diff <= max(5.0,it.hit.radius*.68)+hypot(dx,dy)*.54
        }
    }
}
