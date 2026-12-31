package io.github.dugege007.cuecontour.core

import kotlin.math.*

data class InkSegment(val from: ImagePoint, val to: ImagePoint)

/**
 * 为一个尚未过期的同步帧裁线。先裁预览窗口，再按传感器像素切开空洞。
 * 留出线宽与抗锯齿边缘。所有坐标以预览左上为原点，调用方不得跨帧复用结果。
 */
class FrameInk(private val frame: TrackedFrame, avoid: List<TablePoint> = emptyList()) {
    private val preview = frame.preview
    private val camera = frame.camera
    private val radius = frame.table.ballDiameterMm / 2
    private class Disc(val p: ImagePoint, val r: Double)

    // 斜视球的投影不一定是正圆。用切锥投影的外包半径保守留白。
    private val discs = avoid.mapNotNull { at ->
        val c = at.atHeight(radius)
        val p = camera.cameraPoint(c)
        if (p.z <= radius) return@mapNotNull null
        val size = max(camera.optics.fxPx,camera.optics.fyPx) * radius * p.length /
            (p.z * (p.z-radius))
        Disc(preview.unbounded(camera.project(c) ?: return@mapNotNull null),size*preview.scale)
    }

    fun projected(from: ModelPoint, to: ModelPoint, strokePx: Double, nowNs: Long): List<InkSegment> {
        val a = camera.project(from) ?: return emptyList()
        val b = camera.project(to) ?: return emptyList()
        return cut(preview.unbounded(a),preview.unbounded(b),strokePx,nowNs)
    }

    /** 画内且被遮住时不引导。画外只返回方向供边缘文字使用，不授予绘制资格。 */
    fun direction(to: ModelPoint, nowNs: Long): ImagePoint? {
        if (!frame.valid(nowNs)) return null
        val raw = camera.project(to) ?: return null
        if (raw.xPx >= 0 && raw.xPx < camera.info.widthPx &&
            raw.yPx >= 0 && raw.yPx < camera.info.heightPx && !frame.owns(raw)) return null
        val p = preview.unbounded(raw)
        return ImagePoint(p.xPx-preview.width/2.0,p.yPx-preview.height/2.0)
    }

    /** 点、线和填充统一使用同一份可见区。margin 含抗锯齿边缘，以预览像素计。 */
    internal fun clearAt(p: ImagePoint, margin: Double): Boolean {
        if (p.xPx < margin || p.xPx >= preview.width-margin ||
            p.yPx < margin || p.yPx >= preview.height-margin) return false
        for (disc in discs) {
            val x = p.xPx-disc.p.xPx
            val y = p.yPx-disc.p.yPx
            val safe = disc.r+margin+1
            if (x*x+y*y <= safe*safe) return false
        }
        val raw = preview.raw(p) ?: return false
        val x = raw.xPx.toInt()
        val y = raw.yPx.toInt()
        val crop = preview.crop
        val padding = ceil(margin/preview.scale+.5).toInt()
        if (padding > 24 || x-padding < crop.left || y-padding < crop.top ||
            x+padding >= crop.left+crop.width || y+padding >= crop.top+crop.height) return false
        for (i in y-padding..y+padding) for (j in x-padding..x+padding) {
            if (!frame.owns(j,i)) return false
        }
        return true
    }

    fun cut(a: ImagePoint, b: ImagePoint, strokePx: Double, nowNs: Long): List<InkSegment> {
        require(strokePx > 0 && strokePx.isFinite())
        if (!frame.valid(nowNs)) return emptyList()
        val dx = b.xPx-a.xPx
        val dy = b.yPx-a.yPx
        val extent = max(abs(dx),abs(dy))
        if (!extent.isFinite() || extent < .05) return emptyList()
        var left = .0
        var right = 1.0
        fun intersect(p: Double, d: Double, limit: Int): Boolean {
            if (abs(d) < 1e-10) return p >= 0 && p < limit
            val start = -p/d
            val end = (limit-p)/d
            left = max(left,min(start,end))
            right = min(right,max(start,end))
            return left < right
        }
        if (!intersect(a.xPx,dx,preview.width) || !intersect(a.yPx,dy,preview.height)) return emptyList()
        val margin = strokePx/2 + 1.0
        val padding = ceil(margin/preview.scale+.5).toInt()
        // 极端缩略图不画空间线，避免把一个点扩大为不受限的全图搜索。
        if (padding > 24) return emptyList()
        val steps = ceil((right-left)*extent*2 / min(1.0,preview.scale)).toInt().coerceAtLeast(1)
        if (steps > 65536) return emptyList()
        val lines = mutableListOf<InkSegment>()
        var start: ImagePoint? = null
        var last = a
        for (i in 0..steps) {
            val t = left+(right-left)*i/steps
            val p = ImagePoint(a.xPx+dx*t,a.yPx+dy*t)
            if (clearAt(p,margin)) {
                if (start == null) start = p
                last = p
            } else if (start != null) {
                if (start != last) lines += InkSegment(start,last)
                start = null
            }
        }
        if (start != null && start != last) lines += InkSegment(start,last)
        return lines
    }
}
