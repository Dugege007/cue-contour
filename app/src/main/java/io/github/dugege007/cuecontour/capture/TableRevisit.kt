package io.github.dugege007.cuecontour.capture

import io.github.dugege007.cuecontour.core.*
import io.github.dugege007.cuecontour.history.ArchivedTable
import io.github.dugege007.cuecontour.history.TableCatalog
import io.github.dugege007.cuecontour.history.TableUpdate

/** 按内沿基准量过的固定控制点。fraction 指此段的实测位置，不取图像上的等分点。 */
internal data class RailControl(val rail: RailId, val fraction: Double, val pixel: ImagePoint) {
    init { require(fraction in .0..1.0) }
}

/** 同一帧、同一临时桌轴下的两组观测。六袋数据只可用于验证，不能参与拟合。 */
internal class RevisitFrame(
    val ticket: TableDecision.Selected, val optics: CameraIntrinsics, val preview: PreviewTransform,
    controls: List<RailControl>, independent: Map<PocketId,ImagePoint>,
) {
    private val samples = controls.toList()
    private val mouths = independent.toMap()

    init {
        require(ticket.mask.info == optics.info && preview.info == optics.info)
    }

    fun points(spec: TableSpec, direction: TableDirection): List<PoseAnchor> = samples.map { mark ->
        val origin = spec.pockets.getValue(direction.pocket(mark.rail.from)).entry
        val end = spec.pockets.getValue(direction.pocket(mark.rail.to)).entry
        val point = origin + (end-origin)*mark.fraction
        PoseAnchor(optics.info,point.atHeight(.0),mark.pixel)
    }

    fun checks(spec: TableSpec, direction: TableDirection): List<PoseAnchor> = mouths.map { (id,pixel) ->
        PoseAnchor(optics.info,spec.pockets.getValue(direction.pocket(id)).entry.atHeight(.0),pixel)
    }
}

/**
 * 受控回访通路。索引由 IO 线程预读。所有观测在同一串行帧队列处理。
 * 不接管相机，不替用户选桌，不接受上一局球位。应用定格入口不提供独立测点。
 */
internal class TableRevisit(
    private val reader: LandmarkReader, private val catalog: TableCatalog,
    private val registration: PreviewRegistration, private val attemptActive: () -> Boolean,
    private val nowNs: () -> Long, private val completion: ScanCompletion = ScanCompletion(),
) {
    private val matcher = TableRecognizer(reader)
    private val entries = catalog.entries.map { item ->
        TableMemory(item.head.id,item.head.version,item.current.shape,item.current.landmarks)
    }
    private var first: LandmarkReader.View? = null
    private var pending: Finding? = null
    private var reviewing: Review? = null
    private var closed = false
    private fun active() = !closed && catalog.unreadable == 0 && catalog.current() && attemptActive()

    class Finding internal constructor(
        val result: RevisitResult, internal val measures: RevisitFrame, internal val view: LandmarkReader.View,
    )

    fun inspect(measures: RevisitFrame, photo: TablePhoto, fixed: Set<RailSite>): Finding? {
        if (!active() || reviewing != null) return null
        val spec = reader.table
        val view = reader.read(measures.ticket,nowNs(),photo,measures.optics,
            measures.points(spec,TableDirection.SAME),measures.checks(spec,TableDirection.SAME),fixed)
            ?: return null
        val result = matcher.compare(entries,first,view,nowNs())
        if (!active() || !reader.current(view,nowNs())) return null
        if (first == null && view.dispersed) first = view
        return Finding(result,measures,view).also { pending = it }
    }

    class InitialFit internal constructor(val seed: JawSeed, val priority: List<ShoulderSite>, val source: String)

    /** 只在用户选择作为新桌、第二视角仍有效且装配已独立核实后，给本帧的初扫计算一个起点。 */
    fun initialFit(
        finding: Finding, family: TableFamily, site: ShoulderSite, confirmedNew: Boolean,
    ): InitialFit? {
        if (!confirmedNew || !active() || pending !== finding ||
            finding.result.status !in setOf(RevisitStatus.NEW,RevisitStatus.MODEL_ONLY)) return null
        val firstView = first ?: return null
        if (!family.supports(reader.shape) || reader.combine(firstView,finding.view,nowNs()) == null) return null
        val jaw = site.jaw(reader.shape) ?: return null
        if (jaw.radius.locked || jaw.tangent.locked) return null
        val prior = catalog.families.verified(family) ?: return null
        val start = prior.parts[site]?.start ?: return null
        if (!active() || !reader.current(finding.view,nowNs())) return null
        return InitialFit(start,prior.priority,prior.version)
    }

    /** 用命中的原版重新解算，历史位姿和初筛解均不复用。不能据此更新档案。 */
    fun review(finding: Finding): Review? {
        if (!active() || pending !== finding || !reader.current(finding.view,nowNs())) return null
        val matched = finding.result.distinct ?: return null
        val direction = finding.result.direction ?: return null
        val entry = catalog.entries.singleOrNull {
            it.head.id == matched.id && it.head.version == matched.revision
        } ?: return null
        val spec = entry.current.forCalibration() ?: return null
        val current = TableSpec(spec.widthMm,spec.heightMm,reader.table.ballDiameterMm,spec.pockets,spec.revision)
        val opening = registration.begin(reader.key,current,finding.measures.ticket,nowNs(),
            sharesRecordingCamera=true,available=::active)
        val lease = (opening as? PreviewRegistration.Result.Open)?.lease ?: return null
        val extra = first?.let { LandmarkExtension.prepare(finding.result,it,finding.view,nowNs()) }
        val next = Review(entry,direction,lease,
            ScanSurvey.returnVisit(lease.key,lease.table,finding.result,completion),finding.result,extra)
        pending = null
        reviewing = next
        if (!next.register(finding.measures)) {
            close()
            return null
        }
        return next
    }

    inner class Review internal constructor(
        val entry: ArchivedTable, val direction: TableDirection,
        private val lease: PreviewRegistration.Lease, private val survey: ScanSurvey,
        private val identity: RevisitResult, private val extension: LandmarkExtension?,
    ) {
        private var latest = -1L

        internal fun register(m: RevisitFrame): Boolean {
            if (!active() || reviewing !== this || m.optics.info.timestampNs <= latest ||
                !reader.accepts(m.ticket,nowNs())) return false
            val pose = lease.solve(m.ticket,m.optics,m.points(lease.table,direction),
                m.checks(lease.table,direction),nowNs())
            val opening = identity.takeIf { latest < 0 }
            latest = m.optics.info.timestampNs
            lease.display(m.ticket,pose,m.preview,nowNs(),oriented=true,opening=opening)
            if (pose == null) survey.realign()
            return pose != null && active()
        }

        fun follow(m: RevisitFrame): TrackedFrame? =
            if (register(m)) lease.current(nowNs()) else null

        /** 配对验位已通过时可立即处理命中帧。换帧后仍按时间和目标撤销。 */
        fun registered(): TrackedFrame? = if (active() && reviewing === this) lease.current(nowNs()) else null

        /** 仍能证明同桌同局静止时仅撤画重新验位。局次、档案和本局已观察的球保持不变。 */
        fun realign() {
            survey.realign()
            lease.realign()
        }

        fun offer(
            frame: TrackedFrame, info: FrameInfo, detected: List<BallObservation>,
            checked: Set<TableZone>, sharpness: Double, moved: Boolean = false, checks: ScanChecks? = null,
        ): ViewDecision {
            if (!active() || lease.current(nowNs()) !== frame) return ViewDecision.STALE
            val result = survey.observe(frame,nowNs(),info,detected,checked,sharpness,moved,checks)
            if (result == ViewDecision.MOVED) close()
            return result
        }

        fun report(frame: TrackedFrame): FusionReport? =
            if (active() && lease.current(nowNs()) === frame) survey.report() else null

        fun progress(frame: TrackedFrame): SurveyFrame? =
            if (active() && lease.current(nowNs()) === frame) survey.current(frame,nowNs()) else null

        /** 量测、留出和采纳都要求同一目标处于有效验位状态。旧局的只读版本不随采纳改变。 */
        fun refine(frame: TrackedFrame, site: ShoulderSite): ShoulderRefinement? {
            if (!active() || lease.current(nowNs()) !== frame) return null
            val prior = entry.current.evidence.parts[site]?.coverage ?: ShoulderCoverage(site,0)
            return ShoulderRefinement.open(identity,frame,nowNs(),site,prior)
        }

        private fun current() = active() && reviewing === this && lease.current(nowNs()) != null

        fun propose(result: ShoulderEvaluation): TableUpdate? {
            val proposal = result.proposal ?: return null
            if (!current() || proposal.key != lease.key || proposal.base !== identity.distinct) return null
            return TableUpdate.measured(entry,proposal,::current)
        }

        fun extraDetails(
            frame: TrackedFrame, m: RevisitFrame, photo: TablePhoto, fixed: Set<RailSite>,
        ): TableUpdate? {
            if (extension == null || !current() || lease.current(nowNs()) !== frame ||
                frame.camera.info != m.optics.info) return null
            val spec = reader.table
            val view = reader.read(m.ticket,nowNs(),photo,m.optics,m.points(spec,TableDirection.SAME),
                m.checks(spec,TableDirection.SAME),fixed) ?: return null
            val proposal = extension.verify(view,nowNs()) ?: return null
            if (!current()) return null
            return TableUpdate.details(entry,proposal,::current)
        }

        internal fun stop() {
            survey.stop()
            lease.close()
        }
    }

    fun close() {
        closed = true
        reviewing?.stop()
        reviewing = null
        pending = null
        first = null
    }
}
