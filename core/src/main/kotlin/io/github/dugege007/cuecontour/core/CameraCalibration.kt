package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** 像素坐标以图片左上外缘为原点。裁剪、顺时针转正和适应窗口分别可逆。 */
data class FrameCrop(val left: Int, val top: Int, val width: Int, val height: Int, val clockwise: Int) {
    init {
        require(left >= 0 && top >= 0 && width > 0 && height > 0)
        require(clockwise in listOf(0, 90, 180, 270))
    }
    val uprightWidth get() = if (clockwise % 180 == 0) width else height
    val uprightHeight get() = if (clockwise % 180 == 0) height else width
    fun rotate(p: ImagePoint): ImagePoint {
        val x = p.xPx - left
        val y = p.yPx - top
        return when (clockwise) {
            90 -> ImagePoint(height - y, x)
            180 -> ImagePoint(width - x, height - y)
            270 -> ImagePoint(y, width - x)
            else -> ImagePoint(x, y)
        }
    }

    fun raw(p: ImagePoint): ImagePoint {
        val x = p.xPx
        val y = p.yPx
        val pt = when (clockwise) {
            90 -> ImagePoint(y, height - x)
            180 -> ImagePoint(width - x, height - y)
            270 -> ImagePoint(width - y, x)
            else -> p
        }
        return ImagePoint(pt.xPx + left, pt.yPx + top)
    }
}

/** 图片适应窗口后可围绕触点缩放。仅超出窗口的方向允许平移。 */
class FitFrame(
    private val width: Int, private val height: Int,
    private val viewWidth: Int, private val viewHeight: Int,
    val zoom: Double = 1.0, offsetX: Double = 0.0, offsetY: Double = 0.0,
) {
    init {
        require(minOf(width, height, viewWidth, viewHeight) > 0)
        require(zoom in 1.0..8.0 && offsetX.isFinite() && offsetY.isFinite())
    }
    val scale = min(viewWidth.toDouble() / width, viewHeight.toDouble() / height) * zoom
    private fun origin(length: Int, extent: Int, offset: Double): Double {
        val pad = (extent - length * scale) / 2
        return if (pad >= 0) pad else pad + offset.coerceIn(pad, -pad)
    }
    val left = origin(width, viewWidth, offsetX)
    val top = origin(height, viewHeight, offsetY)

    fun transform(from: ImagePoint, to: ImagePoint, factor: Double): FitFrame {
        val next = (zoom * factor).coerceIn(1.0, 8.0)
        val pixel = image(from)
        return FitFrame(width, height, viewWidth, viewHeight, next,
            to.xPx - viewWidth * .5 - (pixel.xPx - width * .5) * scale * (next / zoom),
            to.yPx - viewHeight * .5 - (pixel.yPx - height * .5) * scale * (next / zoom))
    }

    fun screen(p: ImagePoint) = ImagePoint(left + p.xPx * scale, top + p.yPx * scale)
    fun image(p: ImagePoint) = ImagePoint((p.xPx - left) / scale, (p.yPx - top) / scale)
}

/**
 * 四点为内沿的左上、右上、右下、左下交点，均在台布平面。
 * 针孔近似假定等焦距、主点在图像中心，未校正的镜头参数不能作为实测真值。
 */
class CameraCalibration private constructor(
    val table: TableSpec,
    val info: FrameInfo,
    val focalPx: Double,
    val optics: Optics,
    /** 平面两轴在归一化相机中的非正交与尺度不一致程度。是残差，不是识别概率。 */
    val metricResidual: Double,
    private val h: DoubleArray,
) {
    enum class Optics { PROVIDED, VANISHING_POINTS, APPROXIMATE }

    fun project(p: TablePoint, heightMm: Double = 0.0): ImagePoint {
        val z = depth(p, heightMm)
        require(z > 1e-7) { "球桌投影位于相机后方" }
        return ImagePoint(
            (h[0] * p.xMm + h[1] * p.yMm + h[2] + h[9] * heightMm) / z,
            (h[3] * p.xMm + h[4] * p.yMm + h[5] + h[10] * heightMm) / z,
        )
    }

    fun unproject(p: ImagePoint, heightMm: Double = 0.0): TablePoint? {
        val u = p.xPx
        val v = p.yPx
        val a = h[0] - u * h[6]
        val b = h[1] - u * h[7]
        val c = h[3] - v * h[6]
        val d = h[4] - v * h[7]
        val e = u * (1 + h[11] * heightMm) - h[2] - h[9] * heightMm
        val f = v * (1 + h[11] * heightMm) - h[5] - h[10] * heightMm
        val det = a * d - b * c
        if (abs(det) < 1e-10) return null
        val pt = TablePoint((e * d - f * b) / det, (a * f - c * e) / det)
        return pt.takeIf { depth(it, heightMm) > 1e-7 }
    }

    fun ballAt(p: ImagePoint) = unproject(p, table.ballDiameterMm / 2)
    fun ballPixel(center: TablePoint) = project(center, table.ballDiameterMm / 2)

    /** 解出投影矩阵的光心。桌内沿原点，平面向右和向下为正，高度向上为正。 */
    fun eye(): ModelPoint? {
        // 三个齐次分量均为零，第三列是高度，常数列对应桌面原点。
        val a = h[0]; val b = h[1]; val c = h[9]
        val d = h[3]; val e = h[4]; val f = h[10]
        val g = h[6]; val j = h[7]; val k = h[11]
        val u = -h[2]; val v = -h[5]
        val det = a * (e * k - f * j) - b * (d * k - f * g) + c * (d * j - e * g)
        if (abs(det) < 1e-14) return null
        val x = (u * (e * k - f * j) - b * (v * k + f) + c * (v * j + e)) / det
        val y = (a * (v * k + f) - u * (d * k - f * g) + c * (-d - v * g)) / det
        val z = (a * (-e - v * j) + b * (d + v * g) + u * (d * j - e * g)) / det
        return if (x.isFinite() && y.isFinite() && z.isFinite() && z > 0) ModelPoint(x, y, z) else null
    }
    fun radiusPx(center: TablePoint): Double {
        val r = table.ballDiameterMm / 2
        return r * h[8] * focalPx / depth(center, r)
    }

    private fun depth(p: TablePoint, z: Double) = h[6] * p.xMm + h[7] * p.yMm + 1 + h[11] * z

    companion object {
        /** 实时定位已经解出光心与完整内参，直接展开针孔投影，避免二次求焦距丢掉主点偏移。 */
        internal fun fromPose(
            table: TableSpec, camera: PoseCamera, metricResidual: Double = .0,
        ): CameraCalibration? {
            val k = camera.optics
            val origin = camera.cameraPoint(ModelPoint(.0,.0,.0))
            if (origin.z <= 0 || table.pockets.values.any {
                    camera.project(it.entry.atHeight(table.ballDiameterMm/2)) == null
                }) return null
            val depth = 1/origin.z
            val x = (camera.right*k.fxPx + camera.forward*k.cxPx)*depth
            val y = (camera.down*k.fyPx + camera.forward*k.cyPx)*depth
            val z = camera.forward*depth
            val h = doubleArrayOf(
                x.x,x.y,k.fxPx*origin.x*depth+k.cxPx,
                y.x,y.y,k.fyPx*origin.y*depth+k.cyPx,
                z.x,z.y,depth,x.z,y.z,z.z,
            )
            return CameraCalibration(table,k.info,sqrt(k.fxPx*k.fyPx),Optics.PROVIDED,metricResidual,h)
        }

        fun fit(
            table: TableSpec,
            info: FrameInfo,
            corners: List<ImagePoint>,
            suppliedFocalPx: Double? = null,
        ): CameraCalibration {
            require(corners.size == 4) { "请标出四个内沿交点" }
            require(corners.all { it.xPx in 0.0..info.widthPx.toDouble() && it.yPx in 0.0..info.heightPx.toDouble() }) {
                "四角须在画面内，请补拍全桌"
            }
            return fitPlane(table,info,corners,suppliedFocalPx)
        }

        /** 仅供四条实测直线反求镜头。交点可能在取景框外，不能交给定格标定。 */
        internal fun rimFocalPx(table: TableSpec, info: FrameInfo, intersections: List<ImagePoint>): Double? {
            val fit = fitPlane(table,info,intersections,null)
            return fit.focalPx.takeIf { fit.optics == Optics.VANISHING_POINTS && fit.metricResidual < .10 }
        }

        private fun fitPlane(
            table: TableSpec, info: FrameInfo, corners: List<ImagePoint>, suppliedFocalPx: Double?,
        ): CameraCalibration {
            var area = 0.0
            for (i in 0..3) {
                val a = corners[i]
                val b = corners[(i + 1) % 4]
                val c = corners[(i + 2) % 4]
                val dx = b.xPx - a.xPx
                val dy = b.yPx - a.yPx
                require(hypot(dx, dy) > 18 && dx * (c.yPx - b.yPx) - dy * (c.xPx - b.xPx) > 16) {
                    "四点重合或顺序错误，请从短边开始顺时针标记"
                }
                area += a.xPx * b.yPx - a.yPx * b.xPx
            }
            require(area > info.widthPx * info.heightPx * .045) { "球桌太小，请靠近后补拍" }
            val (p, q, r, s) = corners
            val dx = q.xPx - r.xPx
            val dy = q.yPx - r.yPx
            val ex = s.xPx - r.xPx
            val ey = s.yPx - r.yPx
            val sx = p.xPx - q.xPx + r.xPx - s.xPx
            val sy = p.yPx - q.yPx + r.yPx - s.yPx
            val den = dx * ey - dy * ex
            val gx = (sx * ey - sy * ex) / den
            val gy = (dx * sy - dy * sx) / den
            val w = table.widthMm
            val l = table.heightMm
            val m = doubleArrayOf(
                (q.xPx * (1 + gx) - p.xPx) / w, (s.xPx * (1 + gy) - p.xPx) / l, p.xPx,
                (q.yPx * (1 + gx) - p.yPx) / w, (s.yPx * (1 + gy) - p.yPx) / l, p.yPx,
                gx / w, gy / l, 0.0, 0.0, 0.0, 0.0,
            )
            val depths = listOf(1.0, 1 + gx, 1 + gy, 1 + gx + gy)
            require(depths.min() > .04 && depths.max() / depths.min() < 12) { "视角过低，请抬高手机" }
            val cx = info.widthPx * .5
            val cy = info.heightPx * .5
            val maxSide = max(info.widthPx, info.heightPx).toDouble()
            val a = Vec(m[0] - cx * m[6], m[3] - cy * m[6])
            val b = Vec(m[1] - cx * m[7], m[4] - cy * m[7])
            // 由平面两轴正交、单位长度相等联合求焦距平方。近俯拍退化时只做近似。
            val v = Vec(2 * m[6] * m[7], m[6] * m[6] - m[7] * m[7])
            val z = Vec(2 * a.dot(b), a.dot(a) - b.dot(b))
            val estimate = sqrt(-v.dot(z) / v.dot(v))
            val optics = when {
                suppliedFocalPx != null -> Optics.PROVIDED
                v.length * maxSide * maxSide > .00001 && estimate in maxSide * .3..maxSide * 3.5 ->
                    Optics.VANISHING_POINTS
                else -> Optics.APPROXIMATE
            }
            val f = suppliedFocalPx ?: if (optics == Optics.APPROXIMATE) .9 * maxSide else estimate
            require(f.isFinite() && f > 0) { "相机焦距不可用" }
            val lenX = hypot(a.length / f, m[6])
            val lenY = hypot(b.length / f, m[7])
            val cosine = (a.dot(b) / (f * f) + m[6] * m[7]) / (lenX * lenY)
            require(lenX / lenY in .64..1.5625 && abs(cosine) < .42) {
                "四角比例与球桌不符，请检查短边和内沿"
            }
            val upX = (m[6] * b.y - a.y * m[7]) / f
            val upY = (a.x * m[7] - m[6] * b.x) / f
            val upZ = -a.cross(b) / (f * f)
            m[8] = (lenX + lenY) / 2
            val factor = m[8] / hypot(hypot(upX, upY), upZ)
            m[9] = (upX * f + upZ * cx) * factor
            m[10] = (upY * f + upZ * cy) * factor
            m[11] = upZ * factor
            require(depths.min() + m[11] * table.ballDiameterMm > 0) { "请拍摄完整球桌" }
            return CameraCalibration(table, info, f, optics, hypot(ln(lenX / lenY), cosine), m)
        }
    }
}
