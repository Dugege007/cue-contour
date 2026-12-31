package io.github.dugege007.cuecontour.core

import kotlin.math.*

/**
 * 球心在桌面上方一个半径处。斜视时，一个像素沿近远和左右方向对应的毫米长度不同。
 * 保留投影在本次球心处的两个偏导，按像素残差联合拟合，不需要留存图像。
 */
internal class BallRay private constructor(
    private val center: TablePoint, private val weight: Double, private val u: Vec, private val v: Vec,
) {
    companion object {
        fun measure(camera: PoseCamera, center: TablePoint, radiusMm: Double, weight: Double): BallRay {
            val point = center.atHeight(radiusMm)
            val depth = camera.cameraPoint(point).z
            val pixel = requireNotNull(camera.project(point))
            val k = camera.optics
            val du = (camera.right*k.fxPx-camera.forward*(pixel.xPx-k.cxPx))*(1/depth)
            val dv = (camera.down*k.fyPx-camera.forward*(pixel.yPx-k.cyPx))*(1/depth)
            return BallRay(center,weight,Vec(du.x,du.y),Vec(dv.x,dv.y))
        }

        fun fit(initial: TablePoint, rays: List<BallRay>, diameter: Double): TablePoint {
            if (rays.size < 2) return initial
            var at = initial
            repeat(3) {
                var xx = .0
                var xy = .0
                var yy = .0
                var bx = .0
                var by = .0
                for (sample in rays) {
                    val delta = sample.center-at
                    val u = sample.u
                    val v = sample.v
                    val eu = u.dot(delta)
                    val ev = v.dot(delta)
                    // 模糊、遮挡或一次错误边缘不能支配整簇。近景精度高但仍限制离群残差。
                    val w = sample.weight / (1 + (eu*eu+ev*ev)/4 + (delta.length/(diameter*.38)).pow(2))
                    xx += w*(u.x*u.x+v.x*v.x)
                    xy += w*(u.x*u.y+v.x*v.y)
                    yy += w*(u.y*u.y+v.y*v.y)
                    bx += w*(u.x*eu+v.x*ev)
                    by += w*(u.y*eu+v.y*ev)
                }
                val det = xx*yy-xy*xy
                if (det < 1e-10 || det < .004*(xx+yy).pow(2)) return initial
                val next = at+Vec((bx*yy-by*xy)/det,(by*xx-bx*xy)/det)
                if (next.distanceTo(initial) > diameter*.25) return initial
                at = next
            }
            return at
        }
    }
}
