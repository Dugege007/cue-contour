package io.github.dugege007.cuecontour.capture

import io.github.dugege007.cuecontour.core.*

/** 用户逐张选择同一静止局面的照片。仅保留数值观测，比较结果没有写回球局的接口。 */
internal class PhotoReview private constructor(
    private val views: List<ScanView>, val report: FusionReport,
) {
    val count get() = views.size
    val canAdd get() = count < 8
    val available get() = count >= 2 && report.estimate.balls.isNotEmpty()
    val draft get() = LayoutDraft(views.first().table, report.estimate.balls)

    data class Change(val review: PhotoReview?, val message: String?)

    /** 在副本中计算，取消后的迟到结果连已接受的观测也不能改变。 */
    fun add(frame: FrozenFrame): Change {
        require(frame.origin == Origin.IMPORT && canAdd)
        val first = views.first()
        val result = KeyframeReader(first.table).read(first.key, frame.photo())
        if (result is KeyframeReader.Result.Skip) {
            return Change(this, when (result.reason) {
                KeyframeReader.Failure.MULTIPLE -> "对照图有多张桌，请只选同一张桌的全景。"
                else -> "对照图缺少清晰的四角，请选另一张全桌照片。"
            })
        }
        val next = (result as KeyframeReader.Result.Read).view
        val fusion = BallFusion(first.key, first.table)
        for (v in views) check(fusion.offer(v) in accepted)
        return when (fusion.offer(next)) {
            ViewDecision.ACCEPTED, ViewDecision.REVERSED -> Change(PhotoReview(views + next, fusion.report()), null)
            ViewDecision.REPEATED -> Change(this, "角度太接近，请换到球桌另一侧补拍。")
            ViewDecision.SYMMETRIC -> Change(this, "两端方向难以区分，请从侧面拍到母球和黑八。")
            ViewDecision.MOVED -> Change(null, "球位可能已变，已停止多图对照。当前草稿保留，请重新核对。")
            ViewDecision.CONFLICT -> Change(this, "两图共有球位不足，请确认是同一静止球局。")
            ViewDecision.STALE -> Change(this, "照片已过期，请重新选择。")
            ViewDecision.UNRELIABLE -> Change(this, "对照图标定不稳，请抬高机位拍全四角。")
        }
    }

    companion object {
        private val accepted = setOf(ViewDecision.ACCEPTED, ViewDecision.REVERSED)

        fun start(
            round: ScanRound, camera: CameraCalibration, photo: TablePhoto, found: List<LocatedBall>,
        ): PhotoReview? {
            if (found.size < 3) return null
            val key = ScanKey(round.session, 0, round.number.toLong())
            val initial = try {
                val zones = KeyframeReader(camera.table).visibleZones(photo, camera)
                ScanView.fromCamera(key, camera, found.map { it.observation }, visibleZones = zones)
            } catch (_: IllegalArgumentException) { return null }
            val fusion = BallFusion(key, camera.table)
            return if (fusion.offer(initial) in accepted) PhotoReview(listOf(initial), fusion.report()) else null
        }
    }
}
