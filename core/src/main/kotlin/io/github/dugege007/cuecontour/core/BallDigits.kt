package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** 完整白底中的印字。球的 RGB 主色、花色、轨迹编号都不是这个识别器的输入特征。 */
data class DigitRead(
    val number: Int?, val score: Double, val margin: Double, val heightPx: Double,
    val rotation: Int, val reason: String, val diskX: Double, val diskY: Double,
)

object BallDigits {
    const val VERSION = 1

    private fun levels(rgb: Int): Int {
        if (rgb == 0) return -1
        val a = rgb shr 16 and 255
        val b = rgb shr 8 and 255
        val c = rgb and 255
        return (a*3+b*6+c)/10
    }

    private fun paper(rgb: Int): Boolean {
        val r = rgb shr 16 and 255
        val g = rgb shr 8 and 255
        val b = rgb and 255
        return minOf(r,g,b) >= 126 && maxOf(r,g,b)-minOf(r,g,b) <= 51
    }

    fun read(photo: TablePhoto, center: ImagePoint, radiusPx: Double): DigitRead? {
        val r = radiusPx
        if (r !in 15.0..190.0 || !photo.info.includes(center)) return null
        val pad = ceil(r).toInt()+1
        val side = 2*pad+1
        val left = center.xPx.toInt()-pad
        val top = center.yPx.toInt()-pad
        val flags = BooleanArray(side*side)
        val queue = IntArray(flags.size)
        for (y in 1 until side-1) for (x in 1 until side-1) {
            val a = left+x+.5-center.xPx
            val b = top+y+.5-center.yPx
            if (a*a+b*b <= .98*r*r && paper(photo.pixel(left+x,top+y))) flags[y*side+x] = true
        }
        val steps = intArrayOf(-1,1,-side,side)
        var best: DigitRead? = null
        for (i in flags.indices) {
            if (!flags[i]) continue
            flags[i] = false
            var size = 1
            var pos = 0
            queue[0] = i
            while (pos < size) {
                val a = queue[pos++]
                for (d in steps) if (flags[a+d]) {
                    flags[a+d] = false
                    queue[size++] = a+d
                }
            }
            if (size < 44 || size.toDouble() !in .105*r*r.. .70*r*r) continue
            val next = disk(photo,center,r,left,top,side,queue,size) ?: continue
            if (best?.number != null && next.number != null && best.number != next.number) return null
            if (best == null || next.number != null || best.number == null && next.score > best.score) best = next
        }
        val glyph = strokes(photo,center,r,left,top,side,flags,queue)
        if (glyph?.number != null && best?.number != null && best.number != glyph.number) return null
        return if (best?.number != null || glyph == null) best else glyph
    }

    /** 白色圆底有时和花色白带或灯斑连通。另从周围有浅色留白的完整暗笔画反向寻找。 */
    private fun strokes(
        photo: TablePhoto, at: ImagePoint, r: Double, left: Int, top: Int, side: Int,
        flags: BooleanArray, queue: IntArray,
    ): DigitRead? {
        for (y in 1 until side-1) for (x in 1 until side-1) {
            val dx = left+x+.5-at.xPx
            val dy = top+y+.5-at.yPx
            if (dx*dx+dy*dy > .96*r*r) continue
            val rgb = photo.pixel(left+x,top+y)
            val a = rgb shr 16 and 255
            val b = rgb shr 8 and 255
            val c = rgb and 255
            flags[y*side+x] = levels(rgb) in 0..106 && maxOf(a,b,c)-minOf(a,b,c) < 119
        }
        val parts = mutableListOf<List<Vec>>()
        val steps = intArrayOf(-1,1,-side,side,side-1,side+1,-side-1,-side+1)
        for (i in flags.indices) {
            if (!flags[i]) continue
            var n = 1
            var j = 0
            queue[0] = i
            flags[i] = false
            while (j < n) {
                val p = queue[j++]
                for (offset in steps) if (flags[p+offset]) {
                    flags[p+offset] = false
                    queue[n++] = p+offset
                }
            }
            if (n < max(5.0,r*r*.003) || n > r*r*.24) continue
            val points = ArrayList<Vec>(n)
            var border = 0
            var pale = 0
            var black = 0
            var inside = true
            val reach = max(2,(r*.065).roundToInt())
            for (a in 0 until n) {
                val px = left+queue[a]%side
                val py = top+queue[a]/side
                val v = Vec(px+.5-at.xPx,py+.5-at.yPx)
                if (v.dot(v) > r*r*.90) inside = false
                points += v
                if (levels(photo.pixel(px,py)) < 68) black++
                for (e in -1..1) for (f in -1..1) {
                    if (e == 0 && f == 0) continue
                    val pixel = photo.pixel(px+e*reach,py+f*reach)
                    if (levels(pixel) <= 106) continue
                    border++
                    if (paper(pixel)) pale++
                }
            }
            if (inside && border > n && pale >= border*.55 && black*6 >= n) parts += points
            if (parts.size > 5) return null
        }
        if (parts.isEmpty()) return null
        val all = parts.flatten()
        val n = all.size
        if (n < 13 || n !in (r*r*.013).toInt()..(r*r*.32).toInt()) return null
        val center = all.reduce(Vec::plus)*(1.0/n)
        val d = center.length/r
        if (d > .82) return null
        val normal = if (d < .03) Vec(1.0,.0) else center.unit
        val farthest = all.maxOf {
            val v = it-center
            hypot(v.dot(normal.right),v.dot(normal)/sqrt(1-d*d))
        }
        val major = max(r*.387,farthest/.86)
        if (major > .525*r) return null
        val minor = major*sqrt(1-d*d)
        val samples = all.map { Vec((it-center).dot(normal.right)/major,-(it-center).dot(normal)/minor) }
        var valid = 0
        for (i in 0..31) {
            val p = center+normal.right*(major*.73*cos(i*PI/16))-normal*(minor*.73*sin(i*PI/16))
            if (paper(photo.pixel(floor(at.xPx+p.x).toInt(),floor(at.yPx+p.y).toInt()))) valid++
        }
        if (valid < 21) return null
        val angle = atan2(normal.right.y,normal.right.x)
        return recognize(samples,major,minor,angle,center.x/r,center.y/r)
    }

    private fun disk(
        photo: TablePhoto, at: ImagePoint, r: Double, left: Int, top: Int, side: Int, region: IntArray, n: Int,
    ): DigitRead? {
        var level = 0
        var x = .0
        var y = .0
        var xx = .0
        var xy = .0
        var yy = .0
        for (i in 0 until n) {
            val px = left+region[i]%side
            val py = top+region[i]/side
            val dx = px+.5-at.xPx
            val dy = py+.5-at.yPx
            level += levels(photo.pixel(px,py))
            x += dx
            y += dy
            xx += dx*dx
            xy += dx*dy
            yy += dy*dy
        }
        x /= n
        y /= n
        xx = xx/n-x*x
        xy = xy/n-x*y
        yy = yy/n-y*y
        if (hypot(x,y) > r*.80) return null
        val turn = .5*atan2(2*xy,xx-yy)
        val co = cos(turn)
        val si = sin(turn)
        val delta = hypot(xx-yy,2*xy)
        val major = sqrt(max(.0,2*(xx+yy+delta)))
        val minor = sqrt(max(.0,2*(xx+yy-delta)))
        if (major/r !in .245.. .59 || minor/major < .49 || minor < 3.4 || n < .48*PI*minor*major) return null
        val px = at.xPx+x
        val py = at.yPx+y
        var border = 0
        for (i in 0..23) {
            val u = major*.755*cos(i*PI/12)
            val v = minor*.755*sin(i*PI/12)
            val value = photo.pixel(floor(px+co*u-si*v).toInt(),floor(py+si*u+co*v).toInt())
            if (paper(value)) border++
        }
        if (border < 18) return null
        val dark = min(124.0,.53*level/n)
        val ink = ArrayList<Vec>()
        val width = ceil(major).toInt()
        var black = 0
        for (j in py.toInt()-width..py.toInt()+width) for (i in px.toInt()-width..px.toInt()+width) {
            val u = i+.5-px
            val v = j+.5-py
            val a = (u*co+v*si)/major
            val b = (v*co-u*si)/minor
            val norm = a*a+b*b
            if (norm > .67) continue
            val shade = levels(photo.pixel(i,j))
            if (shade < 0) return null
            if (shade >= dark) continue
            if (norm > .55) return null
            if (shade < .75*dark) black++
            ink.add(Vec(a,b))
        }
        if (ink.size < 11 || ink.size.toDouble() !in .031*n.. .46*n || black*3 < ink.size) return null
        if (hypot(ink.map { it.x }.average(),ink.map { it.y }.average()) > .19) return null
        return recognize(ink,major,minor,turn,x/r,y/r)
    }

    // 在原始像素格计封闭孔洞。仅作竞争解释的补充，不能独立产生数字。
    private fun countHoles(ink: List<Vec>, major: Double, minor: Double, angle: Double): Int {
        val co = cos(angle)
        val si = sin(angle)
        val origin = ink.first()
        val size = (major*4).roundToInt()+9
        val flags = BooleanArray(size*size)
        for (p in ink) {
            val u = (p.x-origin.x)*major
            val v = (p.y-origin.y)*minor
            val x = size/2+(u*co-v*si).roundToInt()
            val y = size/2+(v*co+u*si).roundToInt()
            flags[y*size+x] = true
        }
        val path = IntArray(size*size)
        var holes = 0
        for (i in flags.indices) {
            if (flags[i]) continue
            var end = 1
            var head = 0
            path[0] = i
            flags[i] = true
            while (head < end) {
                val p = path[head++]
                fun add(at: Int) {
                    if (!flags[at]) { flags[at] = true; path[end++] = at }
                }
                if (p%size > 0) add(p-1)
                if (p%size < size-1) add(p+1)
                if (p >= size) add(p-size)
                if (p < flags.size-size) add(p+size)
            }
            if (end >= 2 && i != 0) holes++
        }
        return holes
    }

    private fun recognize(
        ink: List<Vec>, major: Double, minor: Double, turn: Double, dx: Double, dy: Double,
    ): DigitRead? {
        val holes = countHoles(ink,major,minor,turn)
        val shapes = GlyphMatcher.match(ink,major,minor,holes) ?: return null
        val reason = when {
            shapes.number == 6 || shapes.number == 9 -> "AMBIGUOUS_ORIENTATION"
            shapes.height < 11.5 -> "SMALL_TYPE"
            shapes.number == 7 && shapes.margin < .078 -> "UNCERTAIN_STEM"
            shapes.score < .858 || shapes.margin < .032 -> "UNCERTAIN_GLYPH"
            else -> "READ"
        }
        return DigitRead(shapes.number.takeIf { reason == "READ" },shapes.score,shapes.margin,shapes.height,
            ((Math.toDegrees(turn)+shapes.angle).roundToInt()+360)%360,reason,dx,dy)
    }
}

/** 手写折线字模。比较归一化的暗笔画分布与宽高比，0 只能出现在两位数字中。 */
private object GlyphMatcher {
    private const val W = 9
    private const val H = 13

    // 在 10 × 14 方格中定义骨架。不同的 1 有无底横、不同的 4 有开口和闭口。
    private val skeletons = listOf(
        "5 1 3 1 2 3 2 11 3 13 7 13 8 11 8 3 7 1 5 1",
        "3 4 5 3 6 1 6 13",
        "2 4 2 3 3 1 7 1 8 3 8 5 7 7 3 11 2 13 8 13",
        "2 3 4 1 7 1 8 3 8 5 6 7 5 7 7 7 8 9 8 11 6 13 4 13 2 11",
        "7 13 7 1 1 9 9 9",
        "8 1 3 1 2 7 4 6 7 6 8 8 8 11 6 13 4 13 2 11",
        "8 3 6 1 4 1 2 4 2 10 3 12 5 13 7 13 8 11 8 8 6 6 4 6 2 8",
        "2 1 8 1 6 4 4 9 3 13",
        "4 1 6 1 8 3 8 5 6 7 4 7 2 5 2 3 4 1/4 7 6 7 8 9 8 11 6 13 4 13 2 11 2 9 4 7",
        "2 11 4 13 6 13 8 10 8 4 7 2 5 1 3 1 2 3 2 6 4 8 6 8 8 6",
        "2 4 5 1 5 13/2 13 8 13",
        "5 1 1 9 9 9/7 4 7 13",
    )

    private class Stroke(val digit: Int, val width: Double, val samples: List<Vec>)

    private fun stroke(i: Int): Stroke {
        val segments = skeletons[i].split('/').flatMap { path ->
            path.split(' ').map { it.toDouble() }.chunked(2).map { Vec(it[0],it[1]) }.zipWithNext()
        }
        val dots = mutableListOf<Vec>()
        for (v in 0..42) for (u in 0..30) {
            val p = Vec(u/3.0,v/3.0)
            if (segments.any { (a,b) ->
                val d = b-a
                val v = (p-a)-d*((p-a).dot(d)/d.dot(d)).coerceIn(.0,1.0)
                v.dot(v) <= 1.62
            }) dots += p
        }
        val x = dots.minOf { it.x }
        return Stroke(when (i) { 10 -> 1; 11 -> 4; else -> i },
            dots.maxOf { it.x }-x,dots.map { Vec(it.x-x,it.y) })
    }

    private fun add(bins: DoubleArray, x: Double, y: Double, cols: Int) {
        val u = (x*(cols-1)).coerceIn(.0,cols-1.00001)
        val v = (y*(H-1)).coerceIn(.0,H-1.00001)
        val i = u.toInt()+v.toInt()*cols
        val a = u-u.toInt()
        val b = v-v.toInt()
        bins[i] += (1-a)*(1-b)
        bins[i+1] += a*(1-b)
        bins[i+cols] += (1-a)*b
        bins[i+cols+1] += a*b
    }

    private class Stencil(val digit: Stroke, val prefix: Stroke?, gap: Double, horizontal: Double) {
        val number = digit.digit+if (prefix == null) 0 else 10
        val cols = if (prefix == null) W else W*2
        val shape = DoubleArray(cols*H)
        val aspect: Double
        init {
            val offset = if (prefix == null) .0 else prefix.width+gap
            val width = offset+digit.width
            aspect = width*horizontal/14
            if (prefix != null) for (p in prefix.samples) add(shape,p.x/width,p.y/14,cols)
            for (p in digit.samples) add(shape,(p.x+offset)/width,p.y/14,cols)
            val sum = shape.sum()
            for (i in shape.indices) shape[i] = sqrt(shape[i]/sum)
        }
    }

    private val templates by lazy {
        val strokes = skeletons.indices.map(::stroke)
        val one = strokes.filter { it.digit == 1 }
        buildList {
            for (s in strokes) {
                if (s.digit > 0) add(Stencil(s,null,.0,1.11))
                if (s.digit <= 5) for (first in one) for (space in listOf(2.0,4.0))
                    add(Stencil(s,first,space,1.0))
            }
        }
    }

    class Result(val number: Int, val score: Double, val margin: Double, val angle: Int, val height: Double)

    fun match(ink: List<Vec>, major: Double, minor: Double, holes: Int): Result? {
        val scores = DoubleArray(16)
        val angles = IntArray(16)
        val heights = DoubleArray(16)
        val us = DoubleArray(ink.size)
        val vs = DoubleArray(ink.size)
        val bins = DoubleArray(W*2*H)
        for (angle in 0 until 360 step 6) {
            val c = cos(angle*PI/180)
            val s = sin(angle*PI/180)
            var l = 2.0
            var r = -2.0
            var t = 2.0
            var b = -2.0
            for (i in ink.indices) {
                val p = ink[i]
                val u = p.x*c+p.y*s
                val v = p.y*c-p.x*s
                us[i] = u
                vs[i] = v
                l = min(l,u)
                r = max(r,u)
                t = min(t,v)
                b = max(b,v)
            }
            val uScale = hypot(major*c,minor*s)
            val vScale = hypot(major*s,minor*c)
            val height = (b-t)*vScale+1
            val span = b-t+1/vScale
            val width = r-l+1/uScale
            if (span !in .53..1.32 || width !in .17..1.52 || height < 5) continue
            val aspect = width/span
            if (aspect !in .22..1.88) continue
            val cols = if (aspect > .89) W*2 else W
            if (cols > W && ink.size < 24) continue
            bins.fill(.0)
            for (i in ink.indices) add(bins,(us[i]-l+.5/uScale)/width,(vs[i]-t+.5/vScale)/span,cols)
            for (i in 0 until cols*H) bins[i] = sqrt(bins[i]/ink.size)
            for (template in templates) {
                if (cols != template.cols) continue
                val n = template.number
                val diff = abs(ln(aspect/template.aspect))
                if (diff > .49) continue
                var similarity = .0
                for (i in template.shape.indices) similarity += template.shape[i]*bins[i]
                val expected = when (n) {
                    6,9,10 -> 1
                    8 -> 2
                    4,14 -> min(holes,1)
                    else -> 0
                }
                val score = similarity-.115*diff-.047*min(2,abs(holes-expected))
                if (score > scores[n]) {
                    scores[n] = score
                    angles[n] = angle
                    heights[n] = height
                }
            }
        }
        val order = (1..15).sortedByDescending { scores[it] }
        val n = order[0]
        if (scores[n] <= 0) return null
        return Result(n,scores[n],scores[n]-scores[order[1]],angles[n],heights[n])
    }
}
