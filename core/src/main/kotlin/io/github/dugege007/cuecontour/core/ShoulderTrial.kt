package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** 留出的内沿点和同时由独立测量获取的球心。与求解相机的控制点分开。 */
data class RailCheck(val fraction: Double, val pixel: ImagePoint) {
    init { require(fraction in .1.. .9) }
}

data class BallCheck(val center: TablePoint, val pixel: ImagePoint)

class ShoulderHoldout(
    val local: JawSurvey, val neighbour: JawSurvey,
    edges: Map<RailId,RailCheck>, balls: List<BallCheck>,
) {
    val edges = edges.toMap()
    val balls = balls.toList()
}

/** 以毫米报告截面与球心。仅全桌重投影以原图像素报告。 */
data class ShapeErrors(
    val p95Mm: Double, val maxMm: Double, val neighbourMm: Double,
    val registrationPx: Double, val ballMm: Double,
) {
    init {
        require(listOf(p95Mm,maxMm,neighbourMm,registrationPx,ballMm).all { it.isFinite() && it >= 0 })
        require(p95Mm <= maxMm)
    }

    internal fun verdict(before: ShapeErrors, noise: Double): RefinementStep = when {
        maxMm > 1 || neighbourMm > 1 || registrationPx > 1.5 || ballMm > 2 ||
            maxMm > before.maxMm+.1 || neighbourMm > before.neighbourMm+.1 ||
            registrationPx > before.registrationPx+.1 || ballMm > before.ballMm+.1 -> RefinementStep.REGRESSION
        before.p95Mm-p95Mm <= max(.15,noise) -> RefinementStep.NO_GAIN
        else -> RefinementStep.REVIEW
    }
}

/** 可保存的测量摘要。留出帧和实桌全景不进入档案。 */
data class ShoulderComparison(
    val coverage: ShoulderCoverage, val views: Int, val noiseMm: Double,
    val before: ShapeErrors, val after: ShapeErrors,
) {
    init {
        require(views in 2..coverage.sectors.countOneBits() && noiseMm in .05..1.0)
        require(after.verdict(before,noiseMm) == RefinementStep.REVIEW)
    }
}

/** 此对象只允许展示与显式采纳，不能成为自动写入的输入。 */
class ShoulderProposal internal constructor(
    val base: TableMemory, val next: TableShape, val summary: ShoulderComparison, val key: ScanKey,
)

class ShoulderEvaluation internal constructor(
    val step: RefinementStep, val before: ShapeErrors? = null, val after: ShapeErrors? = null,
    val proposal: ShoulderProposal? = null,
)

class ShoulderTrial internal constructor(
    private val key: ScanKey, private val base: TableMemory, private val site: ShoulderSite,
    private val next: TableShape, private val coverage: ShoulderCoverage, private val views: Int, private val noise: Double,
    private val latest: Long, private val directions: List<Double>,
) {
    private var evaluated = false

    /** 完整的独立检验只做一次。缺视角可以另取，退化结果不能换一份真值重试。 */
    fun check(frame: TrackedFrame, data: ShoulderHoldout, nowNs: Long): ShoulderEvaluation {
        fun reason(step: RefinementStep) = ShoulderEvaluation(step)
        val src = data.local.source
        if (evaluated || !frame.matches(base,key,nowNs) || src.key != key || src.info != frame.camera.info ||
            data.neighbour.source != src || data.local.site != site || data.neighbour.site != site.neighbour ||
            frame.stampNs <= latest) return reason(RefinementStep.STALE)
        src.inspect(base.shape)?.let {
            if (it != RefinementStep.UNCERTAIN) evaluated = true
            return reason(it)
        }
        val angle = frame.eyeAngle() ?: return reason(RefinementStep.HOLDOUT)
        if (directions.any { it.similar(angle) } || coverage.sectors and angle.sectorBit() != 0 ||
            data.edges.keys != RailId.entries.toSet() || data.balls.size !in 1..16)
            return reason(RefinementStep.HOLDOUT)
        val own = data.local.local(frame,base.shape) ?: return reason(RefinementStep.HIDDEN)
        val near = data.neighbour.local(frame,base.shape) ?: return reason(RefinementStep.HIDDEN)
        val before = errors(frame,data,own,near,base.shape) ?: return reason(RefinementStep.HOLDOUT)
        val after = errors(frame,data,own,near,next) ?: return reason(RefinementStep.HOLDOUT)
        evaluated = true
        val limit = max(noise,src.noiseMm)
        val result = after.verdict(before,limit)
        if (result != RefinementStep.REVIEW) return ShoulderEvaluation(result,before,after)
        val summary = ShoulderComparison(coverage,views,limit,before,after)
        return ShoulderEvaluation(result,before,after,ShoulderProposal(base,next,summary,key))
    }

    private fun errors(
        frame: TrackedFrame, data: ShoulderHoldout, own: List<LocalDot>, near: List<LocalDot>, shape: TableShape,
    ): ShapeErrors? {
        fun residuals(locals: List<LocalDot>, part: ShoulderSite): List<Double> {
            val jaw = requireNotNull(part.jaw(shape))
            return locals.map { it.error(jaw.tangent.mm,jaw.radius.mm) }.sorted()
        }
        val e = residuals(own,site)
        val n = residuals(near,site.neighbour)
        val registration = data.edges.maxOf { (id,check) ->
            if (!frame.owns(check.pixel)) return null
            val axis = RailAxis(id,shape.width.mm,shape.length.mm)
            val point = axis.at(axis.length*check.fraction,.0).atHeight(.0)
            val p = frame.camera.project(point) ?: return null
            hypot(p.xPx-check.pixel.xPx,p.yPx-check.pixel.yPx)
        }
        val balls = data.balls.maxOf { b ->
            if (!frame.owns(b.pixel) || b.center.xMm !in .0..shape.width.mm ||
                b.center.yMm !in .0..shape.length.mm) return null
            val located = frame.camera.ray(b.pixel).plane(frame.table.ballDiameterMm/2) ?: return null
            located.distanceTo(b.center)
        }
        return ShapeErrors(e[ceil(e.size*.95).toInt()-1],e.last(),n.last(),registration,balls)
    }
}
