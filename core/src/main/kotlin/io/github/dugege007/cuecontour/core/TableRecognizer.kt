package io.github.dugege007.cuecontour.core

import kotlin.math.abs

/** 从本局初定的桌轴到已存桌轴。镜像只用于检错，不输出镜像配准。 */
enum class TableDirection(val flipX: Boolean, val flipY: Boolean) {
    SAME(false,false), TURNED(true,true), MIRROR_X(true,false), MIRROR_Y(false,true);

    val mirrored get() = flipX != flipY

    fun point(p: ModelPoint, table: TableSpec) = ModelPoint(
        if (flipX) table.widthMm-p.x else p.x, if (flipY) table.heightMm-p.y else p.y, p.z,
    )

    fun pocket(id: PocketId): PocketId {
        val p = id.anchor(1.0,1.0)
        val target = TablePoint(if (flipX) 1-p.xMm else p.xMm, if (flipY) 1-p.yMm else p.yMm)
        return PocketId.entries.single { it.anchor(1.0,1.0) == target }
    }

    internal fun site(s: RailSite): RailSite {
        val from = pocket(if (mirrored) s.rail.to else s.rail.from)
        val rail = RailId.entries.single { it.from == from }
        return RailSite(rail,if (mirrored) 4-s.quarter else s.quarter)
    }
}

/** 不参与认桌的名称、球局、历史顺序和旧位姿没有输入字段。 */
data class TableMemory(
    val id: String, val revision: String, val shape: TableShape, val marks: LandmarkSet?,
) {
    init { require(id.isNotBlank() && revision.isNotBlank() && revision.length <= 90) }
}

enum class RevisitStatus { NEW, MODEL_ONLY, NEED_VIEW, AMBIGUOUS, MIRROR, DISTINCT, EXPIRED, LIMIT }

class RevisitResult internal constructor(
    val status: RevisitStatus,
    val candidates: List<String> = emptyList(),
    val distinct: TableMemory? = null,
    val direction: TableDirection? = null,
    val matchingSites: Set<RailSite> = emptySet(),
    val key: ScanKey? = null,
    internal val marker: Any? = null,
    internal val adjacent: AdjacentReadings? = null,
)

/** 仅为本次两张相邻票保留量具读数。无原图、掩膜、旧姿态和球位。 */
internal class AdjacentReadings(first: LandmarkReader.View, last: LandmarkReader.View) {
    private val source = first.reader.table
    private val samples = first.samples
    private val checks = first.checks
    private val optics = first.fit.camera.optics
    private val current = last.fit.camera.optics
    private val currentChecks = last.checks

    fun verify(
        table: TableSpec, camera: PoseCamera, direction: TableDirection,
        nowNs: Long, lifetimeNs: Long, nearest: NearestTable, fitter: PoseFitter,
    ): Boolean {
        if (direction.mirrored || camera.optics != current || !nearest.timely(optics.info,nowNs) ||
            nowNs - optics.info.timestampNs !in 1..lifetimeNs ||
            optics.copy(info=optics.info.copy(timestampNs=current.info.timestampNs)) != current) return false
        // 只用相同的毫米基准。先前记录的点不能随匹配到的近似型号拉伸。
        if (source.widthMm != table.widthMm || source.heightMm != table.heightMm ||
            source.ballDiameterMm != table.ballDiameterMm) return false
        fun align(measurements: List<PoseAnchor>) = measurements.map {
            it.copy(at = direction.point(it.at,table))
        }
        return align(currentChecks).all { fitter.accepts(camera,it) } &&
            fitter.fit(table,optics,align(samples),align(checks)) != null
    }
}

/** 合成开发门槛。输出为复核线索，不授予实拍绑定、更新、识球或推荐权限。 */
class TableRecognizer(private val reader: LandmarkReader) {
    private data class Comparison(
        val memory: TableMemory, val direction: TableDirection, val score: Double, val matches: Set<RailSite>,
    )

    fun compare(
        catalog: List<TableMemory>, first: LandmarkReader.View?, current: LandmarkReader.View, nowNs: Long,
    ): RevisitResult {
        if (!reader.current(current,nowNs) || first != null && first.reader !== reader) {
            return RevisitResult(RevisitStatus.EXPIRED)
        }
        val candidates = mutableListOf<Pair<TableMemory,List<TableDirection>>>()
        for (entry in catalog) {
            val spec = entry.shape.calibrationSpec(entry.revision) ?: continue
            val seen = reader.table
            if (abs(seen.widthMm - spec.widthMm) > 3 || abs(seen.heightMm - spec.heightMm) > 3) continue
            val aligned = TableDirection.entries.filter { order ->
                seen.pockets.all { (id,p) -> abs(p.openingMm-spec.pockets.getValue(order.pocket(id)).openingMm) <= 2 }
            }
            if (aligned.isEmpty()) continue
            candidates += entry to aligned
            if (candidates.size > 12) return RevisitResult(RevisitStatus.LIMIT)
        }
        if (candidates.isEmpty()) return RevisitResult(RevisitStatus.NEW)
        val ids = candidates.map { it.first.id }
        if (ids.distinct().size != ids.size) return RevisitResult(RevisitStatus.AMBIGUOUS,ids.distinct())
        if (!reader.shape.identifiable() || candidates.none { it.first.marks != null && it.first.shape.identifiable() }) {
            return RevisitResult(RevisitStatus.MODEL_ONLY,ids)
        }
        val observed = first?.let { reader.combine(it,current,nowNs) }
            ?: return RevisitResult(RevisitStatus.NEED_VIEW,ids)
        val scores = mutableListOf<Comparison>()
        var missingAlternative = false
        for ((entry,orders) in candidates) {
            val known = entry.marks ?: continue
            if (!entry.shape.identifiable() ||
                abs(known.surface.heightMm - observed.surface.heightMm) > 1 ||
                abs(known.surface.centerSetbackMm - observed.surface.centerSetbackMm) > 1) continue
            for (order in orders) {
                val estimates = mutableMapOf<RailSite,Double>()
                for ((site,stamp) in observed.cells) {
                    val stored = known.cells[order.site(site)] ?: continue
                    val value = stored.compare(if (order.mirrored) stamp.reverse() else stamp) ?: continue
                    estimates[site] = value
                }
                // 另一端没有对应观测，不能按零分处理。否则缺少反向数据会制造虚假的唯一解。
                if (!LandmarkSet.dispersed(estimates.keys)) {
                    missingAlternative = true
                    continue
                }
                val good = estimates.filterValues { it >= .875 }.keys
                val score = good.size.toDouble() / estimates.size
                scores += Comparison(entry,order,score,good.toSet())
            }
        }
        scores.sortByDescending { it.score }
        val best = scores.firstOrNull()
        if (best == null || best.score < .8 || !LandmarkSet.dispersed(best.matches)) {
            return RevisitResult(RevisitStatus.MODEL_ONLY,ids)
        }
        if (scores.size > 1 && best.score - scores[1].score < .12) {
            return RevisitResult(RevisitStatus.AMBIGUOUS,ids)
        }
        if (missingAlternative) return RevisitResult(RevisitStatus.NEED_VIEW,ids)
        if (best.direction.mirrored) return RevisitResult(RevisitStatus.MIRROR,ids)
        val adjacent = if (current.ticket.previous === first.ticket.marker) AdjacentReadings(first,current) else null
        return RevisitResult(RevisitStatus.DISTINCT,ids,best.memory,best.direction,best.matches,
            reader.key,current.ticket.marker,adjacent)
    }
}

/** 人工选型与名义尺寸可做筛选。验证身份时要求独立量过尺度，并对每个袋肩都给出误差。 */
fun TableShape.identifiable(): Boolean {
    fun Dimension.measured() = source == Evidence.MEASURED && errorMm != null && errorMm <= 1.5
    fun Dimension.observed() = measured() || source == Evidence.FIT && views >= 2 &&
        errorMm != null && errorMm <= 1.0
    fun Shoulder?.known() = this != null && tangent.observed() && radius.observed()
    return width.measured() && length.measured() && RailId.entries.all { id ->
        val rail = rails[id]
        rail != null && rail.start.known() && rail.end.known()
    } && calibrationSpec("check") != null
}
