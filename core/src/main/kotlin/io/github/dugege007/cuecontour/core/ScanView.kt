package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** 会话、最近桌有效期和当前球局。球动、切换配置及重扫须由采集端发放新的上下文。 */
data class ScanKey(val session: String, val targetEpoch: Long, val layout: Long) {
    init { require(session.isNotBlank() && targetEpoch >= 0 && layout >= 0) }
}

/** 已转正、主点居中的等焦距针孔。仅接收已知的径向系数。已由设备去畸变的点不能重复校正。 */
class RadialLens(val focalPx: Double, private val k1: Double, private val k2: Double, private val limit: Double) {
    init {
        require(focalPx.isFinite() && focalPx > 0 && limit in .1..4.0)
        require(k1.isFinite() && k2.isFinite())
        // 成像半径对原半径的导数是 r² 上的二次式，须在整个标定域上单调。
        val edge = limit * limit
        val vertex = if (k2 > 0) (-.3 * k1 / k2).coerceIn(.0, edge) else .0
        for (t in listOf(.0, edge, vertex)) require(1 + 3 * k1 * t + 5 * k2 * t * t in .05..20.0)
    }

    private fun radial(r: Double) = r * (1 + r * r * (k1 + k2 * r * r))

    fun correct(frame: FrameInfo, measured: ImagePoint): ImagePoint {
        val cx = frame.widthPx / 2.0
        val cy = frame.heightPx / 2.0
        val dx = measured.xPx - cx
        val dy = measured.yPx - cy
        val r = hypot(dx, dy) / focalPx
        if (r == 0.0) return measured
        require(r <= radial(limit)) { "像点超出镜头标定范围" }
        var lo = 0.0
        var hi = limit
        repeat(34) {
            val mid = (lo + hi) / 2
            if (radial(mid) < r) lo = mid else hi = mid
        }
        val scale = (lo + hi) / (2 * r)
        return ImagePoint(cx + dx * scale, cy + dy * scale)
    }
}

/** 不保存原图。角点顺序为左上、右上、右下、左下。角度取桌心指向光心的方位。 */
class ScanView private constructor(
    val key: ScanKey,
    val camera: CameraCalibration,
    val azimuth: Double?,
    val balls: List<LocatedBall>,
    val quality: Double,
    val pocketErrorMm: Double?,
    val visibleZones: Set<TableZone>,
) {
    val info get() = camera.info
    val table get() = camera.table

    companion object {
        /** 观测在输入图像坐标系中，pockets 只放实际测得的台布平面参考点。 */
        fun fit(
            key: ScanKey, table: TableSpec, observations: FrameDetections, lens: RadialLens? = null,
            sharpness: Double = 1.0, visibleZones: Set<TableZone> = TableZone.entries.toSet(),
        ): ScanView {
            val info = observations.info
            require(observations.balls.size <= 16 && sharpness in 0.0..1.0)
            fun corrected(point: ImagePoint): ImagePoint {
                require(point.xPx in .0..info.widthPx.toDouble() && point.yPx in .0..info.heightPx.toDouble())
                return lens?.correct(info, point) ?: point
            }
            val order = listOf(TableCorner.TOP_LEFT, TableCorner.TOP_RIGHT, TableCorner.BOTTOM_RIGHT, TableCorner.BOTTOM_LEFT)
            val corners = order.map { corrected(requireNotNull(observations.corners[it])) }
            val camera = CameraCalibration.fit(table, info, corners, lens?.focalPx)
            val measured = observations.pockets.map { (id, point) ->
                val at = requireNotNull(camera.unproject(corrected(point)))
                at.distanceTo(table.pockets.getValue(id).entry)
            }
            val found = observations.balls.map { b -> b.copy(center = corrected(b.center)) }
            return fromCamera(key, camera, found, sharpness, measured.maxOrNull(), visibleZones)
        }

        fun fromCamera(
            key: ScanKey, camera: CameraCalibration, observations: List<BallObservation>,
            sharpness: Double = 1.0, pocketErrorMm: Double? = null,
            visibleZones: Set<TableZone> = TableZone.entries.toSet(),
        ): ScanView {
            require(observations.size <= 16 && sharpness in 0.0..1.0)
            require(pocketErrorMm == null || pocketErrorMm.isFinite() && pocketErrorMm >= 0)
            val table = camera.table
            val eye = requireNotNull(camera.eye()) { "无法确定机位" }
            val dx = eye.x - table.widthMm / 2
            val dy = eye.y - table.heightMm / 2
            // 近正俯视时擦过桌心不应被计作大范围环绕。
            val angle = if (hypot(dx, dy) > .15 * eye.z) atan2(dy, dx) else null
            val found = observations.map { b ->
                require(b.center.xPx in .0..camera.info.widthPx.toDouble() &&
                    b.center.yPx in .0..camera.info.heightPx.toDouble())
                val center = requireNotNull(camera.ballAt(b.center))
                require(center.xMm in .0..table.widthMm && center.yMm in .0..table.heightMm)
                LocatedBall(center, b)
            }
            val quality = sharpness / (1 + (camera.metricResidual / .07).pow(2))
            return ScanView(key, camera, angle, found, quality, pocketErrorMm, visibleZones.toSet())
        }
    }
}

internal fun TableSpec.sameGeometry(other: TableSpec) =
    revision == other.revision && widthMm == other.widthMm && heightMm == other.heightMm &&
        ballDiameterMm == other.ballDiameterMm && pockets == other.pockets
