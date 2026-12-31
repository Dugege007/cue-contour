package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** 预览窗口内的小块透明度，坐标直接对应显示像素。仅在产生它的帧上以原尺寸使用。 */
class ClothRibbon private constructor(
    val left: Int, val top: Int, val width: Int, val height: Int, private val alpha: ByteArray,
) {
    fun opacity(x: Int, y: Int): Int = if (x in left until left+width && y in top until top+height)
        alpha[(y-top)*width+x-left].toInt() and 255 else 0

    fun pixels(rgb: Int): IntArray = IntArray(alpha.size) { (alpha[it].toInt() shl 24) or (rgb and 0xffffff) }

    companion object {
        /** 只在交付前处理新生成的片段。重合像素保留最大覆盖，避免折返处叠深。 */
        internal fun disjoin(layers: List<ClothRibbon>) {
            for ((i, a) in layers.withIndex()) for (j in 0 until i) {
                val b = layers[j]
                val left = max(a.left, b.left)
                val right = min(a.left + a.width, b.left + b.width)
                if (left >= right) continue
                val bottom = min(a.top + a.height, b.top + b.height)
                for (y in max(a.top, b.top) until bottom) for (x in left until right) {
                    val later = a.opacity(x, y)
                    val earlier = b.opacity(x, y)
                    if (later == 0 || earlier == 0) continue
                    val faded = if (later <= earlier) a else b
                    faded.alpha[(y - faded.top) * faded.width + x - faded.left] = 0
                }
            }
        }

        /** 沿每条显示射线反投到台布。后半圆与直带只计一次，球心线不参与这项运算。 */
        internal fun project(
            frame: TrackedFrame, aim: CueAim, ink: FrameInk, nowNs: Long,
            leg: CueLeg? = null, budgetMm: Double = 0.0,
        ): ClothRibbon? {
            if (!frame.valid(nowNs)) return null
            val r = frame.table.ballDiameterMm/2
            val from = leg?.start ?: aim.cue
            val to = leg?.end ?: aim.ghost
            val path = to - from
            val length = path.length
            if (length <= EPS) return null
            val u = path.unit
            val n = u.right
            val camera = frame.camera
            val viewport = frame.preview
            val base = if (leg == null) from-u*r else from
            // 外包四边形只限定遍历范围，实际圆头和宽度始终在台面坐标中判断。
            val corners = listOf(base+n*r,base-n*r,to-n*r,to+n*r).map {
                viewport.unbounded(camera.project(it.atHeight(.0)) ?: return null)
            }
            val left = floor(corners.minOf { it.xPx }).toInt().coerceAtLeast(0)
            val top = floor(corners.minOf { it.yPx }).toInt().coerceAtLeast(0)
            val right = ceil(corners.maxOf { it.xPx }).toInt().coerceAtMost(viewport.width)
            val bottom = ceil(corners.maxOf { it.yPx }).toInt().coerceAtMost(viewport.height)
            if (left >= right || top >= bottom) return null
            val width = right-left
            val height = bottom-top
            if (width.toLong()*height > 4_194_304 || max(width,height) > 8192) return null
            val coverage = ByteArray(width*height)
            var present = false
            // 去畸变预览的未归一化射线对像素坐标是仿射的。内循环省去逐点向量分配。
            fun ray(x: Double,y: Double): Vec3 {
                val p = camera.optics.normalized(viewport.inverse(ImagePoint(x,y)))
                return camera.forward + camera.right*p.x + camera.down*p.y
            }
            val start = ray(.0,.0)
            val dx = ray(1.0,.0)-start
            val dy = ray(.0,1.0)-start
            val eye = camera.eye
            val ax = eye.x-from.xMm
            val ay = eye.y-from.yMm
            fun sample(x: Double,y: Double): Double {
                val z = start.z+dx.z*x+dy.z*y
                if (z >= -1e-8) return .0
                val scale = -eye.z/z
                val px = ax+(start.x+dx.x*x+dy.x*y)*scale
                val py = ay+(start.y+dx.y*x+dy.y*y)*scale
                val s = px*u.x+py*u.y
                if (s < -r || s >= length || (leg != null && s < 0)) return .0
                val d = px*n.x+py*n.y
                if (d*d+min(s,.0)*min(s,.0) > r*r) return .0
                return if (leg == null) ribbonAlpha(s/length) else travelOpacity((leg.beforeMm + s) / budgetMm)
            }
            for (y in top until bottom) {
                var lo = Double.POSITIVE_INFINITY
                var hi = Double.NEGATIVE_INFINITY
                for (i in corners.indices) {
                    val a = corners[i]
                    val b = corners[(i+1)%4]
                    if (max(a.yPx,b.yPx) < y || min(a.yPx,b.yPx) > y+1) continue
                    if (abs(b.yPx-a.yPx) < 1e-8) {
                        lo = min(lo,min(a.xPx,b.xPx))
                        hi = max(hi,max(a.xPx,b.xPx))
                    } else {
                        fun cross(row: Int) = a.xPx+(b.xPx-a.xPx)*((row-a.yPx)/(b.yPx-a.yPx)).coerceIn(.0,1.0)
                        val first = cross(y)
                        val last = cross(y+1)
                        lo = min(lo,min(first,last))
                        hi = max(hi,max(first,last))
                    }
                }
                for (x in max(left,floor(lo).toInt()) until min(right,ceil(hi).toInt())) {
                    val a = sample(x+.25,y+.25)+sample(x+.75,y+.25)+sample(x+.25,y+.75)+sample(x+.75,y+.75)
                    val byte = (a*255/4).roundToInt()
                    if (byte > 0 && ink.clearAt(ImagePoint(x+.5,y+.5),.5)) {
                        coverage[(y-top)*width+x-left] = byte.toByte()
                        present = true
                    }
                }
            }
            return if (present && frame.valid(nowNs)) ClothRibbon(left,top,width,height,coverage) else null
        }
    }
}
