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
 */
class DepthSurvey(private val selector: NearestTable) {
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
                for (y in 0 until info.heightPx step step) for (x in 0 until info.widthPx step step) {
                    if (!mask.contains(x, y) || !ClothAssist.isClothColor(photo.pixel(x, y))) continue
                    val point = depth.read(x, y) ?: continue
                    if (point.downMm > 0) add(point)
                }
            }
            val height = samples.map { it.downMm }.sorted().getOrNull(samples.size / 2)
            val tol = depth.errorMm
            val inliers = if (height == null) emptyList() else samples.filter { abs(it.downMm - height) <= tol }
            val usable = height != null && height > tol && inliers.size >= max(24, samples.size * 3 / 4)
            val distance = if (usable) estimate(inliers, height, patch.clipped, tol) else null
            val visible = if (distance == null) mask else mask.retaining { x, y ->
                if (!photo.visible(x, y)) return@retaining false
                val point = depth.read(x, y)
                // 允许台面与球的高度，去掉明显前景、背景和无回波像素。
                point != null && point.downMm in (height!! - 60.0 - tol)..(height + tol)
            }
            TableSight(tracks[i], depth.scale, distance, usable, mask, visible)
        }
        return selector.observe(info, sights, nowNs, source)
    }

    private fun estimate(
        points: List<DepthSample>, height: Double, clipped: Boolean, tolerance: Double,
    ): DistanceBand? {
        // 采样步长、边缘缺失以及角度离散误差另计。局部残片只能给出上下界。
        val error = tolerance + 50.0
        if (clipped) {
            val ranges = points.map { hypot(it.sideMm, it.forwardMm) }.sorted()
            val upper = hypot(height, ranges[ranges.size / 20]) + error
            return DistanceBand(max(0.0, height - error), upper)
        }
        // 在水平面寻找包含观测的最小面积矩形，旋转光心后计算到有限内沿的距离。
        var area = Double.POSITIVE_INFINITY
        var band: DistanceBand? = null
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
            band = if (min(w, h) in 1110.0..1410.0 && max(w, h) in 2390.0..2690.0) {
                DistanceBand.fromCamera(w, h, TablePoint(-left, -top), height, error)
            } else null
        }
        return band
    }
}
