package io.github.dugege007.cuecontour.capture

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.compose.runtime.*
import io.github.dugege007.cuecontour.core.*
import io.github.dugege007.cuecontour.history.ArchivedTable
import io.github.dugege007.cuecontour.history.TableCatalog
import io.github.dugege007.cuecontour.ui.TrainingSession
import java.util.UUID
import kotlinx.coroutines.*

internal data class ScanRound(val session: String, val number: Int)

internal class PreviewStream {
    internal val id = UUID.randomUUID().toString()
}

/** 帧只驻留于此导航项。异步结果带递增票号，切桌、重扫、重拍均作废旧票号。 */
internal class ScanState : ViewModel() {
    var round by mutableStateOf(ScanRound(UUID.randomUUID().toString(), 1))
        private set
    var custom by mutableStateOf<TableProfiles?>(null)
        private set
    var reference by mutableStateOf<ArchivedTable?>(null)
        private set
    var rebuilding by mutableStateOf(false)
        private set
    var tableChoice by mutableStateOf<String?>(null)
        private set
    var frame by mutableStateOf<FrozenFrame?>(null)
        private set
    var points by mutableStateOf(emptyList<ImagePoint>())
        private set
    var suggested by mutableStateOf(false)
        private set
    var trackedStill by mutableStateOf(false)
        private set
    var refinedBalls by mutableIntStateOf(0)
        private set
    var ambiguous by mutableStateOf(false)
        private set
    var review by mutableStateOf<PhotoReview?>(null)
        private set
    /** 只保留本次未提交的补图。首图相机、角点和编辑栈始终由原球局持有。 */
    internal class Supplement(
        val image: FrozenFrame, val points: List<ImagePoint>, val original: TrainingSession, val review: PhotoReview,
    )
    var supplement by mutableStateOf<Supplement?>(null)
        private set
    private class Addition(
        val original: TrainingSession, val review: PhotoReview, val manual: Boolean, val choose: Boolean,
    )
    private var addition by mutableStateOf<Addition?>(null)
    val supplementLive get() = addition?.original?.origin == Origin.STILL
    val choosingFrame get() = addition?.choose == true
    @Volatile private var exposure: CaptureRequest? = null
    var camera by mutableStateOf<CameraCalibration?>(null)
        private set
    var session by mutableStateOf<TrainingSession?>(null)
    var problem by mutableStateOf<String?>(null)
    var status by mutableStateOf<String?>(null)
        private set
    @Volatile private var serial = 0L
    @Volatile private var tracking = 0L
    private var job: Job? = null
    private var completionKey: Pair<ScanRound,Long>? = null
    private var completion = ScanCompletion()
    var aiming by mutableStateOf<AimingSession?>(null)
        private set
    private var aimSource: PreviewStream? = null

    /** 来源必须先持有本轮标识，再以同一张近桌票定向、确认球局和连续核验球心。 */
    fun aimingKey(source: PreviewStream, epoch: Long) =
        ScanKey("${round.session}/${source.id}/$serial/$tracking",epoch,round.number.toLong())

    fun beginAiming(source: PreviewStream, profile: TableProfiles, lesson: AimingSession): Boolean {
        val view = lesson.observed ?: return false
        if (aiming != null || session != null || frame != null || reference != null || rebuilding ||
            status != null || (custom ?: profile) != lesson.profile ||
            aimingKey(source,view.frame.key.targetEpoch) != view.frame.key ||
            !lesson.accepts(view,lesson.nowNs())) return false
        aimSource = source
        aiming = lesson
        return true
    }

    fun liveAim(source: PreviewStream?, profile: TableProfiles) = aiming?.takeIf {
        source != null && source === aimSource && (custom ?: profile) == it.profile
    }

    fun endAiming() {
        val previous = aiming ?: return
        aiming = null
        aimSource = null
        tracking++
        previous.close()
    }

    fun nextRound(keepSelection: Boolean = false) {
        cancel()
        round = round.copy(number = round.number + 1)
        frame = null
        if (!keepSelection) {
            reference = null
            rebuilding = false
        }
        tableChoice = null
        ambiguous = false
        trackedStill = false
        refinedBalls = 0
        points = emptyList()
        suggested = false
        review = null
        camera = null
        session = null
        problem = null
    }

    /** 换实桌或重建会清空选择，旧版本和已存球局保留。调用前由界面完成本局录像收尾。 */
    fun newTable(rebuild: Boolean) {
        nextRound()
        custom = null
        rebuilding = rebuild
    }

    fun cancel() = replaceRequest(null)

    /** 相机取帧交给图像分析时仍在处理，不能先发出一次空闲状态。 */
    private fun replaceRequest(progress: String?) {
        endAiming()
        serial++
        job?.cancel()
        job = null
        addition = null
        exposure?.cancel()
        exposure = null
        supplement = null
        status = progress
    }

    /** 退到后台立即撤销跟踪。系统选图器托管期间保留尚未交回的选图票。 */
    fun pause() {
        endAiming()
        tracking++
        if (supplementLive || job?.isActive == true) cancel()
    }

    override fun onCleared() {
        cancel()
        super.onCleared()
    }

    /** 只为正在取景且没有手动锁定的局次接入独立量测。不能消费定格四角。 */
    fun beginRevisit(
        nearest: NearestTable, target: TableDecision.Selected, measurements: TableShape, strip: RailStrip,
        catalog: TableCatalog, registration: PreviewRegistration, nowNs: () -> Long,
    ): TableRevisit? {
        if (custom != null || reference != null || rebuilding || frame != null || session != null || aiming != null || status != null ||
            !catalog.current() || catalog.unreadable > 0 || !measurements.identifiable() ||
            !nearest.accepts(target,nowNs())) return null
        val token = serial
        val source = ++tracking
        val key = ScanKey("${round.session}-$token-$source",target.epoch,round.number.toLong())
        val attempt = round to target.epoch
        if (completionKey != attempt) {
            completionKey = attempt
            completion = ScanCompletion()
        }
        return TableRevisit(LandmarkReader(key,nearest,measurements,strip),catalog,registration,
            { serial == token && tracking == source },nowNs,completion)
    }

    fun setProfile(choice: TableProfiles?) {
        cancel()
        reference = null
        tableChoice = null
        custom = choice
        trackedStill = false
        refinedBalls = 0
        review = null
        camera = null
        session = null
        problem = null
        suggested = false
    }

    fun useReference(entry: ArchivedTable) {
        require(entry.head.condition != TableChange.REPAIR)
        requireNotNull(entry.current.forCalibration())
        setProfile(null)
        rebuilding = false
        reference = entry
    }

    fun tableDecision(message: String) { tableChoice = message }

    fun table(profile: TableProfiles) = reference?.current?.forCalibration() ?: profile.table

    private fun importKey() = "${round.session}/${round.number}/$serial"

    fun requestImport(): String? {
        if (status != null || frame != null || session != null || aiming != null) return null
        cancel()
        return importKey()
    }

    fun importPhoto(ticket: String, profile: TableProfiles, read: () -> FrozenFrame) {
        if (ticket != importKey() || frame != null || session != null || aiming != null) return
        nextRound(keepSelection = true)
        load(profile,read)
    }

    fun askForFrame(source: PreviewStream? = null, withTracking: Boolean = false): Long {
        check(frame == null && session == null && aiming == null)
        cancel()
        return freeze(source,withTracking)
    }

    /** 补拍沿用原局与录像。拍摄请求独占当前预览，回调不能退回首图通路。 */
    fun askForSupplement(source: PreviewStream): Long? {
        val current = addition ?: return null
        if (!supplementLive || status != null || current.original !== session || current.review !== review) return null
        return freeze(source)
    }

    /** 只有绑定的分析器能取走当前请求。撤销后不再复制后续帧。 */
    fun takeRequest(source: PreviewStream): CaptureRequest? =
        exposure?.takeIf { it.stream === source && it.claim() }

    private fun freeze(source: PreviewStream?, withTracking: Boolean = false): Long {
        val ticket = serial
        val request = CaptureRequest(source,ticket,choosingFrame,withTracking=withTracking)
        exposure = request
        problem = null
        status = when {
            request.choose -> "正在择帧，请保持稳定"
            supplementLive -> "正在补拍"
            else -> "正在定格"
        }
        job = viewModelScope.launch {
            if (request.choose) {
                delay(CaptureRequest.WINDOW_MS)
                if (request !== exposure) return@launch
                if (request.endWindow()) {
                    finishSelection(request)
                    return@launch
                }
                delay(5000 - CaptureRequest.WINDOW_MS)
            } else {
                delay(5000)
            }
            if (request === exposure) cancelFrame("相机没有返回可用画面，请重试")
        }
        return ticket
    }

    private fun cancelFrame(message: String) {
        cancel()
        problem = message
    }

    fun accept(
        ticket: Long, image: FrozenFrame?, profile: TableProfiles, source: PreviewStream? = null,
        clarity: FrameClarity? = null, tracked: TrackingPreview? = null,
    ) {
        val pending = exposure ?: return
        if (ticket != serial || pending.stream !== source) return
        when {
            pending.choose -> if (pending.offer(image, clarity)) finishSelection(pending)
            image == null || image.origin != Origin.STILL -> cancelFrame("未能读取图像，请重新拍摄")
            pending.withTracking -> {
                val points = tracked?.takeIf { it.visible(android.os.SystemClock.elapsedRealtimeNanos()) }?.freeze(image)
                if (points == null) cancelFrame("画面已变化，请让整张球桌入镜后重新定格")
                else load(profile,points) { image }
            }
            addition == null -> load(profile) { image }
            else -> addStill(image)
        }
    }

    private fun finishSelection(pending: CaptureRequest) {
        if (exposure !== pending) return
        val chosen = pending.result()
        if (chosen == null) cancelFrame(pending.reason()) else addStill(chosen)
    }

    private fun addStill(image: FrozenFrame) {
        val current = addition
        if (current == null || !supplementLive || session !== current.original || review !== current.review) cancel()
        else comparePhoto(current.original, current.review, current.manual, null) { image }
    }

    fun load(profile: TableProfiles, read: () -> FrozenFrame) = load(profile,null,read)

    private fun load(profile: TableProfiles, tracked: TrackedShot?, read: () -> FrozenFrame) {
        if (frame != null || session != null) return
        replaceRequest("正在寻找台面")
        val ticket = serial
        val spec = table(profile)
        problem = null
        job = viewModelScope.launch {
            try {
                val shot = withContext(Dispatchers.IO) { read() }
                val (photo, survey) = withContext(Dispatchers.Default) {
                    val pixels = shot.photo()
                    pixels to ClothAssist.survey(pixels, spec)
                }
                if (serial != ticket || frame != null || session != null) return@launch
                if (tracked != null) {
                    // 定格只用按下之后新取一帧的同帧结果。失败仍停在取景，不要求补画台面。
                    status = "正在预检球位"
                    detect(ticket,shot,spec,photo,tracked,survey.ambiguous)
                    return@launch
                }
                frame = shot
                review = null
                camera = null
                ambiguous = survey.ambiguous
                suggested = survey.suggestion.size == 4
                points = survey.suggestion
                // 只在首图尝试一次。用户返回标定或调整四角后，完全由用户决定何时重算。
                if (suggested && survey.regions.singleOrNull()?.clipped == false) {
                    status = "正在预检球位"
                    detect(ticket, shot, spec, photo)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (serial == ticket) problem = "无法读取这张照片，请换一张清晰的全桌图"
            } finally {
                if (serial == ticket) status = null
            }
        }
    }

    fun requestComparison(manual: Boolean = false) = requestAddition(Origin.IMPORT,manual)

    fun beginSupplementCapture(manual: Boolean, choose: Boolean = false) =
        requestAddition(Origin.STILL, manual, choose) != null

    private fun requestAddition(origin: Origin, manual: Boolean, choose: Boolean = false): Long? {
        val active = session ?: return null
        val prior = review ?: return null
        if (active.confirmed || active.origin != origin || prior.origin != origin || frame?.origin != origin ||
            !prior.canAdd || status != null || supplement != null || addition != null) return null
        cancel()
        problem = null
        addition = Addition(active, prior, manual, choose)
        return serial
    }

    fun compare(ticket: Long, read: () -> FrozenFrame) {
        val current = addition ?: return
        if (ticket != serial || supplementLive) return
        addition = null
        if (session !== current.original || review !== current.review) return
        comparePhoto(current.original,current.review,current.manual,null,read)
    }

    fun cancelComparison(ticket: Long) {
        if (ticket == serial && !supplementLive) addition = null
    }

    fun supplementCorners(image: FrozenFrame, next: List<ImagePoint>) {
        val prior = supplement ?: return
        if (image !== prior.image || status != null || session !== prior.original || review !== prior.review) return
        require(next.size <= 4)
        supplement = Supplement(image,next.toList(),prior.original,prior.review)
        problem = null
    }

    fun submitSupplement(input: Supplement) {
        if (supplement !== input || status != null || input.points.size != 4 ||
            session !== input.original || review !== input.review) return
        comparePhoto(input.original,input.review,false,input) { input.image }
    }

    fun discardSupplement() {
        if (supplement == null) return
        cancel()
        problem = null
    }

    private fun comparePhoto(
        before: TrainingSession, previous: PhotoReview, manual: Boolean, pending: Supplement?, read: () -> FrozenFrame,
    ) {
        replaceRequest("正在核对共同球位")
        supplement = pending
        val request = serial
        problem = null
        job = viewModelScope.launch {
            try {
                val other = withContext(Dispatchers.IO) { read() }
                val change = withContext(Dispatchers.Default) { previous.add(other,manual,pending?.points) }
                if (request != serial) return@launch
                if (session !== before || review !== previous) {
                    supplement = null
                    return@launch
                }
                supplement = when {
                    change.mark != null -> Supplement(other,change.mark,before,previous)
                    change.review === previous -> pending
                    else -> null
                }
                review = change.review
                problem = change.message
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (request == serial) problem = "无法对照这张照片，请换一张。"
            } finally {
                if (request == serial) status = null
            }
        }
    }

    fun corners(next: List<ImagePoint>) {
        cancel()
        trackedStill = false
        refinedBalls = 0
        tableChoice = null
        require(next.size <= 4)
        suggested = false
        problem = null
        points = next
        review = null
        camera = null
        session = null
    }

    /** 用户已明确点选台布。只更新当前四角草稿，保留多桌标志和独立的人工确认。 */
    fun markTable(image: FrozenFrame, profile: TableProfiles, at: ImagePoint) {
        if (image !== frame || !ambiguous || points.isNotEmpty() || status != null ||
            session != null || supplement != null) return
        cancel()
        val ticket = serial
        val spec = table(profile)
        problem = null
        status = "正在查找所选台布的四角"
        job = viewModelScope.launch {
            try {
                val found = withContext(Dispatchers.Default) { ClothAssist.cornersAt(image.photo(),spec,at) }
                if (serial != ticket || image !== frame) return@launch
                if (found.size == 4) {
                    points = found
                    suggested = true
                } else problem = "未找到完整台面。请重新点选空白台布、手标四角或重拍。"
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (serial == ticket) problem = "无法定位所选台布，请手标四角或重拍。"
            } finally {
                if (serial == ticket) status = null
            }
        }
    }

    fun locate(profile: TableProfiles, manualNearTable: Boolean = false) {
        val shot = frame ?: return
        if (session != null || status != null) return
        if (ambiguous && !manualNearTable) {
            problem = "单图不能判断远近，请只框选最近桌。"
            return
        }
        replaceRequest("正在检查球位")
        val ticket = serial
        val spec = table(profile)
        problem = null
        job = viewModelScope.launch {
            try {
                detect(ticket, shot, spec)
            } finally {
                if (serial == ticket) status = null
            }
        }
    }

    /** 预检和手动标定共用识别与纠错入口。预检沿用首图像素，不写确认结果。 */
    private suspend fun detect(
        ticket: Long, shot: FrozenFrame, spec: TableSpec, preview: TablePhoto? = null,
        tracked: TrackedShot? = null, multiple: Boolean = ambiguous,
    ) {
        val calibration = try {
            if (tracked != null) requireNotNull(tracked.alignment.calibrationFor(spec,shot.info))
            else CameraCalibration.fit(spec,shot.info,points)
        } catch (e: IllegalArgumentException) {
            problem = if (tracked != null) "视角不稳，请拉远拍全台面" else e.message
            return
        }
        // 沿用多视角对照的几何残差上限。手动模式仍可核对通过基本几何检查的标定。
        if (preview != null && calibration.metricResidual > .15) {
            problem = if (tracked != null) "视角不稳，请抬高手机后再定格" else "四角比例偏差较大，请核对内沿和金色短边。"
            return
        }
        val compareRound = round.takeIf { !multiple }
        try {
            val (found,initial,adjusted) = withContext(Dispatchers.Default) {
                val photo = preview ?: shot.photo()
                val hits = if (tracked == null) ClothAssist.locate(photo,calibration)
                    else ClothAssist.locateAligned(photo,calibration)
                // 补拍对照的首图保留原始像素观测。只有未编辑的初始草稿使用已复核的多向坐标。
                val review = compareRound?.let { PhotoReview.start(it, calibration, photo, hits, shot.origin) }
                val next = tracked?.balls?.refine(shot.info,spec,hits) ?: hits
                Triple(next,review,hits.indices.count { hits[it].center != next[it].center })
            }
            if (serial != ticket || session != null) return
            if (tracked != null) {
                if (frame != null) return
                frame = shot
                points = tracked.corners
                refinedBalls = adjusted
                trackedStill = true
                ambiguous = multiple
                suggested = true
            } else if (shot !== frame) return
            if (tracked == null && preview != null && found.isEmpty()) {
                problem = "未找到球。请核对四角后点「检查球位」手动补球，或重扫。"
                return
            }
            val balls = found.mapIndexed { i, b -> Ball("found-$i", b.observation.kind, b.center) }
            camera = calibration
            review = initial
            session = TrainingSession(LayoutDraft(spec, balls), null, confirmed = false,
                origin = shot.origin, initialCandidates = balls.size,
                numberReview = tracked?.balls?.let { tracked.numbers?.review(balls,it,spec.ballDiameterMm) })
        } catch (e: AmbiguousCrop) {
            if (serial == ticket) problem = if (tracked != null) "台面有干扰，请只拍最近一张桌后重试" else e.message
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (serial == ticket) problem = if (tracked != null) "无法还原球位，请稍停后重拍" else "未能还原球位，请核对四个内沿交点或补拍"
        }
    }
}
