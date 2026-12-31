package io.github.dugege007.cuecontour.capture

import io.github.dugege007.cuecontour.core.*

/** 用户逐张选择照片或逐次定格同一静止局面。仅保留数值观测，比较结果没有写回球局的接口。 */
internal class PhotoReview private constructor(
    private val views: List<ScanView>, val report: FusionReport, val origin: Origin, val manualSupplements: Int = 0,
    val lastSelection: CaptureRequest.Selection? = null, private val stripes: StripeCalibration,
) {
    val count get() = views.size
    val canAdd get() = count < 8
    val available get() = count >= 2 && report.estimate.balls.isNotEmpty()
    val draft get() = LayoutDraft(views.first().table, report.estimate.balls)

    data class Change(val review: PhotoReview?, val message: String?, val mark: List<ImagePoint>? = null)

    /** 在副本中计算，取消后的迟到结果连已接受的观测也不能改变。 */
    fun add(frame: FrozenFrame, preferManual: Boolean = false, points: List<ImagePoint>? = null): Change {
        require(frame.origin == origin && canAdd)
        val first = views.first()
        val reader = KeyframeReader(first.table)
        val photo = frame.photo(stripes)
        fun prepare(): Change {
            val survey = ClothAssist.survey(photo,first.table)
            return when {
                survey.ambiguous -> Change(this,"对照图有多张桌，画面中请只保留同一张桌的全景。")
                survey.regions.isEmpty() -> Change(this,"未找到台布，请换一张清晰的全桌图。")
                else -> Change(this,null,survey.suggestion)
            }
        }
        if (preferManual && points == null) return prepare()
        val result = if (points == null) reader.read(first.key,photo) else reader.readMarked(first.key,photo,points)
        if (result is KeyframeReader.Result.Skip) {
            if (points == null) return prepare()
            return Change(this,"请从短边开始，顺时针标出四个内沿交点。看不全时请换图。")
        }
        val next = (result as KeyframeReader.Result.Read).view
        val fusion = BallFusion(first.key, first.table)
        for (v in views) check(fusion.offer(v) in accepted)
        return when (fusion.offer(next)) {
            ViewDecision.ACCEPTED, ViewDecision.REVERSED -> Change(
                PhotoReview(views + next, fusion.report(), origin,
                    manualSupplements + if (points == null) 0 else 1, frame.selection, stripes), null)
            ViewDecision.REPEATED -> Change(this, "角度太接近，请换到球桌另一侧补拍。")
            ViewDecision.SYMMETRIC -> Change(this, "两端方向难以区分，请从侧面拍到母球和黑八。")
            ViewDecision.MOVED -> Change(null, "球位可能已变，已停止多图对照。当前草稿保留，请重新核对。")
            ViewDecision.CONFLICT -> Change(this, "两图共有球位不足，请确认是同一静止球局。")
            ViewDecision.STALE -> Change(this, "画面已过期，请换一张。")
            ViewDecision.UNRELIABLE -> if (points == null) prepare()
                else Change(this, "对照图标定不稳，请核对四角或抬高机位补拍。")
        }
    }

    companion object {
        private val accepted = setOf(ViewDecision.ACCEPTED, ViewDecision.REVERSED)

        fun start(
            round: ScanRound, camera: CameraCalibration, photo: TablePhoto, found: List<LocatedBall>, origin: Origin,
        ): PhotoReview? {
            if (found.size < 3 || origin == Origin.PRACTICE) return null
            val key = ScanKey(round.session, 0, round.number.toLong())
            val initial = try {
                val zones = KeyframeReader(camera.table).visibleZones(photo, camera)
                ScanView.fromCamera(key, camera, found.map { it.observation }, visibleZones = zones)
            } catch (_: IllegalArgumentException) { return null }
            val fusion = BallFusion(key, camera.table)
            return if (fusion.offer(initial) in accepted) PhotoReview(listOf(initial), fusion.report(),origin,stripes = photo.stripes) else null
        }
    }
}
