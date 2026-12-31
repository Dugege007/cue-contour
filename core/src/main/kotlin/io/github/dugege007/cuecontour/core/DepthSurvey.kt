package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** 与彩色帧逐像素对齐的测距结果。原点为光心，前两轴水平，第三轴沿重力。无回波给 null。 */
data class DepthSample(val sideMm: Double, val forwardMm: Double, val downMm: Double) {
    init {
        require(sideMm.isFinite() && forwardMm.isFinite() && downMm.isFinite())
    }
}

class DepthImage(
    val info: FrameInfo,
    val scale: String,
    val errorMm: Double,
    val read: (x: Int, y: Int) -> DepthSample?,
) {
    init {
        require(scale.isNotBlank() && errorMm.isFinite() && errorMm > 0)
    }
}

/**
 * 同步深度输入的粗选。只跟踪短期画面轮廓，绝不把临时号当成实桌身份。
 * 无深度、截帧或标定未知时不走这个入口。相机定格与单图只能人工核对。
 * measuredRim 仅接受本次独立测量的固定顶面规格。默认不扩展到扶手，不能从命中历史补值。
 */
class DepthSurvey(private val selector: NearestTable, private val measuredRim: RailStrip?) {
    constructor(selector: NearestTable) : this(selector,null)

    private data class Footprint(
        val c: Double, val s: Double, val left: Double, val top: Double, val right: Double, val bottom: Double,
    ) {
        /** 到按台布测距拟合的四边，内负外正。在水平面判断，不能按图上像素扩框。 */
        fun setback(p: DepthSample): Double {
            val x = p.sideMm * c - p.forwardMm * s
            val y = p.sideMm * s + p.forwardMm * c
            return max(max(left - x,x - right), max(top - y,y - bottom))
        }
    }

    private data class Estimate(val band: DistanceBand, val rectangle: Footprint?)
    private data class Box(val left: Double, val top: Double, val right: Double, val bottom: Double) {
        val area get() = (right - left) * (bottom - top)
        fun corresponds(other: Box): Boolean {
            val w = min(right, other.right) - max(left, other.left)
            val h = min(bottom, other.bottom) - max(top, other.top)
            return w > 0 && h > 0 && w * h > max(area, other.area) * .55
        }
    }

    private val source = NearestTable.Source()
    private var previous = emptyMap<Long, Box>()
    private var nextTrack = 0L

    fun observe(photo: TablePhoto, depth: DepthImage?, nowNs: Long): TableDecision {
        val info = photo.info
        val patches = ClothAssist.regions(photo)
        if (depth == null || depth.info != info || patches.size !in 1..8) {
            previous = emptyMap()
            selector.pause()
            return TableDecision.Paused(when {
                depth == null -> PauseReason.SCALE
                depth.info != info -> PauseReason.STALE
                patches.isEmpty() -> PauseReason.MISSING
                else -> PauseReason.UNRELIABLE
            })
        }
        val boxes = patches.map { patch ->
            val p = patch.outline
            Box(p.minOf { it.xPx }, p.minOf { it.yPx }, p.maxOf { it.xPx }, p.maxOf { it.yPx })
        }
        val tracks = boxes.map { box ->
            val old = previous.entries.singleOrNull { box.corresponds(it.value) }
            if (old != null && boxes.count { it.corresponds(old.value) } == 1) old.key else ++nextTrack
        }
        previous = tracks.zip(boxes).toMap()
        val sights = patches.mapIndexed { i, patch ->
            val mask = TableMask.polygon(info, patch.outline)
            val step = max(1, max(info.widthPx, info.heightPx) / 180)
            val samples = buildList {
                fun sample(x: Int, y: Int) {
                    if (!mask.contains(x, y) || !ClothAssist.isClothColor(photo.pixel(x, y))) return
                    val point = depth.read(x, y) ?: return
                    if (point.downMm > 0) add(point)
                }
                for (y in 0 until info.heightPx step step) for (x in 0 until info.widthPx step step) {
                    if (!mask.contains(x, y)) continue
                    sample(x,y)
                    if (step == 1 || patch.clipped) continue
                    // 稀疏网格最外点可距实际边线近一整个步长。对四边补测凸包内的最后一个原像素。
                    fun end(dx: Int, dy: Int) {
                        if (mask.contains(x + dx*step, y + dy*step)) return
                        var t = step - 1
                        while (t > 0 && !mask.contains(x + dx*t, y + dy*t)) t--
                        if (t > 0) sample(x + dx*t, y + dy*t)
                    }
                    end(1,0)
                    end(-1,0)
                    end(0,1)
                    end(0,-1)
                }
            }
            val height = samples.map { it.downMm }.sorted().getOrNull(samples.size / 2)
            val tol = depth.errorMm
            val inliers = if (height == null) emptyList() else samples.filter { abs(it.downMm - height) <= tol }
            val usable = height != null && height > tol && inliers.size >= max(24, samples.size * 3 / 4)
            val fit = if (usable) estimate(inliers, height, patch.clipped, tol) else null
            val visible = if (fit == null) mask else mask.retaining { x, y ->
                if (!photo.visible(x, y)) return@retaining false
                val point = depth.read(x, y)
                // 允许台面与球的高度，去掉明显前景、背景和无回波像素。
                point != null && point.downMm in (height!! - 60.0 - tol)..(height + tol)
            }
            val outline = fit?.rectangle
            val strip = measuredRim
            if (strip == null || outline == null || height == null ||
                height <= strip.heightMm + 2*tol || tol > min(8.0,strip.heightMm/4)) {
                TableSight(tracks[i], depth.scale, fit?.band, usable, mask, visible)
            } else {
                // 扶手资料只能来自独立量测。未知深度、离群高度或孤立的同高物体不能补入选区。
                val (region, pixels) = mask.connectedRim(visible) { x, y ->
                    if (!photo.visible(x,y)) return@connectedRim false
                    val p = depth.read(x,y) ?: return@connectedRim false
                    val side = outline.setback(p)
                    val rise = height - p.downMm
                    when {
                        // 最外排距中心 21 mm，另计最多 30 mm 的边界采样误差。
                        side !in -30.0..(strip.centerSetbackMm + 21.0 + 30.0) -> false
                        abs(rise - strip.heightMm) <= 2*tol -> true
                        // 竖直内侧面的深度从台面过渡到库顶，限拟合内沿的采样误差带。
                        abs(side) <= 30 && rise in (2*tol)..strip.heightMm -> true
                        abs(side) > 30 || abs(rise) > 2*tol -> false
                        ClothAssist.isClothColor(photo.pixel(x,y)) -> true
                        else -> atRailFoot(x,y,p,photo,depth,outline,height,strip)
                    }
                }
                TableSight(tracks[i], depth.scale, fit.band, true, region, pixels)
            }
        }
        return selector.observe(info, sights, nowNs, source)
    }

    /** 立面底部可能与台布同高。仅接受一侧为台布、另一侧已升高的单像素过渡。 */
    private fun atRailFoot(
        x: Int, y: Int, point: DepthSample, photo: TablePhoto, depth: DepthImage,
        outline: Footprint, height: Double, strip: RailStrip,
    ): Boolean {
        val tolerance = 2 * depth.errorMm
        fun adjacent(col: Int, row: Int): DepthSample? {
            if (!photo.visible(col,row)) return null
            val p = depth.read(col,row) ?: return null
            if (hypot(p.sideMm-point.sideMm,p.forwardMm-point.forwardMm) > 30.0) return null
            return p.takeIf { abs(outline.setback(it)) <= 30.0 }
        }
        for (dx in -1..1) for (dy in -1..1) {
            if (dx == 0 && dy == 0) continue
            val inner = adjacent(x-dx,y-dy) ?: continue
            if (abs(height-inner.downMm) > tolerance || !ClothAssist.isClothColor(photo.pixel(x-dx,y-dy))) continue
            val outer = adjacent(x+dx,y+dy) ?: continue
            val rise = height - outer.downMm
            // 角部两侧读数可能各自靠近不同的边，比较时计入两次测距误差。
            if (rise > tolerance && rise <= strip.heightMm + tolerance &&
                outline.setback(inner) - outline.setback(outer) <= tolerance) return true
        }
        return false
    }

    private fun estimate(
        points: List<DepthSample>, height: Double, clipped: Boolean, tolerance: Double,
    ): Estimate? {
        // 采样步长、边缘缺失以及角度离散误差另计。局部残片只能给出上下界。
        val error = tolerance + 50.0
        if (clipped) {
            val ranges = points.map { hypot(it.sideMm, it.forwardMm) }.sorted()
            val upper = hypot(height, ranges[ranges.size / 20]) + error
            return Estimate(DistanceBand(max(0.0, height - error), upper), null)
        }
        // 在水平面寻找包含观测的最小面积矩形，旋转光心后计算到有限内沿的距离。
        var area = Double.POSITIVE_INFINITY
        var best: Estimate? = null
        for (angle in 0 until 90) {
            val c = cos(angle * PI / 180)
            val s = sin(angle * PI / 180)
            var left = Double.POSITIVE_INFINITY
            var top = Double.POSITIVE_INFINITY
            var right = Double.NEGATIVE_INFINITY
            var bottom = Double.NEGATIVE_INFINITY
            for (p in points) {
                val x = p.sideMm * c - p.forwardMm * s
                val y = p.sideMm * s + p.forwardMm * c
                left = min(x, left)
                top = min(y, top)
                right = max(x, right)
                bottom = max(y, bottom)
            }
            val w = right - left
            val h = bottom - top
            if (w * h >= area) continue
            area = w * h
            // 仅限九尺桌的粗排，超范围或边线大量缺失均不能按完整桌参与。
            best = if (min(w, h) in 1110.0..1410.0 && max(w, h) in 2390.0..2690.0) {
                Estimate(DistanceBand.fromCamera(w, h, TablePoint(-left, -top), height, error),
                    Footprint(c,s,left,top,right,bottom))
            } else null
        }
        return best
    }
}
