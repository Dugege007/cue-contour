package io.github.dugege007.cuecontour.core

import kotlin.math.*

enum class PaintBand { SOLID, STRIPE, UNCLEAR }

/** 颜色和白带来自同一表面测量，不作为两个独立视角。颜色零点红，色相以度表示。 */
data class BallSurface(
    val hue: Double, val saturation: Double, val brightness: Double, val band: PaintBand,
    val quality: Double, val colorFraction: Double, val whiteFraction: Double,
) {
    init {
        require(hue in .0..360.0)
        require(listOf(saturation,brightness,quality,colorFraction,whiteFraction).all { it in .0..1.0 })
    }

    fun proximity(other: BallSurface): Double {
        val d = circular(hue,other.hue)
        return exp(-.5*((d/15).pow(2)+((saturation-other.saturation)/.28).pow(2)+
            ((brightness-other.brightness)/.34).pow(2)))
    }

    companion object {
        const val VERSION = 2
        internal fun circular(a: Double, b: Double) = min(abs(a-b),360-abs(a-b))

        fun measure(photo: TablePhoto, at: ImagePoint, radiusPx: Double): BallSurface? {
            val r = radiusPx
            if (r !in 5.5..250.0 || !photo.info.includes(at)) return null
            val hist = IntArray(72)
            val sat = DoubleArray(72)
            val level = DoubleArray(72)
            val colored = IntArray(16)
            val pale = IntArray(16)
            var white = 0
            var total = 0
            var allColor = 0
            var nonblack = 0
            val step = max(1.0,r/18)
            val half = (.91*r/step).toInt()
            for (i in -half..half) for (j in -half..half) {
                val u = i*step/r
                val v = j*step/r
                val d = u*u+v*v
                if (d > .83) continue
                val c = photo.pixel(floor(at.xPx+u*r).toInt(),floor(at.yPx+v*r).toInt())
                if (c == 0) return null
                total++
                val red = c shr 16 and 255
                val green = c shr 8 and 255
                val blue = c and 255
                val high = maxOf(red,green,blue)
                val low = minOf(red,green,blue)
                if (high < 45) continue
                nonblack++
                val diff = high-low
                val sector = if (d > .39) ((atan2(v,u)+PI)*(8/PI)).toInt()%16 else -1
                if (low >= 141 && diff <= max(25.0,high*.17)) {
                    white++
                    if (sector >= 0) pale[sector]++
                    continue
                }
                if (diff < 34 || diff < high*.19 || high < 58) continue
                val hue = when (high) {
                    red -> (green-blue).toDouble()/diff
                    green -> 2.0+(blue-red).toDouble()/diff
                    else -> 4.0+(red-green).toDouble()/diff
                }
                val bin = ((hue+6)*12).roundToInt()%72
                hist[bin]++
                level[bin] += high/255.0
                sat[bin] += diff.toDouble()/high
                allColor++
                if (sector >= 0) colored[sector]++
            }
            if (nonblack < .56*total || allColor < .13*total) return null
            fun bucket(i: Int) = hist[(i+72)%72]
            val mode = (0..71).maxBy { bucket(it-1)+2*bucket(it)+bucket(it+1) }
            var mass = 0
            var value = .0
            var purity = .0
            var angle = .0
            for (i in -4..4) {
                val bin = (mode+i+72)%72
                mass += hist[bin]
                value += level[bin]
                purity += sat[bin]
                angle += hist[bin]*(mode+i)*5
            }
            if (mass < .13*total || mass < .72*allColor) return null
            val whiteRatio = white.toDouble()/total
            val paint = mass.toDouble()/total
            val enough = max(1.0,.008*total)
            val rimWhite = pale.indices.count { pale[it] >= enough && pale[it] > colored[it] }
            val rimColor = colored.indices.count { colored[it] >= enough && colored[it] > pale[it] }
            val connected = (0 until 16).count { a ->
                (0..2).all { pale[(a+it)%16] >= enough && pale[(a+it)%16] > colored[(a+it)%16] }
            }
            // 单侧大片高光可能占据半个球面。白面须分处两个方向，彩带也须在相对的边缘出现。
            fun edge(i: Int, light: Boolean): Boolean {
                val n = i%16
                val a = if (light) pale[n] else colored[n]
                val b = if (light) colored[n] else pale[n]
                return a >= enough && a > b
            }
            fun across(light: Boolean) = (0 until 16).any { i ->
                edge(i,light) && edge(i+1,light) && (7..9).any { j ->
                    edge(i+j,light) && edge(i+j+1,light)
                }
            }
            val band = when {
                // 白色必须在外圈连成弧段，孤立号码底、中央高光或仅见白面都不足以判花色。
                rimWhite >= 4 && connected >= 2 && rimColor >= 2 && whiteRatio >= .20 &&
                    paint >= .15 && across(true) && across(false) -> PaintBand.STRIPE
                rimColor >= 12 && paint >= .63 && rimWhite <= 2 && whiteRatio <= .224 -> PaintBand.SOLID
                else -> PaintBand.UNCLEAR
            }
            val quality = (.42*mass/allColor + .36*min(1.0,paint/.44) + .22*min(1.0,r/20))*
                min(1.0,nonblack/(.84*total))
            return BallSurface((angle/mass+360)%360,(purity/mass).coerceIn(.0,1.0),
                (value/mass).coerceIn(.0,1.0),band,quality.coerceIn(.0,1.0),paint,whiteRatio)
        }
    }
}

/** 配色只会生成候选。既保留同色两种花型，也允许不在字典中的球套。 */
internal object PoolColors {
    const val VERSION = 1
    private data class Reference(val families: Set<Int>, val h: Double, val s: Double, val v: Double, val range: Double)
    private val samples = listOf(
        Reference(setOf(1),55.0,.84,.98,11.0), Reference(setOf(2),225.0,.78,.78,19.0),
        Reference(setOf(3),356.0,.76,.91,12.0), Reference(setOf(4),278.0,.70,.59,17.0),
        Reference(setOf(4),344.0,.35,.96,21.0), Reference(setOf(5),28.0,.78,.98,10.0),
        Reference(setOf(4,5),274.0,.40,.92,18.0), Reference(setOf(6),144.0,.65,.51,25.0),
        Reference(setOf(7),354.0,.66,.45,18.0), Reference(setOf(7),25.0,.57,.60,15.0),
    )
    fun matches(surface: BallSurface): Map<Int,Double> {
        val result = mutableMapOf<Int,Double>()
        for (ref in samples) {
            val dh = BallSurface.circular(surface.hue,ref.h)/ref.range
            val ds = (surface.saturation-ref.s)/.29
            val dv = (surface.brightness-ref.v)/.30
            val score = exp(-.5*(dh*dh+ds*ds+dv*dv))
            for (family in ref.families) result[family] = max(result[family] ?: .0,score)
        }
        return result.filterValues { it >= .16 }
    }
}
