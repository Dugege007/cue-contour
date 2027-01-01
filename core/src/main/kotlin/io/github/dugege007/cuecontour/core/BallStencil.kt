package io.github.dugege007.cuecontour.core

import kotlin.math.*

/**
 * 上次球缘内外的一小圈采样。只补当前帧的局部搜索，不作为新外观标签、测距或台面定位。
 * 位置与大小先由相邻帧给出，随后必须在实时像素上同时通过纹理、内外色差和球缘检查。
 */
internal class BallStencil private constructor(private val pixels: IntArray) {
    companion object {
        private val ring = List(20) { i -> Vec(cos(i*PI/10),sin(i*PI/10)) }
        private val samples = buildList {
            for (j in -3..3) for (i in -3..3)
                if (i*i+j*j <= 10) add(Vec(i*.24,j*.24))
            for (v in ring) add(v*.905)
            for (v in ring) add(v*1.18)
        }

        fun read(photo: TablePhoto,p: ImagePoint,r: Double): BallStencil? {
            if (r < 4 || !border(photo,p,r)) return null
            return BallStencil(IntArray(samples.size) { i ->
                val v = samples[i]
                photo.pixel((p.xPx+r*v.x).toInt(),(p.yPx+r*v.y).toInt())
            })
        }

        private fun border(photo: TablePhoto,p: ImagePoint,r: Double) =
            p.xPx > r*1.2 && p.yPx > r*1.2 && p.xPx+r*1.2 < photo.info.widthPx && p.yPx+r*1.2 < photo.info.heightPx
    }

    private fun cost(photo: TablePhoto,p: ImagePoint,r: Double): Double {
        if (!border(photo,p,r)) return 500.0
        var score = 0
        for (i in samples.indices) {
            val v = samples[i]
            val q = photo.pixel((p.xPx+r*v.x).toInt(),(p.yPx+r*v.y).toInt())
            score += min(135,channelDifference(q,pixels[i]))
        }
        return score.toDouble()/pixels.size
    }

    /** 当前球面和边缘应一起移动。部分圆弧合并时，用前一帧在本帧做局部复查。 */
    fun recheck(
        photo: TablePhoto, cloth: Cloth, k: CameraIntrinsics, candidate: BallOutline,
        seed: ImagePoint, radius: Double, previous: SurfaceKey, original: SurfaceKey,
    ): BallOutline? {
        val distance = cost(photo,candidate.point,candidate.radius)
        if (distance <= 32.0 || candidate.quality >= .65) return candidate
        val preferred = find(photo,cloth,k,seed,radius,previous,original)
        if (preferred != null && preferred.point.span(candidate.point) > max(1.0,radius*.16) &&
            preferred.point.span(seed) < candidate.point.span(seed)+radius*.17 &&
            cost(photo,preferred.point,preferred.radius) < distance*.78) {
            // 弱匹配仅支持球缘显示，不进入相对距离与号码证据。
            return BallOutline(preferred.point,preferred.radius,preferred.key,
                min(.39,preferred.quality),preferred.residualPx)
        }
        if (distance > 67 && candidate.quality < .55 && candidate.point.span(seed) > .28*radius+1) return null
        return candidate
    }

    fun find(
        photo: TablePhoto, cloth: Cloth, k: CameraIntrinsics, seed: ImagePoint, expected: Double,
        previous: SurfaceKey, original: SurfaceKey,
    ): BallOutline? {
        if (expected !in 4.5..105.0 || !photo.info.includes(seed)) return null
        var best = seed
        var r = expected
        var score = cost(photo,seed,r)
        fun probe(p: ImagePoint, radius: Double) {
            if (seed.span(p) > expected*.68+1.5) return
            val c = cost(photo,p,radius)+2.5*seed.span(p)/expected+12*abs(radius/expected-1)
            if (c < score) {
                best = p
                r = radius
                score = c
            }
        }
        val step = max(1.5,.23*expected)
        for (i in -2..2) for (j in -2..2)
            if (i != 0 || j != 0) probe(ImagePoint(seed.xPx+i*step,seed.yPx+j*step),expected)
        if (score > 73.0) return null
        for (s in listOf(.47,.21)) {
            val p = best
            val radius = r
            for (i in -1..1) for (j in -1..1) {
                val at = ImagePoint(p.xPx+i*s*step,p.yPx+j*s*step)
                for (scale in listOf(.0,-.17*s,.17*s)) probe(at,radius*(1+scale))
            }
        }
        if (score > 54.0) return null
        val key = SurfaceKey.read(photo,best,r) ?: return null
        if (previous.difference(key) > .31 || original.difference(key) > .52) return null
        val fit = BallOutline.at(photo,k,cloth,best,r)
        if (fit != null && fit.point.span(best) <= max(r*.26,1.8) && fit.radius/r in .81..1.19 &&
            previous.difference(fit.key) < .34 && original.difference(fit.key) < .53) return fit
        // 贴球或阴影会破坏部分径向拟合。其余可见的当前轮廓只用于显示，质量上限低于读号阈值。
        var inside = 0
        var edges = 0
        var mask = 0
        var opposite = 0
        for ((i,v) in ring.withIndex()) {
            fun at(m: Double) = photo.pixel(floor(best.xPx+r*m*v.x).toInt(),floor(best.yPx+r*m*v.y).toInt())
            val inner = at(.61)
            if (inner == 0 || cloth.background(inner)) continue
            inside++
            val outer = at(1.34)
            if (cloth.background(outer) && channelDifference(inner,outer) >= 68 &&
                channelDifference(at(.83),at(1.19)) >= 60) {
                edges++
                if (i >= 10 && mask and (1 shl (i-10)) != 0) opposite++
                mask = mask or (1 shl i)
            }
        }
        if (inside < 14 || edges < 8 || opposite < 1 || score > 47.0) return null
        return BallOutline(best,r,key,.39,r*.22)
    }
}
