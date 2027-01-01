package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** 已连续定位的台面内搜索球心。仅供预览，不绕过定格原图的多桌检查。 */
internal object LiveBallDetector {
    private val axes = List(24) { i -> Vec(cos(i*PI/12),sin(i*PI/12)) }

    fun find(photo: TablePhoto, camera: CameraCalibration, tone: Int): List<LocatedBall> {
        require(photo.info == camera.info)
        val table = camera.table
        val outline = listOf(PocketId.TOP_LEFT,PocketId.TOP_RIGHT,PocketId.BOTTOM_RIGHT,PocketId.BOTTOM_LEFT)
            .map { camera.ballPixel(table.pockets.getValue(it).entry) }
        val felt = Grid(photo,128).felt(outline) ?: return emptyList()
        if (abs(felt.tone-tone) > 5) return emptyList()
        val grid = Grid(photo,400)
        val native = Grid(photo,max(photo.info.widthPx,photo.info.heightPx))
        val dist = distance(grid,outline,felt)
        val candidates = mutableListOf<LocatedBall>()
        val w = grid.w
        for (i in w+1 until dist.size-w-1) {
            val peak = dist[i]
            if (peak < 5 || peak < dist[i-1] || peak <= dist[i+1] || peak < dist[i-w] || peak <= dist[i+w]) continue
            val point = ImagePoint(floor((i%w+.5)*grid.step)+.5,floor((i/w+.5)*grid.step)+.5)
            val initial = camera.ballAt(point) ?: continue
            val r = camera.radiusPx(initial)
            if (r !in 3.0..105.0) continue
            val fit = peak*grid.step/(3*r)
            if (fit !in .50..1.50) continue
            val at = refine(photo,felt,point,r,camera.focalPx)
            if (!photo.info.includes(at)) continue
            val center = camera.ballAt(at) ?: continue
            val toSide = min(min(center.xMm,table.widthMm-center.xMm),min(center.yMm,table.heightMm-center.yMm))
            if (toSide < table.ballDiameterMm*.23) continue
            if (!distinctFromRail(photo,camera,center,at,r)) continue
            val index = at.yPx.toInt()*native.w+at.xPx.toInt()
            val (coverage,kind) = native.appearance(index,r,felt,requiredSurround=.34) ?: continue
            if (toSide < table.ballDiameterMm*2.1) {
                // 袋口、库边的暗缝也有距离峰。近库目标需在相反方向量得圆弧，不能只凭一个暗块。
                val pocket = table.pockets.values.any {
                    center.distanceTo(it.entry) < it.openingMm*.5 + table.ballDiameterMm
                }
                if (!bounded(photo,felt,at,r,pocket)) continue
            }
            val score = .75*coverage + .25*(1-abs(fit-1))
            if (score < .65) continue
            candidates += LocatedBall(center,BallObservation(at,kind,score.coerceIn(.0,1.0)))
        }
        return ClothAssist.keepCandidates(candidates,table.ballDiameterMm,camera)
    }

    /** 远端库底的阴影也可能在上下两边有弧形边缘。沿最近的库边，左右都要看到球的终点。 */
    internal fun distinctFromRail(
        photo: TablePhoto, camera: CameraCalibration, center: TablePoint, at: ImagePoint, radius: Double,
    ): Boolean {
        val spec = camera.table
        val dx = min(center.xMm,spec.widthMm-center.xMm)
        val dy = min(center.yMm,spec.heightMm-center.yMm)
        if (min(dx,dy) >= spec.ballDiameterMm*2.4) return true
        val next = camera.ballPixel(center + if (dx < dy) Vec(.0,1.0) else Vec(1.0,.0))
        val along = Vec(next.xPx-at.xPx,next.yPx-at.yPx)
        if (along.length < 1e-5) return false
        val axis = along.unit*radius
        for (sign in listOf(-1,1)) {
            var ends = 0
            for (j in -2..2) {
                fun sample(k: Double) = photo.pixel(
                    floor(at.xPx+axis.x*sign*k-axis.y*j*.21).toInt(),
                    floor(at.yPx+axis.y*sign*k+axis.x*j*.21).toInt(),
                )
                val inside = sample(.60)
                val outside = sample(1.49)
                if (inside != 0 && outside != 0 && channelDifference(inside,outside) >= 64) ends++
            }
            if (ends < 2) return false
        }
        return true
    }

    private fun bounded(photo: TablePhoto, felt: Cloth, p: ImagePoint, r: Double, pocket: Boolean): Boolean {
        var sides = 0
        var opposite = 0
        var mask = 0
        for ((i,axis) in axes.withIndex()) {
            fun sample(t: Double) = photo.pixel(floor(p.xPx+axis.x*t*r).toInt(),floor(p.yPx+axis.y*t*r).toInt())
            if (felt.background(sample(.63)) || !felt.background(sample(1.43))) continue
            sides++
            if (i >= 12 && mask and (1 shl (i-12)) != 0) opposite++
            mask = mask or (1 shl i)
        }
        return if (pocket) opposite >= 4 && sides >= 16 else opposite >= 2 && sides >= 10
    }

    /** 扫描线与球心平面相交的区间。使用 3、4 倒角距离，只在该区间计算两趟。 */
    internal fun distance(grid: Grid, polygon: List<ImagePoint>, felt: Cloth): IntArray {
        val w = grid.w
        val left = IntArray(grid.h)
        val right = IntArray(grid.h)
        val d = IntArray(grid.size)
        for (y in 1 until grid.h-1) {
            val v = (y+.5)*grid.step
            var lo = Double.POSITIVE_INFINITY
            var hi = Double.NEGATIVE_INFINITY
            for (i in 0..3) {
                val a = polygon[i]
                val b = polygon[(i+1)%4]
                if ((a.yPx>v) == (b.yPx>v)) continue
                val x = a.xPx+(b.xPx-a.xPx)*(v-a.yPx)/(b.yPx-a.yPx)
                lo = min(lo,x)
                hi = max(hi,x)
            }
            if (hi <= lo) continue
            val first = max(1,ceil(lo/grid.step-.5).toInt())
            val last = min(w-2,floor(hi/grid.step-.5).toInt())
            if (first > last) continue
            left[y] = y*w+first
            right[y] = y*w+last+1
            for (j in left[y] until right[y]) {
                if (felt.background(grid[j])) continue
                d[j] = min(3+min(d[j-1],d[j-w]),4+min(d[j-w-1],d[j-w+1]))
            }
        }
        for (y in grid.h-2 downTo 1) for (j in right[y]-1 downTo left[y]) {
            if (d[j] == 0) continue
            d[j] = minOf(d[j],3+min(d[j+1],d[j+w]),4+min(d[j+w-1],d[j+w+1]))
        }
        return d
    }

    /** 从粗峰向外找球面到台布的过渡。按各个方向的边缘偏差联合校正两次。 */
    internal fun refine(photo: TablePhoto, felt: Cloth, seed: ImagePoint, r: Double, f: Double): ImagePoint {
        val u = (seed.xPx-photo.info.widthPx*.5)/f
        val v = (seed.yPx-photo.info.heightPx*.5)/f
        var cx = seed.xPx
        var cy = seed.yPx
        repeat(2) {
            var xx = .0
            var xy = .0
            var yy = .0
            var bx = .0
            var by = .0
            for (axis in axes) {
                val slope = axis.x*u+axis.y*v
                val radius = r/sqrt(1-slope*slope/(1+u*u+v*v))
                var best = .0
                var delta = .0
                var before = 0
                val first = max(1.0,radius*.52)
                for (i in 0..ceil(radius*1.55-first).toInt()) {
                    val len = first+i
                    val rgb = photo.pixel(floor(cx+axis.x*len).toInt(),floor(cy+axis.y*len).toInt())
                    if (rgb == 0) break
                    if (before != 0 && felt.background(rgb) && !felt.background(before)) {
                        val shift = len-.5-radius
                        val weight = 1/(1+(shift/(radius*.35)).pow(2))
                        if (weight > best) {
                            best = weight
                            delta = shift
                        }
                    }
                    before = rgb
                }
                xx += best*axis.x*axis.x
                xy += best*axis.x*axis.y
                yy += best*axis.y*axis.y
                bx += best*axis.x*delta
                by += best*axis.y*delta
            }
            val det = xx*yy-xy*xy
            if (det < 9) return@repeat
            val x = cx+(bx*yy-by*xy)/det
            val y = cy+(by*xx-bx*xy)/det
            if (hypot(x-seed.xPx,y-seed.yPx) > r*.60) return@repeat
            cx = x
            cy = y
        }
        return ImagePoint(cx,cy)
    }
}
