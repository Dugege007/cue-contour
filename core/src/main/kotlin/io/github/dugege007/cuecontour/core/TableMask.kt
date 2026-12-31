package io.github.dugege007.cuecontour.core

import kotlin.math.ceil

/** 像素中心采样。多边形外、遮挡、无法判明归属的区域都不可见。 */
class TableMask private constructor(val info: FrameInfo, private val pixels: BooleanArray) {
    val isEmpty get() = pixels.none { it }

    fun contains(x: Int, y: Int): Boolean =
        x in 0 until info.widthPx && y in 0 until info.heightPx && pixels[y * info.widthPx + x]

    fun contains(point: ImagePoint): Boolean =
        point.xPx >= 0 && point.yPx >= 0 && contains(point.xPx.toInt(), point.yPx.toInt())

    fun overlaps(other: TableMask): Boolean {
        require(other.info == info)
        return pixels.indices.any { pixels[it] && other.pixels[it] }
    }

    fun excluding(others: List<TableMask>): TableMask {
        if (others.isEmpty()) return this
        val copy = pixels.copyOf()
        for (other in others) {
            require(other.info == info)
            for (i in copy.indices) if (other.pixels[i]) copy[i] = false
        }
        return TableMask(info, copy)
    }

    fun intersect(other: TableMask): TableMask {
        require(other.info == info)
        return TableMask(info, BooleanArray(pixels.size) { pixels[it] && other.pixels[it] })
    }

    /** 只用于测距粗分。保留源遮挡边界用于排除邻桌，增量必须与本桌可见区四连通。 */
    internal fun connectedRim(visible: TableMask, supported: (Int, Int) -> Boolean): Pair<TableMask,TableMask> {
        require(visible.info == info)
        val w = info.widthPx
        val checked = pixels.copyOf()
        val included = visible.pixels.copyOf()
        val queue = IntArray(pixels.size)
        var count = 0
        for (i in included.indices) if (included[i]) {
            require(pixels[i])
            queue[count++] = i
        }
        val original = count
        fun admit(index: Int) {
            if (index !in checked.indices || checked[index]) return
            checked[index] = true
            if (!supported(index % w, index / w)) return
            included[index] = true
            queue[count++] = index
        }
        var read = 0
        while (read < count) {
            val p = queue[read++]
            if (p % w > 0) admit(p - 1)
            if (p % w < w - 1) admit(p + 1)
            admit(p - w)
            admit(p + w)
            if (count - original > original) return this to visible
        }
        if (count == original) return this to visible
        val region = pixels.copyOf()
        for (i in original until count) region[queue[i]] = true
        return TableMask(info,region) to TableMask(info,included)
    }

    fun retaining(test: (x: Int, y: Int) -> Boolean): TableMask {
        val copy = pixels.copyOf()
        for (i in copy.indices) {
            if (copy[i]) copy[i] = test(i % info.widthPx, i / info.widthPx)
        }
        return TableMask(info, copy)
    }

    companion object {
        fun polygon(info: FrameInfo, outline: List<ImagePoint>): TableMask {
            require(outline.size >= 3)
            require(info.widthPx.toLong() * info.heightPx <= Int.MAX_VALUE)
            val bits = BooleanArray(info.widthPx * info.heightPx)
            val hits = DoubleArray(outline.size)
            fun limit(x: Double) = ceil(x - .5).toInt().coerceIn(0, info.widthPx)
            for (row in 0 until info.heightPx) {
                val y = row + .5
                var count = 0
                var a = outline.last()
                for (b in outline) {
                    if ((a.yPx > y) != (b.yPx > y)) {
                        hits[count++] = a.xPx + (b.xPx - a.xPx) * ((y - a.yPx) / (b.yPx - a.yPx))
                    }
                    a = b
                }
                hits.sort(0, count)
                val base = row * info.widthPx
                for (i in 0 until count step 2) {
                    bits.fill(true, base + limit(hits[i]), base + limit(hits[i + 1]))
                }
            }
            return TableMask(info, bits)
        }
    }
}
