package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** 去畸变、未镜像的传感器图像。主点与焦距都在裁切和显示旋转之前的坐标系。 */
data class CameraIntrinsics(
    val info: FrameInfo, val fxPx: Double, val fyPx: Double, val cxPx: Double, val cyPx: Double,
) {
    init {
        require(info.timestampNs >= 0)
        require(fxPx.isFinite() && fyPx.isFinite() && fxPx > 0 && fyPx > 0)
        require(cxPx.isFinite() && cyPx.isFinite())
    }

    internal fun normalized(p: ImagePoint) = Vec((p.xPx - cxPx) / fxPx, (p.yPx - cyPx) / fyPx)
}

data class Vec3(val x: Double, val y: Double, val z: Double) {
    init { require(x.isFinite() && y.isFinite() && z.isFinite()) }
    val length get() = hypot(hypot(x, y), z)
    val unit get() = this * (1 / length)
    operator fun plus(v: Vec3) = Vec3(x + v.x, y + v.y, z + v.z)
    operator fun minus(v: Vec3) = Vec3(x - v.x, y - v.y, z - v.z)
    operator fun times(k: Double) = Vec3(x * k, y * k, z * k)
    fun dot(v: Vec3) = x * v.x + y * v.y + z * v.z
    internal fun cross(v: Vec3) = Vec3(y * v.z - z * v.y, z * v.x - x * v.z, x * v.y - y * v.x)
}

fun TablePoint.atHeight(zMm: Double) = ModelPoint(xMm, yMm, zMm)
operator fun ModelPoint.minus(o: ModelPoint) = Vec3(x - o.x, y - o.y, z - o.z)
operator fun ModelPoint.plus(d: Vec3) = ModelPoint(x + d.x, y + d.y, z + d.z)

class CameraRay internal constructor(val eye: ModelPoint, val unit: Vec3) {
    fun plane(zMm: Double): TablePoint? {
        if (abs(unit.z) < 1e-10) return null
        val distance = (zMm - eye.z) / unit.z
        if (distance <= 0 || !distance.isFinite()) return null
        val p = eye + unit * distance
        return TablePoint(p.x, p.y)
    }

    /** 光心在球外。返回可见交点到光心的距离，单位 mm。 */
    fun sphere(center: ModelPoint, radiusMm: Double): Double? {
        require(radiusMm > 0 && radiusMm.isFinite())
        val c = center - eye
        val depth = unit.dot(c)
        if (depth <= 0) return null
        val separation = (c - unit * depth).length
        if (separation > radiusMm) return null
        return (depth - sqrt((radiusMm - separation) * (radiusMm + separation))).takeIf { it > 0 }
    }
}

/**
 * 内沿左上原点，向右、向桌底、向上为正。相机三轴分别向图像右、图像下、镜头前。
 * 桌坐标与相机坐标手性相反，所以第三轴必须显式取负。尺寸和位移始终使用毫米。
 */
class PoseCamera private constructor(
    val optics: CameraIntrinsics, val eye: ModelPoint, val right: Vec3, val down: Vec3,
) {
    val forward = right.cross(down) * -1.0
    val info get() = optics.info

    internal fun cameraPoint(p: ModelPoint): Vec3 {
        val v = p - eye
        return Vec3(right.dot(v), down.dot(v), forward.dot(v))
    }

    /** 允许返回画面外的坐标，用于误差检验。显示或点选另走同帧的预览变换和掩膜。 */
    fun project(p: ModelPoint): ImagePoint? {
        val v = cameraPoint(p)
        if (v.z <= 1e-7) return null
        return ImagePoint(optics.cxPx + optics.fxPx * v.x / v.z, optics.cyPx + optics.fyPx * v.y / v.z)
    }

    fun ray(pixel: ImagePoint): CameraRay {
        val v = optics.normalized(pixel)
        return CameraRay(eye, (forward + right * v.x + down * v.y).unit)
    }

    companion object {
        fun known(optics: CameraIntrinsics, eye: ModelPoint, right: Vec3, down: Vec3): PoseCamera {
            require(eye.z > 0 && abs(right.length - 1) < 1e-4 && abs(down.length - 1) < 1e-4)
            require(abs(right.dot(down)) < 1e-4)
            val x = right.unit
            return PoseCamera(optics, eye, x, (down - x * x.dot(down)).unit)
        }

        /** x、y 为桌面轴在相机坐标中的方向，t 为桌面原点在相机中的位置。 */
        internal fun fromColumns(optics: CameraIntrinsics, x: Vec3, y: Vec3, t: Vec3): PoseCamera? {
            val z = x.cross(y) * -1.0
            val eye = ModelPoint(-x.dot(t), -y.dot(t), -z.dot(t))
            if (eye.z <= 0) return null
            return known(optics, eye, Vec3(x.x, y.x, z.x), Vec3(x.y, y.y, z.y))
        }
    }
}
