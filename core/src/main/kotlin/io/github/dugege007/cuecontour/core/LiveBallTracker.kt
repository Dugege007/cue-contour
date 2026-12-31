package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** image 和 radiusPx 已经用当前实时位姿重投影，并经过本帧局部像素复核。 */
class LiveBall internal constructor(val image: ImagePoint, val radiusPx: Double, val evidence: BallEvidence)

class LiveBallFrame internal constructor(
    val info: FrameInfo, val visible: List<LiveBall>, val views: Int,
    val sampled: Boolean, val moved: Boolean, private val table: TableSpec,
) {
    val repeated get() = visible.count { it.evidence.views >= 2 }

    /** 新快门必须重新看到这颗球。仅改未确认的初始坐标，不添加漏球，不更改类别或后续手工编辑。 */
    fun refine(current: FrameInfo, spec: TableSpec, found: List<LocatedBall>): List<LocatedBall> {
        if (moved || current.timestampNs != info.timestampNs || !spec.sameGeometry(table) || found.isEmpty()) return found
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

    private var segment: Any? = null
    private var version = Any()
    private var time = -1L
    private var nextRead = 0L
    private var pending: Pending? = null
    private var lastMove = -1L
    private var recovering = false
    private var fusion = newFusion()
    private var known = emptyList<BallEvidence>()
    private var views = 0

    private fun newFusion() = BallFusion(ScanKey("preview",0,0),table)

    private fun reset(current: Any?, start: Long) {
        version = Any()
        segment = current
        nextRead = start
        fusion = newFusion()
        views = 0
        known = emptyList()
        recovering = false
        lastMove = -1L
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
            reset(alignment.segment,stamp+350_000_000L)
            lastMove = stamp
            return LiveBallFrame(photo.info,emptyList(),0,false,true,table)
        }
        var inspected = known.map { patch.check(it.ball.center) }
        val cleared = inspected.indices.filter { inspected[it].state == BallPatch.State.CLEAR }
        if (cleared.isNotEmpty()) {
            // 单独摆放母球不清空静止的目标球。多球离位或接连离位按新局面处理。
            if (cleared.size > 1 || known.size == 1 || lastMove >= 0 && stamp-lastMove < 800_000_000L) return moved()
            val index = cleared.single()
            fusion.forgetPreview(known[index].ball.id)
            known = known.filterIndexed { i,_ -> i != index }
            inspected = inspected.filterIndexed { i,_ -> i != index }
            version = Any()
            lastMove = stamp
            nextRead = stamp+350_000_000L
            recovering = true
        }

        val request = pending
        val result = request?.detected
        if (request != null && result != null) {
            pending = null
            if (request.version === version && stamp-request.camera.info.timestampNs in 1..650_000_000L) {
                val supported = result.mapNotNull { hit ->
                    val check = patch.check(hit.center)
                    if (check.state == BallPatch.State.PRESENT && check.quality >= .44) hit to check.quality else null
                }
                if (supported.isNotEmpty()) {
                    val decision = fusion.offerPreview(request.camera,supported.map { it.first },
                        supported.map { it.second }.average(),recovering)
                    when (decision) {
                        ViewDecision.MOVED, ViewDecision.CONFLICT -> return moved()
                        ViewDecision.ACCEPTED, ViewDecision.REPEATED -> {
                            val next = fusion.previewEvidence()
                            if (next.size > known.size) recovering = false
                            known = next
                            if (decision == ViewDecision.ACCEPTED) views++
                            inspected = known.map { patch.check(it.ball.center) }
                        }
                        else -> Unit
                    }
                }
            }
        }
        val dots = inspected.mapIndexedNotNull { i,check ->
            patch.display(check)?.let { LiveBall(it,check.radiusPx,known[i]) }
        }
        if (recovering && stamp-lastMove > 2_000_000_000L) recovering = false
        val sample = pending == null && stamp >= nextRead && (recovering || fusion.hasBaseline(pose))
        if (sample) {
            val read = Pending(version,pose)
            pending = read
            nextRead = stamp+200_000_000L
            launch {
                read.detected = try {
                    val hits = LiveBallDetector.find(photo,camera,alignment.tone)
                    hits.filter {
                        val check = patch.check(it.center)
                        check.state == BallPatch.State.PRESENT && check.quality >= .48
                    }
                } catch (_: IllegalArgumentException) {
                    emptyList()
                }
            }
        }
        return LiveBallFrame(photo.info,dots,views,sample,lastMove >= 0 && stamp-lastMove < 350_000_000L,table)
    }
}
