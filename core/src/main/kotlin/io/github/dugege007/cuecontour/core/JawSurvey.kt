package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** 一处袋肩，沿顺时针库段的起点或终点。弧长、半径和切点不能从对侧复制。 */
data class ShoulderSite(val rail: RailId, val start: Boolean) {
    val pocket get() = if (start) rail.from else rail.to
    val neighbour get() = ShoulderSite(RailId.entries.single {
        if (start) it.to == pocket else it.from == pocket
    },!start)

    fun jaw(shape: TableShape): Shoulder? = shape.rails[rail]?.let { if (start) it.start else it.end }

    fun withJaw(shape: TableShape, next: Shoulder): TableShape {
        val old = shape.rails.getValue(rail)
        val changed = if (start) old.copy(start=next) else old.copy(end=next)
        return TableShape(shape.width,shape.length,shape.ball,shape.rails+(rail to changed),shape.slate)
    }

    /** 从直库的切点向袋内量角，0 到 π/2。 */
    fun point(shape: TableShape, radians: Double): ModelPoint {
        require(radians in .0..PI/2)
        val jaw = requireNotNull(jaw(shape))
        val axis = RailAxis(rail,shape.width.mm,shape.length.mm)
        val u = jaw.tangent.mm - jaw.radius.mm*sin(radians)
        val s = jaw.radius.mm*(1-cos(radians))
        return axis.at(if (start) u else axis.length-u,s).atHeight(shape.rails.getValue(rail).height.mm)
    }
}

/** 角度由标尺独立给出。像点来自已去畸变原图，不能以旧候选的投影充当观察值。 */
data class ShoulderDot(val radians: Double, val pixel: ImagePoint) {
    init { require(radians in .0..PI/2) }
}

enum class TableChange { NONE, CLOTH, RELOCATED, REPAIR }

/** 宽和长是本次独立量取的内沿，球径不用于判断是否为同一实桌。 */
data class TraceSource(
    val key: ScanKey, val info: FrameInfo, val widthMm: Double, val lengthMm: Double,
    val noiseMm: Double, val sharpness: Double, val change: TableChange = TableChange.NONE,
) {
    init {
        require(widthMm.isFinite() && lengthMm.isFinite() && noiseMm.isFinite() && noiseMm >= 0)
        require(sharpness in .0..1.0)
    }
}

class JawSurvey(val source: TraceSource, val site: ShoulderSite, points: List<ShoulderDot>) {
    val points = points.toList()
}

internal data class LocalDot(val radians: Double, val u: Double, val s: Double) {
    fun error(tangent: Double, radius: Double) =
        hypot(u-tangent+radius*sin(radians),s-radius*(1-cos(radians)))
}

internal data class JawReading(
    val angle: Double, val sector: Int, val tangent: Double, val radius: Double,
    val weight: Double, val noise: Double,
)

internal fun Double.sectorBit() = 1 shl floor((this+PI)*12/PI).toInt().mod(24)
internal fun Double.similar(angle: Double) = cos(this-angle) > cos(25*PI/180) + 1e-10

internal fun TrackedFrame.eyeAngle(): Double? {
    val x = camera.eye.x-table.widthMm/2
    val y = camera.eye.y-table.heightMm/2
    return if (hypot(x,y) < table.widthMm/4) null else atan2(y,x)
}

/** 固定旧尺度与已测的库鼻高度，独立求角度站的毫米坐标。 */
internal fun JawSurvey.local(frame: TrackedFrame, shape: TableShape): List<LocalDot>? {
    if (source.info != frame.camera.info || source.key != frame.key || points.size !in 9..128) return null
    val h = shape.rails[site.rail]?.height ?: return null
    if (h.source != Evidence.MEASURED || h.errorMm == null || h.errorMm > .5) return null
    if (points.first().radians > .08 || points.last().radians < PI/2-.08 ||
        points.zipWithNext().any { (a,b) -> b.radians-a.radians !in .001.. .36 }) return null
    val axis = RailAxis(site.rail,shape.width.mm,shape.length.mm)
    return points.map { dot ->
        if (!frame.owns(dot.pixel)) return null
        val p = frame.camera.ray(dot.pixel).plane(h.mm) ?: return null
        val v = axis.local(p)
        LocalDot(dot.radians,if (site.start) v.x else axis.length-v.x,v.y)
    }
}

/** 已知各角度下的 u=t-r sin(a)、s=r(1-cos(a))。联合估计 t 和 r，剔除孤立坏点后再拟合。 */
internal fun fitJaw(dots: List<LocalDot>, source: TraceSource, angle: Double): JawReading? {
    fun estimate(data: List<LocalDot>): Pair<Double,Double>? {
        val u = data.map { it.u }.average()
        val sinA = data.map { sin(it.radians) }.average()
        var projection = .0
        var norm = .0
        for (p in data) {
            val x = sinA-sin(p.radians)
            val y = 1-cos(p.radians)
            projection += x*(p.u-u)+y*p.s
            norm += x*x+y*y
        }
        if (norm < 1e-6) return null
        val radius = projection/norm
        val tangent = u+radius*sinA
        if (radius !in 5.0..70.0 || tangent-radius !in 12.0..95.0) return null
        return tangent to radius
    }
    val radii = dots.filter { it.radians > .62 }.map { it.s/(1-cos(it.radians)) }.sorted()
    if (radii.size < 3) return null
    val r = radii[radii.size/2]
    val t = dots.map { it.u+r*sin(it.radians) }.sorted()[dots.size/2]
    val cutoff = max(.35,4*source.noiseMm)
    val good = dots.filter { it.error(t,r) <= cutoff }
    if (good.size < maxOf(8,ceil(.8*dots.size).toInt()) || good.first().radians > .24 ||
        good.last().radians < 1.33) return null
    val (tangent,radius) = estimate(good) ?: return null
    val residual = sqrt(good.map { it.error(tangent,radius).pow(2) }.average())
    if (residual > max(.25,source.noiseMm*2)) return null
    val noise = max(source.noiseMm,residual)
    return JawReading(angle,angle.sectorBit(),tangent,radius,source.sharpness/(noise*noise),noise)
}
