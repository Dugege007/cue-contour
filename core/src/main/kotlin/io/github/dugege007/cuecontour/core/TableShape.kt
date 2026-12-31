package io.github.dugege007.cuecontour.core

import kotlin.math.*

enum class Evidence { TEMPLATE, MANUAL, FIT, MEASURED }

/** 单个毫米值的来源。未观测的部件留空，不能以零误差或镜像代填。 */
data class Dimension(
    val mm: Double,
    val source: Evidence,
    val reference: String,
    val errorMm: Double? = null,
    val views: Int = 0,
    val locked: Boolean = false,
    val revision: Int = 1,
) {
    init {
        require(mm.isFinite() && mm > 0 && reference.isNotBlank() && reference.length <= 120)
        require(errorMm == null || (errorMm.isFinite() && errorMm >= 0))
        require(views >= 0 && revision > 0)
        require(source != Evidence.MEASURED || errorMm != null)
    }
}

/** 从桌顶左角沿内沿顺时针。每条库的两端单独拟合，不能按袋名强制对称。 */
enum class RailId(val from: PocketId, val to: PocketId) {
    TOP(PocketId.TOP_LEFT, PocketId.TOP_RIGHT),
    RIGHT_TOP(PocketId.TOP_RIGHT, PocketId.MIDDLE_RIGHT),
    RIGHT_BOTTOM(PocketId.MIDDLE_RIGHT, PocketId.BOTTOM_RIGHT),
    BOTTOM(PocketId.BOTTOM_RIGHT, PocketId.BOTTOM_LEFT),
    LEFT_BOTTOM(PocketId.BOTTOM_LEFT, PocketId.MIDDLE_LEFT),
    LEFT_TOP(PocketId.MIDDLE_LEFT, PocketId.TOP_LEFT),
}

data class Shoulder(val tangent: Dimension, val radius: Dimension) {
    init {
        require(radius.mm in 5.0..70.0 && tangent.mm - radius.mm in 12.0..95.0)
    }
}

data class RailShape(val height: Dimension, val start: Shoulder?, val end: Shoulder?) {
    init { require(height.mm in 15.0..60.0) }
}

/** 石板外沿与切口参数独立于台布与胶边。 */
data class SlateShape(
    val width: Dimension,
    val length: Dimension,
    val thickness: Dimension,
    val sideChord: Dimension,
    val sideDepth: Dimension,
    val cornerRadius: Dimension,
    val cornerDiagonal: Dimension,
) {
    init {
        require(thickness.mm in 10.0..100.0 && sideChord.mm in 70.0..200.0)
        require(sideDepth.mm in 10.0..sideChord.mm * .45)
        require(cornerRadius.mm in 20.0..95.0)
        require(cornerDiagonal.mm > cornerRadius.mm && cornerDiagonal.mm < 2 * cornerRadius.mm)
    }
}

data class ModelPoint(val x: Double, val y: Double, val z: Double) {
    init { require(x.isFinite() && y.isFinite() && z.isFinite()) }
}

/** 输入坐标须已定向。中心米制 Y 向桌顶，内沿毫米制 Y 向桌底，二者高度都向上。 */
enum class ModelSpace {
    CENTER_METRES, TABLE_MM;

    fun toTable(p: ModelPoint, widthMm: Double, lengthMm: Double) = when (this) {
        CENTER_METRES -> ModelPoint(widthMm / 2 + p.x * 1000, lengthMm / 2 - p.y * 1000, p.z * 1000)
        TABLE_MM -> p
    }

    fun fromTable(p: ModelPoint, widthMm: Double, lengthMm: Double) = when (this) {
        CENTER_METRES -> ModelPoint((p.x - widthMm / 2) / 1000, (lengthMm / 2 - p.y) / 1000, p.z / 1000)
        TABLE_MM -> p
    }
}

internal fun PocketId.anchor(w: Double, l: Double) = when (this) {
    PocketId.TOP_LEFT -> TablePoint(.0, .0)
    PocketId.TOP_RIGHT -> TablePoint(w, .0)
    PocketId.MIDDLE_LEFT -> TablePoint(.0, l / 2)
    PocketId.MIDDLE_RIGHT -> TablePoint(w, l / 2)
    PocketId.BOTTOM_LEFT -> TablePoint(.0, l)
    PocketId.BOTTOM_RIGHT -> TablePoint(w, l)
}

internal class RailAxis(id: RailId, w: Double, l: Double) {
    val origin = id.from.anchor(w, l)
    private val edge = id.to.anchor(w, l) - origin
    val length = edge.length
    val along = edge.unit
    val inward = along.right
    fun at(u: Double, setback: Double) = origin + along * u - inward * setback
    fun local(p: TablePoint) = Vec((p - origin).dot(along), -(p - origin).dot(inward))
}

/** 研究样件的独立圆肩截面。仅供测量、再生和预览，不注册为已核准的推荐桌型。 */
class TableShape(
    val width: Dimension,
    val length: Dimension,
    val ball: Dimension?,
    rails: Map<RailId, RailShape>,
    val slate: SlateShape? = null,
) {
    val rails = rails.toMap()

    init {
        require(width.mm in 900.0..2000.0 && length.mm in 1800.0..4000.0)
        require(length.mm / width.mm in 1.7..2.3)
        require(ball == null || ball.mm in 40.0..70.0)
        if (slate != null) {
            require(slate.width.mm - width.mm in 0.0..300.0 && slate.length.mm - length.mm in 0.0..300.0)
        }
        for ((id, rail) in rails) {
            if (rail.start == null || rail.end == null) continue
            val axis = RailAxis(id, width.mm, length.mm)
            require(axis.length - rail.start.tangent.mm - rail.end.tangent.mm > 100)
        }
    }

    fun anchor(id: PocketId) = id.anchor(width.mm, length.mm)
    val ballCenterHeightMm get() = ball?.mm?.div(2)

    /** 只给四点辅助提供一份自足的未核准配置。不能继承同名练习桌的推荐资格。 */
    fun calibrationSpec(revision: String): TableSpec? {
        require(revision.isNotBlank() && revision.length <= 90)
        val diameter = ball?.mm ?: return null
        val openings = mutableMapOf<PocketId, Pocket>()
        for (id in PocketId.entries) {
            val a = rails[RailId.entries.single { it.from == id }]?.start ?: return null
            val b = rails[RailId.entries.single { it.to == id }]?.end ?: return null
            val r = a.radius.mm + b.radius.mm
            val gap = if (id == PocketId.MIDDLE_LEFT || id == PocketId.MIDDLE_RIGHT) {
                a.tangent.mm + b.tangent.mm - r
            } else (a.tangent.mm + b.tangent.mm + r) / sqrt(2.0) - r
            if (gap <= diameter || gap > 150.0) return null
            openings[id] = Pocket(anchor(id), gap)
        }
        return TableSpec(width.mm, length.mm, diameter, openings, "local-$revision")
    }

    fun changedRails(previous: TableShape): Set<RailId> = RailId.entries.filterTo(mutableSetOf()) {
        width != previous.width || length != previous.length || rails[it] != previous.rails[it]
    }

    /** 有符号间隙只对当前截面有意义。中心轨迹在这里按球半径偏置一次。 */
    fun clearanceMm(center: TablePoint): Double? {
        val offset = ballCenterHeightMm ?: return null
        if (rails.size != RailId.entries.size) return null
        var closest = Double.POSITIVE_INFINITY
        for ((id, rail) in rails) {
            val a = rail.start ?: return null
            val b = rail.end ?: return null
            val axis = RailAxis(id, width.mm, length.mm)
            val p = axis.local(center)
            val foot = p.x.coerceIn(a.tangent.mm, axis.length - b.tangent.mm)
            closest = min(closest, hypot(p.x - foot, p.y))
            for ((jaw, u) in listOf(a to p.x, b to (axis.length - p.x))) {
                val r = jaw.radius.mm
                val phi = atan2(jaw.tangent.mm - u, r - p.y).coerceIn(0.0, PI / 2)
                closest = min(closest, hypot(u - jaw.tangent.mm + r * sin(phi), p.y - r * (1 - cos(phi))))
            }
        }
        return closest - offset
    }

    companion object {
        /** 从带明确假设的九尺样件直接生成。没有观测的袋肩不得升级为实测。 */
        fun template(table: TableSpec, radiusMm: Double = 29.0, noseHeightMm: Double = 35.0): TableShape {
            fun value(mm: Double) = Dimension(mm, Evidence.TEMPLATE, table.revision)
            fun jaw(id: PocketId): Shoulder {
                val pocket = table.pockets.getValue(id)
                require(pocket.entry == id.anchor(table.widthMm, table.heightMm))
                val middle = id == PocketId.MIDDLE_LEFT || id == PocketId.MIDDLE_RIGHT
                val tangent = if (middle) pocket.openingMm / 2 + radiusMm
                    else (pocket.openingMm + 2 * radiusMm) / sqrt(2.0) - radiusMm
                return Shoulder(value(tangent), value(radiusMm))
            }
            return TableShape(value(table.widthMm), value(table.heightMm), value(table.ballDiameterMm),
                RailId.entries.associateWith { RailShape(value(noseHeightMm), jaw(it.from), jaw(it.to)) })
        }
    }
}
