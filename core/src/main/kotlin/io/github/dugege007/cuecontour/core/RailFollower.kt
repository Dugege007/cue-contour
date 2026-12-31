package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** 连续画面中的四条接缝。只能提供几何初值，不能当成定向或独立验位结果。 */
data class RailEstimate(
    val camera: PoseCamera, val samples: Int, val checks: Int, val checkMedianPx: Double, val checkP95Px: Double,
    val rejectedChecks: Int,
)

/**
 * 已明确接缝外退量、高度与本机内参的单桌试验。每次先隔离目标。
 * 没有新图或任何一整边无可靠像素时放弃，不得回放上一帧的姿态。
 */
class RailFollower(
    private val nearest: NearestTable, private val key: ScanKey, private val table: TableSpec,
    private val band: RailBand, private val lifetimeNs: Long,
) {
    init { require(lifetimeNs > 0) }

    private val rim = with(band) {
        val a = -setbackMm
        val x = table.widthMm + setbackMm
        val y = table.heightMm + setbackMm
        listOf(TablePoint(a,a),TablePoint(x,a),TablePoint(x,y),TablePoint(a,y))
    }
    private var previous: PoseCamera? = null
    private var latest = -1L

    fun reset() { previous = null }

    fun follow(
        context: ScanKey, selected: TableDecision.Selected, nowNs: Long, source: TablePhoto,
        k: CameraIntrinsics, start: CameraCalibration? = null,
    ): RailEstimate? {
        if (key != context || selected.epoch != key.targetEpoch || !nearest.accepts(selected, nowNs)) return null
        val info = selected.mask.info
        if (info.timestampNs <= latest) return null
        val old = previous
        latest = info.timestampNs
        reset()
        if (info != k.info || nowNs - latest !in 0..lifetimeNs) return null
        val photo = nearest.isolate(selected, nowNs, source) ?: return null
        val matches = ClothAssist.clothMatcher(photo) ?: return null
        var camera = if (start != null) {
            if (start.info != info || !table.sameGeometry(start.table)) return null
            val anchors = listOf(PocketId.TOP_LEFT,PocketId.TOP_RIGHT,PocketId.BOTTOM_RIGHT,PocketId.BOTTOM_LEFT).map {
                val p = table.pockets.getValue(it).entry
                val pixel = start.project(p)
                if (!selected.mask.contains(pixel)) return null
                PoseAnchor(info, p.atHeight(.0), pixel)
            }
            PoseFitter(3.0).initial(table,k,anchors) ?: return null
        } else {
            if (old == null || latest - old.info.timestampNs > lifetimeNs ||
                k.copy(info = old.info) != old.optics) return null
            PoseCamera.known(k, old.eye, old.right, old.down)
        }
        val search = (max(info.widthPx,info.heightPx) / 32).coerceIn(14,90)
        var sampleCount = 0
        repeat(4) { pass ->
            val update = PoseFitter.Update(camera)
            sampleCount = 0
            for (i in rim.indices) {
                val span = if (pass == 0) search else max(9,search/3)
                val edge = measurements(photo,camera,i,span,false,matches) ?: return null
                for (hit in edge) update.add(hit.position, hit.normal, hit.offset)
                sampleCount += edge.size
            }
            camera = update.solve() ?: return null
            if (camera.eye.z <= table.ballDiameterMm || camera.forward.z >= 0) return null
        }
        val errors = mutableListOf<Double>()
        var rejected = 0
        for (i in rim.indices) {
            val held = measurements(photo,camera,i,max(9,search/3),true,matches) ?: return null
            val values = held.map { abs(it.offset) }
            if (values.median() > 2) return null
            // 按边独立复核，另外三边不能抵消当前边的失败。局部异物只使该段失去支持。
            val supported = held.filter { abs(it.offset) <= 3 }
            if (supported.size < max(3, ceil(held.size * .7).toInt()) ||
                supported.last().fraction - supported.first().fraction < .16) return null
            rejected += held.size - supported.size
            errors += values
        }
        errors.sort()
        val p95 = errors[ceil(.95 * errors.size).toInt() - 1]
        previous = camera
        return RailEstimate(camera,sampleCount,errors.size,errors.median(),p95,rejected)
    }

    private data class Hit(val position: ModelPoint, val normal: Vec, val fraction: Double, val offset: Double)

    private fun measurements(
        photo: TablePhoto, camera: PoseCamera, edge: Int, span: Int, held: Boolean,
        matches: (Int) -> Boolean,
    ): List<Hit>? {
        val a = rim[edge]
        val b = rim[(edge+1)%4]
        val z = band.heightMm
        val left = camera.project(a.atHeight(z)) ?: return null
        val right = camera.project(b.atHeight(z)) ?: return null
        val along = Vec(right.xPx - left.xPx, right.yPx - left.yPx)
        if (along.length < 48) return null
        val normal = along.unit.right
        val hits = mutableListOf<Hit>()
        // 等毫米采样会把远端很短的反光段放大到近半数观测。先留出角袋，再按像素等距取样。
        val za = camera.cameraPoint(a.atHeight(z)).z
        val zb = camera.cameraPoint(b.atHeight(z)).z
        fun screen(t: Double) = t * zb / ((1-t)*za + t*zb)
        val first = screen(6.0/64)
        val step = (screen(58.0/64)-first) / 52
        for (i in 6..58) {
            if ((i % 4 == 0) != held) continue
            val x = first + (i-6)*step
            val t = x * za / ((1-x)*zb + x*za)
            if (edge % 2 == 1 && abs(t - .5) <= .0625) continue
            val p = (a + (b - a) * t).atHeight(z)
            val pivot = camera.project(p) ?: continue
            val offset = detect(photo,pivot,normal,span,matches) ?: continue
            hits += Hit(p,normal,x,offset)
        }
        if (held) return hits.takeIf { it.size >= 3 && it.last().fraction - it.first().fraction >= .16 }
        val ids = edgeConsensus(hits.map { Vec(it.fraction,it.offset) }) ?: return null
        return ids.map(hits::get)
    }

    private fun detect(photo: TablePhoto, p: ImagePoint, n: Vec, span: Int, matches: (Int) -> Boolean): Double? {
        var blank = 0
        var cloth = 0
        var best: Double? = null
        for (k in -span..span) {
            val x = floor(p.xPx + k*n.x).toInt()
            val y = floor(p.yPx + k*n.y).toInt()
            if (!photo.visible(x,y)) {
                blank = 0
                cloth = 0
            } else if (matches(photo.pixel(x,y))) {
                cloth++
                if (cloth == 3 && blank >= 2) {
                    // 外侧反光和台呢有时同色，不能直接返回由外到内遇到的第一个跳变。
                    val at = k - 2.5
                    if (best == null || abs(at) < abs(best)) best = at
                }
            } else {
                if (cloth != 0) blank = 0
                cloth = 0
                blank++
            }
        }
        return best
    }
}

/** x 是沿屏幕直边递增的位置比例，y 是垂直位移像素。 */
internal fun edgeConsensus(hits: List<Vec>): List<Int>? {
    if (hits.size < 9) return null
    val required = max(8,ceil(.6 * hits.size).toInt())
    // 用截断平方误差选直线。连片反光会污染多数跨段斜率，且折中直线也可能有过半支持。
    var best: List<Int>? = null
    var least = Double.POSITIVE_INFINITY
    for (u in hits) for (v in hits) {
        if (v.x - u.x <= .16) continue
        val a = (v.y - u.y) / (v.x - u.x)
        val b = u.y - a * u.x
        var cost = .0
        for (hit in hits) {
            val error = hit.y - b - a * hit.x
            cost += min(4.0,error*error)
            if (cost >= least) break
        }
        if (cost >= least) continue
        val good = hits.indices.filter { abs(hits[it].y - b - a * hits[it].x) < 2 }
        if (good.size < required || hits[good.last()].x - hits[good.first()].x <= .2) continue
        best = good
        least = cost
    }
    return best
}
