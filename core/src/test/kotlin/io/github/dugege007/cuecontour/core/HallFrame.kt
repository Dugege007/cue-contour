package io.github.dugege007.cuecontour.core

import kotlin.math.*
import kotlin.random.Random

/**
 * 两张同款水平桌。逐射线生成俯拍色图和同步测距，另存归属仅作评分。
 * 量具读数与像素计算独立，检测端收不到桌框、坐标变换、纹理编号或识别结果。
 */
internal class HallFrame(
    val stamp: Long, shift: Double, val leftSeed: Int = 19, rightSeed: Int = 62,
    private val occlude: Boolean = false, noReturn: Boolean = false,
    val ballX: Double = 430.0, private val noise: Double = 2.0,
    across: Double = .0, private val trio: Boolean = false,
) {
    private val w = 2304
    private val h = 848
    private val f = 710.0
    private val eye = 630 + shift
    private val eyeY = 1270 + across
    private val info = FrameInfo(stamp,w,h)
    private val pixels = IntArray(w*h) { 0xff463937.toInt() }
    private val heights = FloatArray(w*h) { Float.NaN }
    private val owners = ByteArray(w*h)
    val optics = CameraIntrinsics(info,f,f,w*.5,h*.5)
    val photo: TablePhoto
    val depth = DepthImage(info,"room",noise) { x,y ->
        val level = heights[y*w+x].toDouble()
        if (!level.isFinite()) null else {
            val range = 3000 - level
            DepthSample((x+.5-w*.5)*range/f,(y+.5-h*.5)*range/f,range + ((x+y)%3-1)*.4)
        }
    }
    val a = at(630.0,1270.0)
    val b = at(3530.0,1270.0)
    val rim = at(630.0,-85.0,42.0)
    private val blocked = at(1300.0,1270.0,42.0)

    init {
        fun paint(x: Int, y: Int, rgb: Int, level: Double, owner: Int) {
            val i = y*w+x
            pixels[i] = rgb
            heights[i] = level.toFloat()
            owners[i] = owner.toByte()
        }
        fun edge(x: Double, y: Double) = max(max(-x,x-1260),max(-y,y-2540))
        fun draw(origin: Double, owner: Int, seed: Int) {
            val bounds = at(origin-290,.0)
            val end = at(origin+1550,.0)
            for (j in 0 until h) for (i in bounds.xPx.toInt().coerceAtLeast(0)..end.xPx.toInt().coerceAtMost(w-1)) {
                val u = (i+.5-w*.5)/f
                val v = (j+.5-h*.5)/f
                val top = edge(eye + 2958*u - origin, eyeY + 2958*v)
                val base = edge(eye + 3000*u - origin, eyeY + 3000*v)
                when {
                    top in .0..140.0 -> paint(i,j,0xff694737.toInt(),42.0,owner)
                    top < .0 && base <= .0 -> paint(i,j,0xff247958.toInt(),.0,owner)
                    top < .0 && base > .0 -> paint(i,j,0xff835430.toInt(),42*base/(base-top),owner)
                }
            }
            // 与建档样本采用相同的固定纹理生成规则，机位与采样栅格不同。
            for ((index,site) in RailSite.all.withIndex()) {
                val lights = (0..31).shuffled(Random(seed*71 + index)).take(16)
                for (i in 0..31) {
                    val d = 85 + (i/8-1.5)*14
                    val u = (i%8-3.5)*20
                    val t = site.quarter/4.0
                    val (x,y) = when (site.rail) {
                        RailId.TOP -> 1260*t+u to -d
                        RailId.RIGHT_TOP -> 1260+d to 1270*t+u
                        RailId.RIGHT_BOTTOM -> 1260+d to 1270*(1+t)+u
                        RailId.BOTTOM -> 1260*(1-t)-u to 2540+d
                        RailId.LEFT_BOTTOM -> -d to 2540-1270*t-u
                        RailId.LEFT_TOP -> -d to 1270*(1-t)-u
                    }
                    val p = at(origin+x,y,42.0)
                    val level = if (i in lights) 166 else 53
                    val value = 0xff000000.toInt() or (level*65793)
                    for (dx in -1..1) for (dy in -1..1) {
                        val col = p.xPx.toInt()+dx
                        val row = p.yPx.toInt()+dy
                        if (col in 0 until w && row in 0 until h && heights[row*w+col] == 42f) {
                            pixels[row*w+col] = value
                        }
                    }
                }
            }
            fun ball(x: Double, y: Double, color: Int) {
                val point = at(origin+x,y,28.575)
                for (i in -8..8) for (j in -8..8) if (i*i+j*j <= 46) {
                    val col = point.xPx.toInt()+i
                    val row = point.yPx.toInt()+j
                    if (col in 0 until w && row in 0 until h) paint(col,row,color,47.0,owner)
                }
            }
            ball(ballX,1110.0,0xffcf2a27.toInt())
            if (trio) {
                ball(645.0,1490.0,0xffedeeee.toInt())
                ball(1102.0,149.0,0xff19191b.toInt())
            }
        }
        draw(.0,1,leftSeed)
        draw(2900.0,2,rightSeed)
        // 扶手顶同高的悬空干扰块，周边无回波。
        val clutter = at(630.0,-157.0,42.0)
        for (dx in -4..4) for (dy in -1..1) {
            val j = clutter.yPx.toInt()+dy
            if (j in 0 until h) paint(clutter.xPx.toInt()+dx,j,0xffce915f.toInt(),42.0,3)
        }
        if (occlude || noReturn) for (p in listOf(rim,blocked)) {
            for (dx in -12..12) for (dy in -12..12) {
                paint(p.xPx.toInt()+dx,p.yPx.toInt()+dy,0xffdca473.toInt(),
                    if (noReturn) Double.NaN else 380.0,3)
            }
        }
        photo = TablePhoto(info,pixels)
    }

    fun at(x: Double,y: Double,z: Double = .0) =
        ImagePoint(w*.5 + f*(x-eye)/(3000-z),h*.5 + f*(y-eyeY)/(3000-z))

    private val controls get() =
        listOf(.0 to 340.0,.0 to 2200.0,1260.0 to 380.0,1260.0 to 1980.0,630.0 to .0,630.0 to 2540.0)
            .mapIndexed { i, (x,y) ->
                val p = at(x,y)
                PoseAnchor(info,ModelPoint(x,y,.0),ImagePoint(p.xPx + if (i%2==0) .06 else -.06, p.yPx))
            }
    private fun checks(table: TableSpec) =
        table.pockets.values.mapIndexed { i, pocket ->
            val p = at(pocket.entry.xMm,pocket.entry.yMm)
            PoseAnchor(info,pocket.entry.atHeight(.0),ImagePoint(p.xPx,p.yPx + if (i%2==0) .09 else -.09))
        }

    fun read(reader: LandmarkReader, ticket: TableDecision.Selected): LandmarkReader.View? =
        reader.read(ticket,stamp,photo,optics,controls,checks(reader.table),RailSite.all)

    fun fit(table: TableSpec, ticket: TableDecision.Selected): PoseFit? {
        val held = checks(table)
        if (ticket.mask.info != info || (controls + held).any { !ticket.mask.contains(it.pixel) }) return null
        return PoseFitter(3.0).fit(table,optics,controls,held)
    }

    val preview get() = PreviewTransform(info, FrameCrop(0,0,w,h,0),w/2,h/2)

    fun foreign(mask: TableMask): Int {
        var wrong = 0
        for (i in owners.indices) if (owners[i].toInt() != 1 && mask.contains(i%w,i/w)) wrong++
        return wrong
    }
}
