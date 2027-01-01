package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** 独立于号码和类别的颜色、亮度轮廓。只用于短时匹配，不能投票给球号。 */
internal data class SurfaceKey(
    val red: Double, val green: Double, val blue: Double, val pale: Double,
    val pigment: Double = .0, val shadow: Double = .0, val vivid: Double = .0,
    val chroma: Vec3? = null,
) {
    fun difference(other: SurfaceKey): Double {
        // 亮斑和暗面混合后，黑球与紧贴的彩球均值可能相近。保留内圈有明确彩色的点数。
        if (max(pigment,other.pigment) > .41 && min(pigment,other.pigment) < .11) return 1.0
        // 台布倒影让黑球也带色，两颗贴球转到前后遮挡时平均值会接近。
        // 深色主体消失且出现成片高饱和表面时宁可断开，不能把邻球的号码接走。
        fun lostDark(a: SurfaceKey,b: SurfaceKey) = a.shadow >= .53 && a.vivid <= .22 &&
            b.shadow < .42 && b.vivid >= .30
        if (lostDark(this,other) || lostDark(other,this)) return 1.0
        val dr = red-other.red
        val dg = green-other.green
        val db = blue-other.blue
        val gray = (dr+dg+db)/3
        return (abs(dr-gray)+abs(dg-gray)+abs(db-gray)+.46*abs(gray))/190 +
            .38*abs(pale-other.pale)
    }

    companion object {
        fun read(photo: TablePhoto, p: ImagePoint, r: Double): SurfaceKey? {
            var red = 0
            var green = 0
            var blue = 0
            var pale = 0
            var pigment = 0
            var shadow = 0
            var vivid = 0
            var cr = 0
            var cg = 0
            var cb = 0
            var n = 0
            for (y in -3..3) for (x in -3..3) {
                if (x*x+y*y > 10) continue
                val rgb = photo.pixel(floor(p.xPx+x*r*.22).toInt(),floor(p.yPx+y*r*.22).toInt())
                if (rgb == 0) continue
                val a = rgb shr 16 and 255
                val b = rgb shr 8 and 255
                val c = rgb and 255
                if (minOf(a,b,c) > 160 && maxOf(a,b,c)-minOf(a,b,c) < 48) pale++
                val high = maxOf(a,b,c)
                val spread = high-minOf(a,b,c)
                if (spread >= max(27.0,high*.235)) pigment++
                if (high < 100) shadow++
                if (spread > max(60.0,high*.47)) {
                    vivid++
                    val weight = spread*spread
                    cr += a*weight
                    cg += b*weight
                    cb += c*weight
                }
                red += a
                green += b
                blue += c
                n++
            }
            if (n < 29) return null
            val s = 1.0/n
            // 单独保存主体色方向。转到花球另一侧时，白带面积会改变整体亮度。
            val hue = if (vivid < 5) null else {
                val gray = (cr+cg+cb)/3.0
                Vec3(cr-gray,cg-gray,cb-gray).takeIf { it.length > 1.0 }?.unit
            }
            return SurfaceKey(red*s,green*s,blue*s,pale*s,pigment*s,shadow*s,vivid*s,hue)
        }
    }
}

/** 仅量本帧实际可见的球缘。半径是经过视场偏心修正的短半径，不从球位图反推。 */
internal class BallOutline(
    val point: ImagePoint, val radius: Double, val key: SurfaceKey,
    val quality: Double, val residualPx: Double,
) {
    companion object {
        private val axis = List(24) { Vec(cos(it*PI/12),sin(it*PI/12)) }

        fun candidates(
            photo: TablePhoto, k: CameraIntrinsics, cloth: Cloth,
            nearby: (ImagePoint,Double) -> Boolean,
        ): List<BallOutline> {
            val grid = Grid(photo,420)
            val w = grid.w
            val x = photo.info.widthPx.toDouble()
            val y = photo.info.heightPx.toDouble()
            val rect = listOf(ImagePoint(.0,.0),ImagePoint(x,.0),ImagePoint(x,y),ImagePoint(.0,y))
            val d = LiveBallDetector.distance(grid,rect,cloth)
            val result = mutableListOf<BallOutline>()
            var trials = 0
            for (i in w+1 until d.size-w-1) {
                val n = d[i]
                if (n < 5 || n < d[i-1] || n <= d[i+1] || n < d[i-w] || n <= d[i+w]) continue
                val p = grid.point(i)
                val r = n*grid.step/3
                if (r !in 3.25..min(x,y)*.41 || !nearby(p,r)) continue
                if (++trials > 80) break
                if (result.any { it.point.span(p) < it.radius*.75 }) continue
                val fit = at(photo,k,cloth,p,r) ?: continue
                if (result.none { it.point.span(fit.point) < .80*(it.radius+fit.radius) }) result += fit
                if (result.size >= 32) break
            }
            return result
        }

        fun at(photo: TablePhoto, k: CameraIntrinsics, cloth: Cloth, seed: ImagePoint, r: Double): BallOutline? {
            if (r < 3 || !r.isFinite() || r > min(photo.info.widthPx,photo.info.heightPx)*.45) return null
            val uv = k.normalized(seed)
            val stretch = DoubleArray(24) {
                val slope = axis[it].dot(uv)
                1/sqrt(1-slope*slope/(1+uv.dot(uv)))
            }
            var x = seed.xPx
            var y = seed.yPx
            var radius = r
            val lengths = DoubleArray(24)
            repeat(3) { pass ->
                var xx = .0
                var xy = .0
                var yy = .0
                var bx = .0
                var by = .0
                var strong = 0
                var count = 0
                var mask = 0
                var opposite = 0
                var inside = 0
                for ((i,unit) in axis.withIndex()) {
                    fun sample(t: Double) = photo.pixel(floor(x+unit.x*t).toInt(),floor(y+unit.y*t).toInt())
                    val projected = radius*stretch[i]
                    val inner = sample(projected*.59)
                    if (inner == 0 || cloth.background(inner)) continue
                    inside++
                    if (!cloth.background(sample(projected*1.36))) continue
                    var before = inner
                    var best = 10.0
                    var edge = .0
                    var dist = projected*.60
                    while (dist < projected*1.46) {
                        dist += 1.0
                        val rgb = sample(dist)
                        if (rgb == 0) break
                        if (cloth.background(rgb) && !cloth.background(before)) {
                            val change = abs((dist-.5)/projected-1)
                            if (change < best && channelDifference(sample(dist+1),inner) >= 55) {
                                edge = (dist-.5)/stretch[i]
                                best = change
                            }
                        }
                        before = rgb
                    }
                    if (best > (if (pass == 0) .45 else .29)+.55/radius) continue
                    mask = mask or (1 shl i)
                    if (i >= 12 && mask and (1 shl (i-12)) != 0) opposite++
                    lengths[count++] = edge
                    if (channelDifference(sample(edge*stretch[i]-1.1),sample(edge*stretch[i]+1.1)) >= 61) strong++
                    xx += unit.x*unit.x
                    xy += unit.x*unit.y
                    yy += unit.y*unit.y
                    bx += unit.x*(edge-radius)
                    by += unit.y*(edge-radius)
                }
                if (inside < 16 || count < 10 || opposite < 2 || strong < 6) return null
                val det = xx*yy-xy*xy
                if (det < 12) return null
                lengths.sort(0,count)
                val measured = (lengths[(count-1)/2]+lengths[count/2])*.5
                if (measured/r !in .64..1.39) return null
                if (pass == 2) {
                    val residual = max(measured-lengths[count/5],lengths[count-1-count/5]-measured)
                    if (residual > .13*measured+.59 || strong*2 < count) return null
                    val p = ImagePoint(x,y)
                    val key = SurfaceKey.read(photo,p,measured) ?: return null
                    val quality = (.42*count/24+.28*strong/24+.30*opposite/12)/
                        (1+.24*residual/max(1.0,measured*.056))
                    return BallOutline(p,measured,key,quality,residual)
                }
                x += (bx*yy-by*xy)/det
                y += (by*xx-bx*xy)/det
                if (hypot(x-seed.xPx,y-seed.yPx) > r*.67) return null
                radius = measured
            }
            return null
        }
    }
}

internal fun ImagePoint.span(other: ImagePoint) = hypot(xPx-other.xPx,yPx-other.yPx)
