package io.github.dugege007.cuecontour.core

/**
 * 上游按同一帧、同一内沿方向给出的独立核验。缺测不等同于复核通过。
 * changed 表示原证据已失效，须换一帧再采。blocked 是本局尚不能排除漏球的区域。
 */
data class ScanChecks(
    val key: ScanKey, val info: FrameInfo, val stationary: Boolean, val measured: Boolean,
    val rails: Set<RailId> = emptySet(), val pockets: Set<PocketId> = emptySet(),
    val changedRails: Set<RailId> = emptySet(), val changedPockets: Set<PocketId> = emptySet(),
    val blocked: Set<TableZone> = emptySet(), val unresolved: Boolean = false,
)

/** 归属一次尝试。短时失跟踪、宿主重建或重新申请相机票时沿用。 */
class ScanCompletion {
    private var consumed = false
    internal fun consume(): Boolean {
        if (consumed) return false
        consumed = true
        return true
    }
}

/** 绘制和核对均须再验帧。时间只决定样式，不改变 ready。 */
class SurveyFrame internal constructor(
    val frame: TrackedFrame, val fusion: FusionReport, val returning: Boolean,
    val rails: Map<RailId, Long>, val pockets: Map<PocketId, Long>,
    val missing: Set<TableZone>, val decision: ViewDecision, val ready: Boolean,
    val alignedNs: Long, val completedNs: Long?, val measured: Boolean,
    val unresolved: Boolean, val avoid: List<TablePoint>, private val active: () -> Boolean,
) {
    fun valid(nowNs: Long) = active() && frame.valid(nowNs)
}

/**
 * 每个已定向的扫描尝试拥有一个实例。回访可借用已验明的六库六袋，不接收历史球。
 * 不在 UI 重建、短时重定位或每次取帧时创建。串行输入新观测，消费端只读快照。
 */
class ScanSurvey private constructor(
    private val key: ScanKey, private val table: TableSpec, private val returning: Boolean,
    private val completion: ScanCompletion,
) {
    private val balls = BallFusion(key,table)
    private val rails = mutableMapOf<RailId,Long>()
    private val pockets = mutableMapOf<PocketId,Long>()
    private val pending = mutableSetOf<TableZone>()
    private var alignedNs: Long? = null
    private var completedNs: Long? = null
    private var latest: SurveyFrame? = null
    private var closed = false

    init {
        if (returning) {
            for (rail in RailId.entries) rails[rail] = -1L
            for (pocket in PocketId.entries) pockets[pocket] = -1L
        }
    }

    fun report() = balls.report()

    fun current(frame: TrackedFrame, nowNs: Long): SurveyFrame? =
        latest?.takeIf { it.frame === frame && it.valid(nowNs) }

    /** 重新定位仅保留仍能证明静止的球与不变的静态记录。已消费的完成事件不能重播。 */
    fun realign() {
        latest = null
        alignedNs = null
        completedNs = null
    }

    fun stop() {
        realign()
        closed = true
        balls.invalidate()
    }

    fun observe(
        frame: TrackedFrame, nowNs: Long, info: FrameInfo, detected: List<BallObservation>,
        checked: Set<TableZone>, sharpness: Double, moved: Boolean = false, checks: ScanChecks? = null,
    ): ViewDecision {
        if (closed || checks != null && (checks.key != key || checks.info != info)) return ViewDecision.STALE
        val before = balls.report()
        val result = balls.offerTracked(frame,nowNs,info,detected,checked,sharpness,
            moved || checks?.stationary == false)
        if (result == ViewDecision.STALE) return result
        if (result == ViewDecision.MOVED) {
            stop()
            return result
        }
        if (alignedNs == null) alignedNs = nowNs
        val accepted = result == ViewDecision.ACCEPTED
        val report = balls.report()
        if (checks != null) {
            rails.keys.removeAll(checks.changedRails)
            pockets.keys.removeAll(checks.changedPockets)
            if (accepted) {
                for (id in checks.rails - checks.changedRails) {
                    if (id !in rails && railVisible(frame,id)) rails[id] = nowNs
                }
                for (id in checks.pockets - checks.changedPockets) {
                    if (id !in pockets && visible(frame,table.pockets.getValue(id).entry)) pockets[id] = nowNs
                }
                pending.removeAll { report.zoneViews.getValue(it) > before.zoneViews.getValue(it) }
            }
            pending += checks.blocked
        }
        val missing = report.revisit + pending
        val measured = checks?.measured == true
        val unresolved = checks?.unresolved != false ||
            result == ViewDecision.CONFLICT || result == ViewDecision.SYMMETRIC || result == ViewDecision.UNRELIABLE
        val eligible = measured && !unresolved && rails.size == RailId.entries.size &&
            pockets.size == PocketId.entries.size && missing.isEmpty() && !report.estimate.needsRescan &&
            !report.invalidated && report.evidence.none { it.locked } && table.issue(report.estimate.balls) == null
        // 原地停留不撤掉已有结果，但不能凭重复帧把未完成的局面推入完成。
        val ready = eligible && (accepted || result == ViewDecision.REPEATED && latest?.ready == true)
        if (!ready) completedNs = null
        else if (completion.consume()) completedNs = nowNs
        val avoid = report.estimate.balls.map { it.center } + detected.take(16).mapNotNull {
            frame.camera.ray(it.center).plane(table.ballDiameterMm/2)
        }
        latest = SurveyFrame(frame,report,returning,rails.toMap(),pockets.toMap(),missing,result,ready,
            requireNotNull(alignedNs),completedNs,measured,unresolved,avoid.distinct()) { !closed && latest?.frame === frame }
        return result
    }

    private fun visible(frame: TrackedFrame, at: TablePoint) =
        frame.camera.project(at.atHeight(.0))?.let(frame::owns) == true

    private fun railVisible(frame: TrackedFrame, id: RailId): Boolean {
        val a = table.pockets.getValue(id.from).entry
        val b = table.pockets.getValue(id.to).entry
        return (1..9).all { visible(frame,a + (b-a)*(it/10.0)) }
    }

    companion object {
        fun first(key: ScanKey, table: TableSpec, completion: ScanCompletion = ScanCompletion()) =
            ScanSurvey(key,table,false,completion)

        /** 仅接受已解方向、同一当前版的匹配结果。此时仍需逐帧重新验位和采球。 */
        fun returnVisit(
            key: ScanKey, table: TableSpec, match: RevisitResult, completion: ScanCompletion = ScanCompletion(),
        ): ScanSurvey {
            require(match.key == key && match.status == RevisitStatus.DISTINCT && match.direction?.mirrored == false)
            val memory = requireNotNull(match.distinct)
            val archived = requireNotNull(memory.shape.calibrationSpec(memory.revision))
            require(memory.shape.identifiable() && archived.revision == table.revision &&
                archived.widthMm == table.widthMm && archived.heightMm == table.heightMm &&
                archived.pockets == table.pockets)
            return ScanSurvey(key,table,true,completion)
        }
    }
}
