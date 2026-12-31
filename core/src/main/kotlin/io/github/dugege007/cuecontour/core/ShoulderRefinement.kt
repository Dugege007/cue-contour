package io.github.dugege007.cuecontour.core

import kotlin.math.*

enum class RefinementStep {
    RECORDED, REPEATED, STALE, HIDDEN, UNCERTAIN, LOCKED, SCALE, CLOTH, REALIGN, REPAIR,
    NEED_VIEW, INCONSISTENT, FROZEN, HOLDOUT, NO_GAIN, REGRESSION, REVIEW,
}

/** 每个位置只登记用过的方向。不保留取景帧、球位或光心。 */
data class ShoulderCoverage(val site: ShoulderSite, val sectors: Int) {
    init { require(sectors in 0..0xffffff) }
}

internal fun TraceSource.inspect(shape: TableShape): RefinementStep? = when {
    change == TableChange.REPAIR -> RefinementStep.REPAIR
    change == TableChange.CLOTH -> RefinementStep.CLOTH
    change == TableChange.RELOCATED -> RefinementStep.REALIGN
    sharpness < .75 || noiseMm !in .05.. .5 -> RefinementStep.UNCERTAIN
    abs(widthMm-shape.width.mm) > .8 || abs(lengthMm-shape.length.mm) > .8 -> RefinementStep.SCALE
    else -> null
}

/**
 * 由已核对的实桌身份、档案版和新验位共同开启。单次只调整一侧的切点和半径。
 * 原版先定位，拟合开始后不改变相机。留出观测没有写入拟合序列的接口。
 */
class ShoulderRefinement private constructor(
    private val key: ScanKey, private val base: TableMemory, val site: ShoulderSite,
    private val prior: Int,
) {
    private val fixed = base.shape
    private val old = requireNotNull(site.jaw(fixed))
    private val observations = mutableListOf<JawReading>()
    private var latest = -1L
    private var blocked: RefinementStep? = null
    private var frozen = false
    val views get() = observations.size

    fun observe(frame: TrackedFrame, trace: JawSurvey, nowNs: Long): RefinementStep {
        blocked?.let { return it }
        if (frozen) return RefinementStep.FROZEN
        if (trace.source.key != key || trace.source.info != frame.camera.info || trace.site != site ||
            !frame.matches(base,key,nowNs)) return RefinementStep.STALE
        if (frame.stampNs <= latest) return RefinementStep.REPEATED
        latest = frame.stampNs
        if (old.tangent.locked || old.radius.locked) return stop(RefinementStep.LOCKED)
        trace.source.inspect(fixed)?.let {
            return if (it == RefinementStep.UNCERTAIN) it else stop(it)
        }
        val direction = frame.eyeAngle() ?: return RefinementStep.UNCERTAIN
        if ((direction.sectorBit() and prior) != 0 ||
            observations.any { it.angle.similar(direction) }) return RefinementStep.REPEATED
        val dots = trace.local(frame,fixed) ?: return RefinementStep.HIDDEN
        val v = fitJaw(dots,trace.source,direction) ?: return RefinementStep.INCONSISTENT
        if (abs(v.tangent-old.tangent.mm) > 2.5 || abs(v.radius-old.radius.mm) > 2.5)
            return stop(RefinementStep.REPAIR)
        observations += v
        return RefinementStep.RECORDED
    }

    private fun stop(reason: RefinementStep): RefinementStep {
        blocked = reason
        return reason
    }

    class Fit internal constructor(val step: RefinementStep, val trial: ShoulderTrial? = null)

    /** 先冻结候选，再收取留出观测。失败不放宽上限，也不允许用核验数据重新调参。 */
    fun freeze(): Fit {
        blocked?.let { return Fit(it) }
        if (frozen) return Fit(RefinementStep.FROZEN)
        if (views < 2) return Fit(RefinementStep.NEED_VIEW)
        val medianT = observations.map { it.tangent }.median()
        val medianR = observations.map { it.radius }.median()
        val useful = observations.filter {
            max(abs(it.tangent-medianT),abs(it.radius-medianR)) <= max(.4,2.5*it.noise)
        }
        if (useful.size < 2 || useful.size*2 <= views) return Fit(RefinementStep.INCONSISTENT)
        // 孤立的大权重或成簇方向都不能主导一次更新。
        val medianWeight = useful.map { it.weight }.median()
        val weights = useful.map { a ->
            val diversity = useful.minOf { b -> if (a === b) PI else acos(cos(a.angle-b.angle).coerceIn(-1.0,1.0)) }
            min(a.weight,2*medianWeight)*min(1.0,diversity/(PI/3))
        }
        val noise = useful.maxOf { it.noise }
        fun updated(d: Dimension, read: (JawReading) -> Double): Dimension {
            val target = useful.indices.sumOf { read(useful[it])*weights[it] }/weights.sum()
            // 同侧两项分别判断。噪声内的浮动既不产生修订，也不把原有实测值降成拟合。
            if (abs(target-d.mm) <= noise) return d
            val mm = d.mm+(target-d.mm).coerceIn(-1.0,1.0)
            val spread = useful.maxOf { abs(read(it)-mm) }
            return Dimension(mm,Evidence.FIT,"shoulder-trace",max(noise,spread),useful.size,
                revision=d.revision+1)
        }
        val shape = try {
            site.withJaw(fixed,Shoulder(updated(old.tangent) { it.tangent },updated(old.radius) { it.radius }))
        } catch (_: IllegalArgumentException) { return Fit(stop(RefinementStep.REPAIR)) }
        if (!shape.identifiable()) return Fit(stop(RefinementStep.INCONSISTENT))
        frozen = true
        val sectors = useful.fold(prior) { mask, v -> mask or v.sector }
        return Fit(RefinementStep.FROZEN,ShoulderTrial(key,base,site,shape,
            ShoulderCoverage(site,sectors),useful.size,noise,latest,observations.map { it.angle }))
    }

    companion object {
        fun open(
            match: RevisitResult, frame: TrackedFrame, nowNs: Long, site: ShoulderSite,
            prior: ShoulderCoverage = ShoulderCoverage(site,0),
        ): ShoulderRefinement? {
            val identity = match.distinct ?: return null
            if (match.status != RevisitStatus.DISTINCT || match.direction?.mirrored != false ||
                match.key != frame.key || prior.site != site || !identity.shape.identifiable() ||
                !frame.matches(identity,frame.key,nowNs)) return null
            return ShoulderRefinement(frame.key,identity,site,prior.sectors)
        }
    }
}

internal fun TrackedFrame.matches(memory: TableMemory, source: ScanKey, nowNs: Long): Boolean {
    if (key != source || !valid(nowNs)) return false
    val saved = memory.shape.calibrationSpec(memory.revision) ?: return false
    return saved.revision == table.revision && saved.widthMm == table.widthMm &&
        saved.heightMm == table.heightMm && saved.pockets == table.pockets
}
