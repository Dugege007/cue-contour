package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** image 和 radiusPx 已经用当前实时位姿重投影，并经过本帧局部像素复核。 */
class LiveBall internal constructor(
    val image: ImagePoint, val radiusPx: Double, val evidence: BallEvidence,
    val track: BallTrack? = null,
)

class LiveBallFrame internal constructor(
    val info: FrameInfo, val visible: List<LiveBall>, val views: Int,
    val sampled: Boolean, val moved: Boolean, private val table: TableSpec,
    /** 受摆法约束的临时像素提示。与 visible 分开，定格时不采纳。 */
    val rackHints: List<ImagePoint> = emptyList(),
    val continuity: FrameContinuity? = null,
) {
    val repeated get() = visible.count { it.evidence.views >= 2 }

    /** 新快门必须重新看到这颗球。仅改未确认的初始坐标，不添加漏球，不更改类别或后续手工编辑。 */
    fun refine(current: FrameInfo, spec: TableSpec, found: List<LocatedBall>): List<LocatedBall> {
        if (continuity?.local == true || moved || current.timestampNs != info.timestampNs || !spec.sameGeometry(table) || found.isEmpty()) return found
        val d = table.ballDiameterMm
        val stable = visible.map { it.evidence }.filter { it.views >= 2 && it.spreadMm <= .24*d }
        if (stable.isEmpty()) return found
        val matches = BallAssociation.align(stable.map { it.ball },found,d)
        val output = found.toMutableList()
        for (match in matches.links) {
            val hit = found[match.row]
            val evidence = stable[match.column]
            val delta = evidence.ball.center-hit.center
            if (delta.length > .38*d || match.errorMm > .34*d) continue
            val weight = evidence.views/(evidence.views+2.0+evidence.spreadMm/(.12*d))
            val center = hit.center+delta*weight
            if (center.xMm !in .0..table.widthMm || center.yMm !in .0..table.heightMm) continue
            if (output.indices.any { it != match.row && output[it].center.distanceTo(center) < d*.99 }) continue
            output[match.row] = hit.copy(center=center)
        }
        return output
    }
}

/**
 * 一个对齐段只维护一张临时球位图。实时线程负责重投影和小窗口复核，耗时的整桌搜索
 * 最多保留一个请求。后台只交回观测，不修改球位。新帧必须独立复核才能采纳旧关键帧。
 */
class LiveBallTracker(private val table: TableSpec) {
    private class Pending(val version: Any, val camera: PoseCamera) {
        @Volatile var detected: List<LocatedBall>? = null
    }

    private data class Supported(val hit: LocatedBall, val quality: Double)

    /** 散球后暂时分开核对每颗球。相邻两次一致只说明停稳，不能重复计作视角。 */
    private class Settling(private val diameter: Double) {
        private var previous: List<LocatedBall>? = null
        private var lastNs = -1L
        private var quiet = 0
        var candidates = emptyList<BallEvidence>()
            private set

        fun observe(stamp: Long, measured: List<LocatedBall>, supported: List<Supported>): List<Supported>? {
            val last = previous?.takeIf { stamp-lastNs in 1..MAX_READ_NS }
            lastNs = stamp
            previous = measured
            val steady = supported.filter { now ->
                last?.singleOrNull { it.center.distanceTo(now.hit.center) <= .23*diameter } != null
            }
            // 允许个别球出画或继续滚动。连续两次多数稳定才用这些球重建。
            val majority = last != null && steady.size >= .75*max(last.size,measured.size)
            quiet = if (majority) quiet+1 else 0
            if (quiet >= 2) return steady
            candidates = steady.mapIndexed { i,(hit) ->
                BallEvidence(Ball("settling-$i",hit.observation.kind,hit.center),1,.0,false)
            }
            return null
        }
    }

    private var segment: Any? = null
    private var version = Any()
    private var time = -1L
    private var nextRead = 0L
    private var pending: Pending? = null
    private var followUpUntil = -1L
    private var lastMove = -1L
    private var settling: Settling? = null
    private var fusion = newFusion()
    private var known = emptyList<BallEvidence>()
    private var racks = emptyList<RackPreview>()
    private var views = 0

    private fun newFusion() = BallFusion(ScanKey("preview",0,0),table)

    private fun reset(current: Any?, start: Long) {
        // 让在途任务自然结束。旧版本的结果被丢弃，在此之前不再启动整桌搜索。
        version = Any()
        segment = current
        nextRead = start
        fusion = newFusion()
        views = 0
        known = emptyList()
        racks = emptyList()
        followUpUntil = -1L
        settling = null
        lastMove = -1L
    }

    /** 刚从稳定球群回来却只读到一部分。原视角最多追加一个短窗口，只补新位置。 */
    internal fun recheckMissing(expected: Int, now: Long) {
        val missing = expected-known.size
        if (segment == null || now != time || settling != null || pending != null ||
            expected !in 5..16 || known.isEmpty() || missing <= 0 ||
            missing == 1 && known.size < 8 || followUpUntil >= 0) return
        followUpUntil = now+460_000_000L
    }

    private fun movement(stamp: Long) {
        lastMove = stamp
        followUpUntil = stamp+FOLLOW_UP_NS
    }

    private fun takeReading(stamp: Long, patch: BallPatch): ViewDecision? {
        val request = pending ?: return null
        val found = request.detected ?: return null
        val captured = request.camera.info.timestampNs
        if (request.version === version && stamp-captured < 55_000_000L) return null
        pending = null
        if (request.version !== version || stamp-captured > MAX_READ_NS) return null
        val changed = settling
        var empty = 0
        val supported = found.mapNotNull { hit ->
            val check = patch.check(hit.center)
            if (check.state == BallPatch.State.CLEAR) empty++
            if (check.quality < .44 || patch.display(check,changed != null) == null) return@mapNotNull null
            Supported(hit,check.quality)
        }
        val hits = if (changed != null) {
            movement(stamp)
            val steady = changed.observe(captured,found,supported) ?: return null
            settling = null
            steady
        } else {
            if (known.isNotEmpty() && empty > 1 && empty*3 >= found.size) return ViewDecision.MOVED
            if (empty > 0) movement(stamp)
            // 初见时若有遮挡，给漏球有限的复核时间。相同视角不增加已见球的票数。
            if (known.isEmpty() && supported.isNotEmpty() && supported.size < found.size) {
                followUpUntil = stamp+FOLLOW_UP_NS
            }
            supported
        }
        if (hits.isEmpty()) return null
        return fusion.offerPreview(request.camera,hits.map { it.hit },
            hits.map { it.quality }.average(),stamp <= followUpUntil)
    }

    private fun request(
        photo: TablePhoto, camera: CameraCalibration, alignment: TableAlignment,
        patch: BallPatch, launch: (() -> Unit) -> Unit,
    ) {
        val read = Pending(version,alignment.camera)
        pending = read
        nextRead = photo.info.timestampNs+READ_INTERVAL_NS
        launch {
            read.detected = try {
                LiveBallDetector.find(photo,camera,alignment.tone).filter {
                    val check = patch.check(it.center,acquiring=true)
                    check.state == BallPatch.State.PRESENT && check.quality >= .48
                }
            } catch (_: IllegalArgumentException) {
                // 丢弃数值退化的观测，允许下一次取样。
                emptyList()
            }
        }
    }

    /** 调用方须独占本实例，在交给工作线程的任务返回前不能复用对应像素。默认同步便于离线回放。 */
    @JvmOverloads
    fun update(
        photo: TablePhoto, alignment: TableAlignment?, launch: ((() -> Unit) -> Unit) = { it() },
    ): LiveBallFrame? {
        val stamp = photo.info.timestampNs
        if (alignment == null || alignment.camera.info != photo.info || stamp <= time ||
            !alignment.table.sameGeometry(table)) {
            if (segment != null) reset(null,0)
            time = max(time,stamp)
            return null
        }
        if (segment !== alignment.segment || stamp-time > 250_000_000L) reset(alignment.segment,stamp)
        time = stamp
        val pose = alignment.camera
        val camera = CameraCalibration.fromPose(table,pose) ?: return null
        val background = ClothAssist.localFelt(photo,camera,alignment.tone) ?: return null
        val patch = BallPatch(photo,camera,background)
        fun moved(): LiveBallFrame {
            reset(alignment.segment,stamp+READ_INTERVAL_NS)
            lastMove = stamp
            settling = Settling(table.ballDiameterMm)
            return LiveBallFrame(photo.info,emptyList(),0,false,true,table)
        }
        var inspected = known.map { patch.check(it.ball.center) }
        val cleared = inspected.indices.filter { inspected[it].state == BallPatch.State.CLEAR }
        if (cleared.isNotEmpty()) {
            // 少数离位不影响其余球的累计。大范围变化或缺少静止参照则清旧局。
            val remove = inspected.indices.filter { inspected[it].state != BallPatch.State.PRESENT ||
                patch.display(inspected[it]) == null }
            val present = inspected.size-remove.size
            if (present == 0 || cleared.size > 1 && cleared.size*3 >= known.size) return moved()
            // 已证实移球时，遮挡中的旧点也不能继续占用新位置，恢复后必须重新取得。
            for (i in remove) fusion.forgetPreview(known[i].ball.id)
            known = known.filterIndexed { i,_ -> i !in remove }
            racks = emptyList()
            inspected = inspected.filterIndexed { i,_ -> i !in remove }
            version = Any()
            movement(stamp)
        }

        val decision = takeReading(stamp,patch)
        when (decision) {
            ViewDecision.MOVED, ViewDecision.CONFLICT -> return moved()
            ViewDecision.ACCEPTED, ViewDecision.REPEATED -> {
                known = fusion.previewEvidence()
                racks = RackPreview.propose(table,known)
                if (decision == ViewDecision.ACCEPTED) views++
                inspected = known.map { patch.check(it.ball.center) }
            }
            else -> Unit
        }
        val transient = settling?.candidates
        val dots = (transient ?: known).mapIndexedNotNull { i,ball ->
            val check = if (transient != null) patch.check(ball.ball.center) else inspected[i]
            val p = patch.display(check,transient != null) ?: return@mapIndexedNotNull null
            LiveBall(p,check.radiusPx,ball)
        }
        val sample = pending == null && stamp >= nextRead &&
            (settling != null || stamp <= followUpUntil || fusion.hasBaseline(pose))
        if (sample) request(photo,camera,alignment,patch,launch)
        val moving = settling != null || lastMove >= 0 && stamp-lastMove < 350_000_000L
        val hints = if (moving || racks.isEmpty()) emptyList() else RackPreview.hints(racks,photo,camera,background,dots)
        return LiveBallFrame(photo.info,dots,views,sample,moving,table,hints)
    }

    internal companion object {
        const val READ_INTERVAL_NS = 200_000_000L
        private const val MAX_READ_NS = 650_000_000L
        private const val FOLLOW_UP_NS = 1_200_000_000L
    }
}
