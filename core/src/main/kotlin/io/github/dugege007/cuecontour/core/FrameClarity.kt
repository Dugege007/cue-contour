package io.github.dugege007.cuecontour.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 只比较同一短时取景内的相对锐度。没有绝对清晰度或识球正确率的含义。 */
sealed interface FrameClarity {
    data class Measured internal constructor(val score: Double, val edges: Int) : FrameClarity

    enum class Rejected : FrameClarity { NO_CLOTH, MULTIPLE, CLIPPED, TOO_SMALL, NO_EDGES }

    companion object {
        const val TIE = .015

        fun measure(photo: TablePhoto): FrameClarity {
            val regions = ClothAssist.regions(photo)
            if (regions.isEmpty()) return Rejected.NO_CLOTH
            val cloth = regions.singleOrNull() ?: return Rejected.MULTIPLE
            if (cloth.clipped) return Rejected.CLIPPED
            if (cloth.support < 1.0 / 16) return Rejected.TOO_SMALL
            return EdgeSample(photo, cloth).read()
        }
    }
}

private class EdgeSample(private val photo: TablePhoto, cloth: ClothPatch) {
    private val area = TableMask.polygon(photo.info, cloth.outline)
    private val bins = IntArray(101)
    private var edges = 0

    fun read(): FrameClarity {
        val w = photo.info.widthPx
        val h = photo.info.heightPx
        val stride = max(1, max(w,h) / 192)
        for (y in stride / 2 until h step stride) {
            for (x in 0 until w - 8 step 4) measure(x,y,1,0)
        }
        for (x in stride / 2 until w step stride) {
            for (y in 0 until h - 8 step 4) measure(x,y,0,1)
        }
        if (edges < 8) return FrameClarity.Rejected.NO_EDGES
        // 截去两端少量孤立高光、压缩噪声和软阴影。
        val trim = edges / 5
        var count = 0
        var sum = .0
        for ((value, n) in bins.withIndex()) {
            val kept = min(count + n, edges - trim) - max(count, trim)
            if (kept > 0) sum += value * kept
            count += n
        }
        return FrameClarity.Measured(sum / (100.0 * (edges - 2 * trim)),edges)
    }

    // 仅计台布内部跨色边缘。色差集中在一两像素时较陡，运动模糊会把它摊到多步。
    private fun measure(x: Int, y: Int, dx: Int, dy: Int) {
        val endX = x + 8 * dx
        val endY = y + 8 * dy
        if (!area.contains(x,y) || !area.contains(endX,endY)) return
        val first = photo.pixel(x,y)
        val last = photo.pixel(endX,endY)
        val change = contrast(first,last)
        if (change < 90 || ClothAssist.isClothColor(first) == ClothAssist.isClothColor(last)) return
        var peak = 0
        var total = 0
        var prior = first
        if (!photo.visible(x,y)) return
        for (step in 1..8) {
            val px = x + step * dx
            val py = y + step * dy
            if (!photo.visible(px,py)) return
            val next = photo.pixel(px,py)
            val difference = contrast(prior,next)
            peak = max(peak,difference)
            total += difference
            prior = next
        }
        if (total > change * 1.5 + 18) return
        bins[(100 * peak + total / 2) / total]++
        edges++
    }

    private fun contrast(a: Int, b: Int) =
        abs((a and 255) - (b and 255)) +
            abs((a shr 8 and 255) - (b shr 8 and 255)) +
            abs((a shr 16 and 255) - (b shr 16 and 255))
}
