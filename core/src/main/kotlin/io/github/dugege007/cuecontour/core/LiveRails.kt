package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** 颜色只用来找直线。台布面积、像素高低和画面中心均不能作为远近排序。 */
internal class LiveRails(
    val tone: Int, val center: Vec, val coverage: Double, measure: () -> List<Edge>,
) {
    // 小色块只在可能与已解出的台布同色、需要排除邻桌时才测边。
    val edges by lazy(LazyThreadSafetyMode.NONE,measure)

    /** 法向指向台面内部。端点由可见像素给出，不能把裁剪处当作角袋。 */
    class Edge(val normal: Vec, val offset: Double, val hits: List<Vec>) {
        fun distance(p: Vec) = normal.dot(p) - offset
        fun intersection(other: Edge): Vec? {
            val det = normal.cross(other.normal)
            if (abs(det) < .12) return null
            return (normal.right * other.offset - other.normal.right * offset) * (1.0 / det)
        }
    }

    class Hint(val tone: Int, val edges: List<Edge>)

    companion object {
        @JvmOverloads
        fun find(photo: TablePhoto, hint: Hint? = null, dense: Boolean = false): List<LiveRails> {
            val target = if (dense) 400 else 240
            val step = max(1, (max(photo.info.widthPx, photo.info.heightPx)+target/2-1) / target)
            val w = photo.info.widthPx / step
            val h = photo.info.heightPx / step
            if (min(w,h) < 45) return emptyList()
            val pitch = w+2
            val grid = photo.clothGrid(step)
            val queue = IntArray(w*h)
            val patches = mutableListOf<LiveRails>()
            for (start in grid.indices) {
                val seed = grid[start]
                if (seed <= 0) continue
                // 正色调范围 15..49。边界与已访问点均不再入队，负号保留原色用于投票。
                val low = max(1,seed-5)
                val high = seed+5
                var head = 0
                var end = 1
                grid[start] = -seed
                queue[0] = start
                while (head < end) {
                    val i = queue[head++]
                    val left = grid[i-1]
                    if (left in low..high) {
                        grid[i-1] = -left
                        queue[end++] = i-1
                    }
                    val right = grid[i+1]
                    if (right in low..high) {
                        grid[i+1] = -right
                        queue[end++] = i+1
                    }
                    val up = grid[i-pitch]
                    if (up in low..high) {
                        grid[i-pitch] = -up
                        queue[end++] = i-pitch
                    }
                    val down = grid[i+pitch]
                    if (down in low..high) {
                        grid[i+pitch] = -down
                        queue[end++] = i+pitch
                    }
                }
                if (end < queue.size / 60) continue
                val left = IntArray(h) { w }
                val right = IntArray(h) { -1 }
                val top = IntArray(w) { h }
                val bottom = IntArray(w) { -1 }
                var sx = .0
                var sy = .0
                val tones = IntArray(72)
                for (j in 0 until end) {
                    val index = queue[j]
                    val row = index/pitch
                    val x = index-row*pitch-1
                    val y = row-1
                    sx += x
                    sy += y
                    left[y] = min(left[y],x)
                    right[y] = max(right[y],x)
                    top[x] = min(top[x],y)
                    bottom[x] = max(bottom[x],y)
                    if (j % 8 == 0) tones[-grid[index]]++
                }
                val tone = tones.indices.maxBy { tones[it] }
                val center = Vec((sx/end + .5)*step,(sy/end + .5)*step)
                val outline = buildList {
                    for (x in top.indices) {
                        if (bottom[x] - top[x] < 4) continue
                        if (top[x] > 0) add(Vec((x+.5)*step,top[x]*step.toDouble()))
                        if (bottom[x] < h-1) add(Vec((x+.5)*step,(bottom[x]+1)*step.toDouble()))
                    }
                    for (y in left.indices) {
                        if (right[y] - left[y] < 4) continue
                        if (left[y] > 0) add(Vec(left[y]*step.toDouble(),(y+.5)*step))
                        if (right[y] < w-1) add(Vec((right[y]+1)*step.toDouble(),(y+.5)*step))
                    }
                }
                val support = end.toDouble() / queue.size
                patches += LiveRails(tone,center,support) {
                    val fast = if (hint != null && abs(hint.tone-tone) <= 5 && support >= .045) {
                        follow(hint,outline,center,step,photo,tone)
                    } else null
                    fast ?: lines(outline,center,step,photo,tone)
                }
            }
            return patches
        }

        /** 从行列两组极值取直线。房间反光、球杆、袋口凹陷和截出画面的边不参与直线外推。 */
        private fun lines(
            outline: List<Vec>, center: Vec, step: Int, photo: TablePhoto, tone: Int,
        ): List<Edge> {
            val edges = mutableListOf<Edge>()
            var points = outline
            val span = max(photo.info.widthPx, photo.info.heightPx) * .068
            repeat(5) {
                if (points.size < 12) return edges
                val stride = max(1, points.size / 23)
                var best = 0
                var line: Edge? = null
                // 同一组候选直线共用紧密坐标。剩余点即使全部投票也不可能胜出时提前结束。
                val interval = max(2,(points.size+95)/96)
                val samples = (points.size+interval-1)/interval
                val xs = DoubleArray(samples) { points[it*interval].x }
                val ys = DoubleArray(samples) { points[it*interval].y }
                val threshold = step*1.2
                for (a in points.indices step stride) for (b in a+1 until points.size step stride) {
                    val dx = points[b].x - points[a].x
                    val dy = points[b].y - points[a].y
                    val len = sqrt(dx*dx + dy*dy)
                    if (len < span * .48) continue
                    val nx = -dy / len
                    val ny = dx / len
                    val offset = nx * points[a].x + ny * points[a].y
                    var votes = 0
                    for (j in 0 until samples) {
                        if (abs(xs[j]*nx + ys[j]*ny - offset) < threshold) votes++
                        if (votes+samples-j-1 <= best) break
                    }
                    if (votes > best) {
                        best = votes
                        line = Edge(Vec(nx,ny),offset,emptyList())
                    }
                }
                val initial = line ?: return edges
                if (best < 4) return edges
                val group = points.filter { abs(initial.distance(it)) < step * 1.6 }
                points = points.filter { abs(initial.distance(it)) >= step * 2.1 }
                refine(group,center,span,step,photo,tone)?.let(edges::add)
            }
            return edges
        }

        /** 只用预测值限定搜索带。沿法向累计本帧轮廓票数，找到后从原像素重新确定方向和位置。 */
        private fun follow(
            hint: Hint, outline: List<Vec>, center: Vec, step: Int, photo: TablePhoto, tone: Int,
        ): List<Edge>? {
            val span = max(photo.info.widthPx,photo.info.heightPx)*.068
            val window = 16
            val histogram = IntArray(2*window+1)
            val measured = mutableListOf<Edge>()
            for (line in hint.edges) {
                histogram.fill(0)
                for (p in outline) {
                    val bin = (line.distance(p)/step).roundToInt()+window
                    if (bin in histogram.indices) histogram[bin]++
                }
                var peak = window
                var best = 0
                for (j in 1 until histogram.lastIndex) {
                    val count = histogram[j-1]+2*histogram[j]+histogram[j+1]
                    if (count > best) {
                        peak = j
                        best = count
                    }
                }
                if (best < 16) continue
                val shift = (peak-window)*step
                val points = outline.filter { abs(line.distance(it)-shift) < step*2.1 }
                val seed = fitLine(points,center,span) ?: continue
                if (seed.normal.dot(line.normal) < .98) continue
                val group = outline.filter { abs(seed.distance(it)) < step*1.6 }
                val edge = refine(group,center,span,step,photo,tone) ?: continue
                if (edge.normal.dot(line.normal) > .98) measured += edge
            }
            return measured.takeIf { it.size == 4 }
        }

        private fun refine(
            group: List<Vec>, center: Vec, span: Double, step: Int, photo: TablePhoto, tone: Int,
        ): Edge? {
            val rough = fitLine(group,center,span) ?: return null
            val fine = mutableListOf<Vec>()
            // 在原图重新量接缝。不能把低分辨率网格台阶带入位姿。
            for (j in group.indices step max(1,group.size/100)) {
                val p = group[j]
                val n = rough.normal
                var blank = 0
                var run = 0
                var closest = Double.POSITIVE_INFINITY
                val radius = step * 3 + 3
                for (k in -radius..radius) {
                    val x = floor(p.x + k*n.x).toInt()
                    val y = floor(p.y + k*n.y).toInt()
                    if (!photo.visible(x,y)) {
                        blank = 0
                        run = 0
                    } else if (abs(ClothAssist.clothTone(photo.pixel(x,y)) - tone) <= 5) {
                        run++
                        if (run == 2 && blank >= 2 && abs(k-1.5) < abs(closest)) closest = k-1.5
                    } else {
                        if (run > 0) blank = 0
                        run = 0
                        blank++
                    }
                }
                if (closest.isFinite()) {
                    // 跨界两次实际采样的像素中心取中点，避免整行采样固定偏半个像素。
                    fun midpoint(value: Double, component: Double) =
                        (floor(value+(closest-.5)*component)+floor(value+(closest+.5)*component)+1)*.5
                    fine += Vec(midpoint(p.x,n.x),midpoint(p.y,n.y))
                }
            }
            var support: List<Vec> = fine
            for (error in listOf(2.6,1.65)) {
                val candidate = fitLine(support,center,span) ?: return null
                support = fine.filter { abs(candidate.distance(it)) < error }
            }
            val edge = fitLine(support,center,span) ?: return null
            if (support.size < max(10,fine.size/2)) return null
            // 近库刚出画时，两端的角袋内壁也能连成一条线。两簇孤立的端点不是一条可见库边。
            val along = edge.normal.right
            val lo = support.minOf(along::dot)
            val hi = support.maxOf(along::dot)
            val margin = (hi-lo)*.18
            val middle = support.count { along.dot(it) in lo+margin..hi-margin }
            if (middle < max(3,support.size/5)) return null
            // 标识字样和袋口可能留下分散的共线边点。在两端之间均匀取样，
            // 还要有足够多真正从外侧跨入台布的接缝，不能只检查投过票的像素。
            var crossing = 0
            for (i in 0 until 24) {
                val at = edge.normal*edge.offset+along*(lo+(hi-lo)*(i+.5)/24)
                fun cloth(offset: Double): Boolean? {
                    val x = floor(at.x+offset*edge.normal.x).toInt()
                    val y = floor(at.y+offset*edge.normal.y).toInt()
                    if (!photo.visible(x,y)) return null
                    return abs(ClothAssist.clothTone(photo.pixel(x,y))-tone) <= 5
                }
                if (cloth(2.5) == true && (cloth(-1.5) == false || cloth(-2.5) == false)) crossing++
            }
            return edge.takeIf { crossing >= 8 }
        }

        private fun fitLine(points: List<Vec>, center: Vec, span: Double): Edge? {
            if (points.size < 9) return null
            val x = points.sumOf { it.x } / points.size
            val y = points.sumOf { it.y } / points.size
            var xx = .0
            var xy = .0
            var yy = .0
            for (p in points) {
                xx += (p.x-x)*(p.x-x)
                xy += (p.x-x)*(p.y-y)
                yy += (p.y-y)*(p.y-y)
            }
            if (xx+yy < points.size*span*span/16) return null
            val angle = .5 * atan2(2*xy,xx-yy)
            val n = Vec(-sin(angle),cos(angle))
            val offset = n.x*x + n.y*y
            return if (n.dot(center) > offset) Edge(n,offset,points) else Edge(n * -1.0,-offset,points)
        }
    }
}
