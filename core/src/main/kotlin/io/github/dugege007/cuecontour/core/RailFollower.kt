package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** 连续画面中的四条接缝。只能提供几何初值，不能当成定向或独立验位结果。 */
data class RailEstimate(
    val camera: PoseCamera, val samples: Int, val checks: Int, val checkMedianPx: Double, val checkP95Px: Double,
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
                val edge = measurements(photo,camera,i,if (pass < 2) search else max(9,search/3),false) ?: return null
                for (hit in edge) update.add(hit.position, hit.normal, hit.offset)
                sampleCount += edge.size
            }
            camera = update.solve() ?: return null
            if (camera.eye.z <= table.ballDiameterMm || camera.forward.z >= 0) return null
        }
        val errors = mutableListOf<Double>()
        for (i in rim.indices) {
            val held = measurements(photo,camera,i,max(9,search/3),true) ?: return null
            val values = held.map { abs(it.offset) }
            if (values.median() > 2) return null
            errors += values
        }
        errors.sort()
        val p95 = errors[ceil(.95 * errors.size).toInt() - 1]
        if (p95 > 4) return null
        previous = camera
        return RailEstimate(camera,sampleCount,errors.size,errors.median(),p95)
    }

    private data class Hit(val position: ModelPoint, val normal: Vec, val fraction: Double, val offset: Double)

    private fun measurements(
        photo: TablePhoto, camera: PoseCamera, edge: Int, span: Int, held: Boolean,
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
        for (i in 6..58) {
            if ((i % 4 == 0) != held || edge % 2 == 1 && i in 28..36) continue
            val p = (a + (b - a) * (i/64.0)).atHeight(z)
            val pivot = camera.project(p) ?: continue
            val offset = detect(photo,pivot,normal,span) ?: continue
            val x = Vec(pivot.xPx-left.xPx,pivot.yPx-left.yPx).dot(along) / along.dot(along)
            hits += Hit(p,normal,x,offset)
        }
        if (held) return hits.takeIf { it.size >= 3 && it.last().fraction - it.first().fraction >= .16 }
        if (hits.size < 9) return null
        // 局部反光或遮挡混入的短段不能决定整条直线。残差随屏幕位置近似线性。
        val slopes = buildList {
            for (u in hits) for (v in hits) if (v.fraction - u.fraction > .16) {
                add((v.offset - u.offset) / (v.fraction - u.fraction))
            }
        }
        if (slopes.isEmpty()) return null
        val slope = slopes.median()
        val intercept = hits.map { it.offset - slope * it.fraction }.median()
        val good = hits.filter { abs(it.offset - intercept - slope * it.fraction) < 2.5 }
        return good.takeIf { it.size >= 8 && it.size >= hits.size * .6 && it.last().fraction - it.first().fraction > .2 }
    }

    private fun detect(photo: TablePhoto, p: ImagePoint, n: Vec, span: Int): Double? {
        var blank = 0
        var cloth = 0
        for (k in -span..span) {
            val x = floor(p.xPx + k*n.x).toInt()
            val y = floor(p.yPx + k*n.y).toInt()
            if (!photo.visible(x,y)) {
                blank = 0
                cloth = 0
            } else if (ClothAssist.isClothColor(photo.pixel(x,y))) {
                cloth++
                if (cloth == 3 && blank >= 2) return k - 2.5
            } else {
                if (cloth != 0) blank = 0
                cloth = 0
                blank++
            }
        }
        return null
    }
}
