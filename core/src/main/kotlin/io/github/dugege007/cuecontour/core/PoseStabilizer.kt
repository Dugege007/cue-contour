package io.github.dugege007.cuecontour.core

import kotlin.math.*

/**
 * 在转动预测基础上平滑剩余的小误差。沿用 1€ 随速度增大截止频率的思路，
 * 速度用台面控制点的像素差衡量，整桌只用一个系数，避免各球单独滞后。
 */
internal class PoseStabilizer(table: TableSpec) {
    private val anchors = listOf(.0,.5,1.0).flatMap { x ->
        listOf(.0,.5,1.0).map { y -> ModelPoint(x*table.widthMm,y*table.heightMm,table.ballDiameterMm/2) }
    }

    fun follow(previous: PoseCamera, predicted: PoseCamera?, measured: PoseCamera): PoseCamera {
        val dt = (measured.info.timestampNs-previous.info.timestampNs)*1e-9
        if (dt !in .001..0.25) return measured
        val base = predicted ?: previous
        val scale = max(measured.info.widthPx,measured.info.heightPx)/800.0
        var sum = .0
        var peak = .0
        var count = 0
        for (at in anchors) {
            val a = measured.project(at) ?: continue
            if (!measured.info.includes(a)) continue
            val b = base.project(at) ?: return measured
            val dx = a.xPx-b.xPx
            val dy = a.yPx-b.yPx
            val square = dx*dx+dy*dy
            peak = max(peak,square)
            sum += square
            count++
        }
        if (count < 3 || peak >= 9*scale*scale) return measured
        val speed = sqrt(sum/count)/(dt*scale)
        val cutoffHz = .48 + .0006*speed*speed
        val lowPass = 1 - exp(-2*PI*cutoffHz*dt)
        val alpha = max(lowPass,1 - .95*scale/sqrt(max(peak,1e-8)))
        if (alpha > .985) return measured
        fun mix(a: Vec3,b: Vec3) = a + (b-a)*alpha
        val x = mix(base.right,measured.right).unit
        val y = mix(base.down,measured.down)
        val eye = base.eye+(measured.eye-base.eye)*alpha
        val result = PoseCamera.known(measured.optics,eye,x,(y-x*y.dot(x)).unit)
        // 透视投影非线性，重新检查每个可见点。宁可直接采用本帧也不允许累积拖尾。
        for (at in anchors) {
            val a = measured.project(at) ?: continue
            if (!measured.info.includes(a)) continue
            val b = result.project(at) ?: return measured
            if (hypot(a.xPx-b.xPx,a.yPx-b.yPx) > scale) return measured
        }
        return result
    }
}
