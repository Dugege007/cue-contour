package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** 只用多点的低饱和中性亮部检测大的灯光变化。证据稀少时不更新、不校正图像。 */
class TableLight {
    private var redBlue: Double? = null
    private var segment = 0
    private var count = 0

    fun measure(photo: TablePhoto): Int {
        val samples = mutableListOf<Int>()
        val step = max(4,max(photo.info.widthPx,photo.info.heightPx)/64)
        for (j in step until photo.info.heightPx-step step step) for (i in step until photo.info.widthPx-step step step) {
            val pixel = photo.pixel(i,j)
            val a = pixel shr 16 and 255
            val b = pixel shr 8 and 255
            val c = pixel and 255
            val high = maxOf(a,b,c)
            val low = minOf(a,b,c)
            if (low >= 144 && high < 246 && high-low <= 60) samples += a-c
        }
        if (samples.size >= 16) {
            val next = samples.sorted()[samples.size/2].toDouble()
            val old = redBlue
            if (old == null) redBlue = next
            else if (abs(next-old) > 25.0) {
                if (++count >= 2) { segment++; redBlue = next; count = 0 }
            } else { count = 0; redBlue = .93*old+.07*next }
        }
        return segment
    }
}
