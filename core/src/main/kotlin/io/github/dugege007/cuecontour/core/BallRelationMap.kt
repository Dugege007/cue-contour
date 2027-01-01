package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** 试验桌型的直库法向净距。来源时刻与不确定度随历史一同保留，不把球心距当净距。 */
data class RailClearance(val side: Int, val gapMm: Double, val allowanceMm: Double, val measuredNs: Long)

data class BallTrack(
    val key: Long, val quality: Double, val observedNs: Long, val anchorNs: Long,
    val clearance: RailClearance?, val recovered: Boolean, val direction: Vec3? = null,
)

data class FrameContinuity(
    val local: Boolean, val usedTurn: Boolean, val version: Long, val rejected: Int,
    val relations: List<BallRelation>, val applied: Int, val reason: String,
)

data class BallRelation(
    val first: Long, val second: Long, val distanceMm: Double, val weight: Double,
    val sources: List<Long>,
)

/**
 * 有界的球间相对约束。只量同一曝光中两颗球的距离，不以相机平移当球在滚动。
 * 约束不会给整桌位姿投票。独立定位回来时才在相同桌轴上修正组内距离。
 */
internal class BallRelationMap(private val table: TableSpec) {
    private val diameter = table.ballDiameterMm
    private val cushions = runCatching { TableGeometry(table,"preview").cushions }.getOrDefault(emptyList())
    private data class Sample(val distance: Double, val radius: Double, val weight: Double, val stamp: Long)
    private val pairs = mutableMapOf<Pair<Long,Long>,MutableList<Sample>>()
    var version = 0L
        private set

    fun clearance(evidence: BallEvidence, timeNs: Long, radiusPx: Double): RailClearance? {
        if (evidence.views < 2 || evidence.spreadMm > .22*diameter || radiusPx < 5) return null
        val p = evidence.ball.center
        val margin = max(8.0,evidence.spreadMm+diameter/radiusPx)
        if (table.pockets.values.any { p.distanceTo(it.entry) < it.openingMm*.5+1.35*diameter }) return null
        return cushions.mapIndexedNotNull { i,side ->
            val v = side.b-side.a
            val t = (p-side.a).dot(v.unit)
            if (t !in diameter..v.length-diameter) return@mapIndexedNotNull null
            val gap = abs((p-side.a).cross(v.unit))-diameter*.5
            if (gap !in -margin..diameter*5) return@mapIndexedNotNull null
            RailClearance(i,max(.0,gap),margin,timeNs)
        }.minByOrNull { it.gapMm }
    }

    fun retain(ids: Set<Long>) {
        if (pairs.keys.removeAll { it.first !in ids || it.second !in ids }) version++
    }

    class Observation(
        val key: Long, val outline: BallOutline, val anchor: TablePoint, val anchorRadius: Double,
    )

    fun record(
        k: CameraIntrinsics, up: Vec3?, observed: List<Observation>,
        independent: ((Long,Long) -> PoseCamera?)? = null,
    ): Int {
        val clean = observed.filter {
            val o = it.outline
            o.radius >= max(10.5,it.anchorRadius*1.24) && o.residualPx <= .07*o.radius+.45 && o.quality >= .59
        }.sortedBy { it.key }
        var count = 0
        var fits = 0
        for ((i,a) in clean.withIndex()) for (j in i+1 until clean.size) {
            val b = clean[j]
            val before = a.anchor.distanceTo(b.anchor)
            if (before !in .84*diameter..6*diameter) continue
            val ra = a.outline.radius
            val rb = b.outline.radius
            val low = min(ra,rb)
            fun ray(p: ImagePoint): Vec3 {
                val uv = k.normalized(p)
                return Vec3(uv.x,uv.y,1.0)
            }
            val x = ray(a.outline.point)
            val y = ray(b.outline.point)
            val f = (k.fxPx+k.fyPx)*.5
            fun depth(r: Double) = .5*diameter*hypot(f/r,1.0)
            val za = depth(ra)
            val zb = depth(rb)
            val distance: Double
            // 优先从另外至少五颗分散的球求临时相机。两颗量测球都不能参与本次估计。
            val pose = if (independent != null && fits < 5) {
                fits++
                independent(a.key,b.key)
            } else null
            if (pose != null) {
                val pa = pose.ray(a.outline.point).plane(.5*diameter) ?: continue
                val pb = pose.ray(b.outline.point).plane(.5*diameter) ?: continue
                if (max(pa.distanceTo(a.anchor),pb.distanceTo(b.anchor)) > diameter*.30) continue
                distance = pa.distanceTo(pb)
            } else if (up != null) {
                val ca = -x.dot(up)
                val cb = -y.dot(up)
                if (min(ca,cb) < .20) continue
                val ha = ca*za
                val hb = cb*zb
                if (abs(ha-hb) > min(ha,hb)*(.04+1.0/low)) continue
                distance = (x*(1/ca)-y*(1/cb)).length*((ha+hb)*.5)
            } else {
                // 无重力时只采用几乎等深且横向分离充分的球。绝不由近似半径恢复整桌尺度。
                if (abs(za-zb) > min(before*.22,max(za,zb)*.045)) continue
                distance = (x-y).length*((za+zb)*.5)
            }
            if (distance !in .965*diameter..6*diameter || abs(distance-before) > diameter*.255) continue
            val list = pairs.getOrPut(a.key to b.key) { mutableListOf() }
            val weight = min(a.outline.quality,b.outline.quality)*min(2.0,low/15)*
                (if (pose != null) 1.12 else if (up == null) .62 else 1.0)
            // 同一尺度、同一路径的回扫只替换明显更好的一次，重复帧不能让权重无限增加。
            val old = list.indexOfFirst { abs(ln(it.radius/low)) < .125 }
            if (old >= 0 && weight <= list[old].weight*1.22) continue
            val sample = Sample(max(diameter,distance),low,weight,k.info.timestampNs)
            if (old >= 0) list[old] = sample else {
                if (list.size == 4) {
                    val weakest = list.minBy { it.weight }
                    if (weakest.weight >= weight) continue
                    list.remove(weakest)
                }
                list.add(sample)
            }
            count++
            version++
        }
        return count
    }

    fun evidence(): List<BallRelation> = pairs.mapNotNull { (key,readings) ->
        if (readings.size < 2) return@mapNotNull null
        val median = readings.map { it.distance }.median()
        val usable = readings.filter { abs(it.distance-median) <= diameter*.095 }
        if (usable.size < 2 || usable.size*2 <= readings.size) return@mapNotNull null
        val total = usable.sumOf { it.weight }
        BallRelation(key.first,key.second,usable.sumOf { it.distance*it.weight }/total,min(2.0,total),
            usable.map { it.stamp })
    }

    /** 同一对称位移施加在两颗球上，保留组心。每次从独立远景出发，不对上次输出反复累加。 */
    fun correct(anchors: Map<Long,TablePoint>, constraints: List<BallRelation>): Map<Long,TablePoint> {
        if (constraints.isEmpty()) return emptyMap()
        val offsets = mutableMapOf<Long,Vec>()
        val weights = mutableMapOf<Long,Double>()
        fun add(id: Long, delta: Vec, weight: Double) {
            offsets[id] = (offsets[id] ?: Vec(.0,.0))+delta*weight
            weights[id] = (weights[id] ?: .0)+weight
        }
        for (pair in constraints) {
            val first = anchors[pair.first] ?: continue
            val second = anchors[pair.second] ?: continue
            val original = second-first
            val gap = original.length-pair.distanceMm
            if (abs(gap) > diameter*.25 || original.length < diameter*.80 || abs(gap) < .1) continue
            val v = original.unit*(gap*.5)
            val w = pair.weight/(1+(gap/(.19*diameter)).pow(2))
            add(pair.first,v,w)
            add(pair.second,v*(-1.0),w)
        }
        val adjusted = offsets.mapValues { (id,v) -> anchors.getValue(id)+v*(1/(.56+weights.getValue(id))) }
        for ((key,p) in adjusted) {
            val r = diameter*.5
            if (p.xMm !in r..table.widthMm-r || p.yMm !in r..table.heightMm-r) return emptyMap()
            for ((other,base) in anchors) {
                if (key != other && p.distanceTo(adjusted[other] ?: base) < .99*diameter) return emptyMap()
            }
        }
        return adjusted
    }
}
