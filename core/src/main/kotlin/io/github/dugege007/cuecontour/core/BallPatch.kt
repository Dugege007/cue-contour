package io.github.dugege007.cuecontour.core

import kotlin.math.*

internal fun channelDifference(a: Int, b: Int): Int =
    abs((a and 255)-(b and 255)) + abs((a shr 8 and 255)-(b shr 8 and 255)) +
        abs((a shr 16 and 255)-(b shr 16 and 255))

/** 只查球心附近。空台布、遮挡和当前仍有球是三种不同证据。 */
internal class BallPatch(
    private val photo: TablePhoto, private val camera: CameraCalibration, private val cloth: Cloth,
) {
    enum class State { PRESENT, CLEAR, HIDDEN }
    class Check(val state: State, val at: ImagePoint, val radiusPx: Double, val quality: Double)

    private fun felt(rgb: Int) = cloth.background(rgb)

    /** 只微调本帧显示。小于亚像素噪声时保留投影，不给累计球位添加一次新观测。 */
    fun display(check: Check): ImagePoint? {
        if (check.state != State.PRESENT) return null
        val p = check.at
        val fine = LiveBallDetector.refine(photo,cloth,p,check.radiusPx,camera.focalPx)
        val dx = fine.xPx-p.xPx
        val dy = fine.yPx-p.yPx
        val shift = hypot(dx,dy)
        if (shift > check.radiusPx*.49) return null
        if (shift < .22) return p
        val k = .8*(shift-.22)/shift
        return ImagePoint(p.xPx+dx*k,p.yPx+dy*k)
    }

    fun check(point: TablePoint): Check {
        val p = camera.ballPixel(point)
        val r = camera.radiusPx(point)
        fun hidden() = Check(State.HIDDEN,p,r,.0)
        if (r !in 3.0..110.0 || !photo.info.includes(p)) return hidden()
        val u = (p.xPx-photo.info.widthPx*.5)/camera.focalPx
        val v = (p.yPx-photo.info.heightPx*.5)/camera.focalPx
        var ball = 0
        var surround = 0
        var sharp = 0
        var visible = 0
        var opposite = 0
        var covered = 0
        for (i in directions.indices) {
            val unit = directions[i]
            val slope = unit.x*u+unit.y*v
            val length = r/sqrt(1-slope*slope/(1+u*u+v*v))
            fun pixel(t: Double): Int = photo.pixel(floor(p.xPx+unit.x*length*t).toInt(),
                floor(p.yPx+unit.y*length*t).toInt())
            val outer = pixel(1.37)
            if (outer == 0) continue
            visible++
            val inner = pixel(.56)
            val near = pixel(.83)
            val far = pixel(1.16)
            if (!felt(inner)) ball++
            if (!felt(outer)) continue
            surround++
            if (channelDifference(inner,outer) < 62 || channelDifference(near,far) < 52) continue
            sharp++
            if (i >= 10 && covered and (1 shl (i-10)) != 0) opposite++
            covered = covered or (1 shl i)
        }
        if (visible < 17) return hidden()
        val center = photo.pixel(p.xPx.toInt(),p.yPx.toInt())
        if (ball <= 1 && sharp <= 1 && surround >= 16 && felt(center)) return Check(State.CLEAR,p,r,.0)
        if (ball < visible*.65 || surround < 7 || sharp < 5) return hidden()
        if (!LiveBallDetector.distinctFromRail(photo,camera,point,p,r)) return hidden()
        val quality = (.35*ball/visible+.45*sharp/visible+.20*opposite/10).coerceIn(.0,1.0)
        return Check(State.PRESENT,p,r,quality)
    }

    companion object {
        private val directions = List(20) { Vec(cos(it*PI/10),sin(it*PI/10)) }
    }
}
