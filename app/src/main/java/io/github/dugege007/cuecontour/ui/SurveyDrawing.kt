package io.github.dugege007.cuecontour.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import io.github.dugege007.cuecontour.core.*
import kotlin.math.*

internal val RailId.label get() = when (this) {
    RailId.TOP -> "上短库"
    RailId.RIGHT_TOP -> "右上库"
    RailId.RIGHT_BOTTOM -> "右下库"
    RailId.BOTTOM -> "下短库"
    RailId.LEFT_BOTTOM -> "左下库"
    RailId.LEFT_TOP -> "左上库"
}

internal val ImagePoint.offset get() = Offset(xPx.toFloat(),yPx.toFloat())
internal val scanMint = Color(0xFF8EFFE0)
private val amber = Color(0xFFFFC465)

private class Trace(val lines: List<InkSegment>, val observedNs: Long?, val pocket: Boolean)

/** 投影在每个新验位帧上重算，后续绘制只裁短已有可见段。 */
internal class SurveyDrawing(
    val source: SurveyFrame, nowNs: Long, private val stroke: Float,
) {
    private val traces = mutableListOf<Trace>()
    private val table = source.frame.table
    private val ink = FrameInk(source.frame,source.avoid)
    private val needPocket = PocketId.entries.firstOrNull { it !in source.pockets }
    private val needRail = RailId.entries.firstOrNull { it !in source.rails }
    private val needZone = source.missing.minByOrNull { it.ordinal }
    private val focus = when {
        needPocket != null -> table.pockets.getValue(needPocket).entry
        needRail != null -> {
            val a = table.pockets.getValue(needRail.from).entry
            val b = table.pockets.getValue(needRail.to).entry
            a + (b-a)*.5
        }
        needZone != null -> TablePoint(table.widthMm*(.25+.5*(needZone.ordinal%2)),
            table.heightMm*((needZone.ordinal/2)+.5)/3.0)
        else -> null
    }

    private val direction = focus?.takeUnless { source.unresolved || !source.measured }
        ?.let { ink.direction(it.atHeight(.0),nowNs) }
    private val arrow = direction?.let {
        val x = it.xPx
        val y = it.yPx
        val preview = source.frame.preview
        val out = abs(x) >= preview.width/2.0 || abs(y) >= preview.height/2.0
        val word = when {
            abs(x) > abs(y) -> if (x > 0) "→ 向右" else "← 向左"
            abs(y) > 1 -> if (y > 0) "↓ 向下" else "↑ 向上"
            else -> null
        }
        word?.let { if (out) "${it}取景" else "${it}看" }
    }

    val hint: String get() {
        val gap = needPocket?.label ?: needRail?.label ?: needZone?.let { it.label+"区" }
        return when {
            source.ready -> "扫描完成 · 请核对球位"
            source.decision == ViewDecision.CONFLICT -> "球位对不上，请重新核对"
            source.decision == ViewDecision.UNRELIABLE -> "画面不清，请稍停"
            source.unresolved -> "请排除遮挡，再核对球位"
            !source.measured -> "请核对内沿尺寸"
            gap != null && arrow == null -> "请移开遮挡，拍清$gap"
            gap != null -> "$arrow，拍清$gap"
            source.decision == ViewDecision.REPEATED -> "请换个角度拍摄"
            else -> "请换个角度核对球位"
        }
    }

    init {
        fun segment(a: TablePoint, b: TablePoint) =
            ink.projected(a.atHeight(.0),b.atHeight(.0),stroke*1.85,nowNs)
        for (id in RailId.entries) {
            val from = table.pockets.getValue(id.from)
            val to = table.pockets.getValue(id.to)
            val u = (to.entry-from.entry).unit
            val a = from.entry + u*(from.openingMm*.72)
            val b = to.entry - u*(to.openingMm*.72)
            traces += Trace(segment(a,b),source.rails[id],false)
        }
        for (id in PocketId.entries) {
            val p = table.pockets.getValue(id)
            val x = if (p.entry.xMm < table.widthMm/2) 1 else -1
            val y = when (id) {
                PocketId.MIDDLE_LEFT,PocketId.MIDDLE_RIGHT -> 0
                PocketId.TOP_LEFT,PocketId.TOP_RIGHT -> 1
                else -> -1
            }
            val axis = atan2(y.toDouble(),x.toDouble())
            val span = if (y == 0) PI*.88 else PI*.42
            val points = (0..14).map {
                val angle = axis+span*(it/14.0-.5)
                p.entry+Vec(cos(angle),sin(angle))*(p.openingMm*.64)
            }
            traces += Trace(points.zipWithNext().flatMap { (a,b) -> segment(a,b) },source.pockets[id],true)
        }
    }

    fun draw(area: DrawScope, nowNs: Long, reduced: Boolean) = with(area) {
        if (!source.valid(nowNs)) return@with
        fun fraction(t: Long, durationMs: Int) =
            ((nowNs-t)/(durationMs*1_000_000f)).coerceIn(0f,1f)
        val done = source.completedNs
        val finish = if (done == null || reduced) 1f else fraction(done,180)
        val opacity = when {
            !source.ready || reduced -> 1f
            done == null -> 0f
            else -> 1f-fraction(done+180_000_000,420)
        }
        if (opacity <= 0f) return@with
        if (direction != null && arrow != null) {
            val delta = direction.offset
            val unit = delta / delta.getDistance()
            val across = Offset(-unit.y,unit.x)
            val v = size.center
            val inset = stroke*6
            val distance = minOf(delta.getDistance() - stroke*9,
                (v.x-inset)/abs(unit.x), (v.y-inset)/abs(unit.y))
            if (distance > stroke*10f) {
                val tip = v+unit*distance
                for (sign in listOf(-1,1)) {
                    val from = tip-unit*(stroke*5)+across*(sign*stroke*4)
                    val start = ImagePoint(from.x.toDouble(),from.y.toDouble())
                    val end = ImagePoint(tip.x.toDouble(),tip.y.toDouble())
                    for (s in ink.cut(start,end,stroke*1.6,nowNs)) {
                        drawLine(amber,s.from.offset,s.to.offset,stroke*1.6f,StrokeCap.Round)
                    }
                }
            }
        }
        val align = if (reduced) 1f else fraction(source.alignedNs,220)
        val dash = PathEffect.dashPathEffect(floatArrayOf(stroke*4,stroke*3))
        for (trace in traces) {
            val time = trace.observedNs
            val fresh = if (time == null || time < 0 || reduced) 0f else 1f-fraction(time,300)
            val color = when {
                time == null -> amber
                else -> lerp(scanMint,Color.White,fresh)
            }
            val weight = stroke*(1f+.65f*fresh)
            val open = if (trace.pocket) 1f else align
            val count = ((if (source.ready) finish else open) * trace.lines.size)
            for ((i,line) in trace.lines.withIndex()) {
                val t = (count-i).coerceIn(0f,1f)
                if (t <= 0f) continue
                val a = line.from.offset
                val d = line.to.offset-a
                val inset = (1f-t)/2f
                drawLine(color,a+d*inset,a+d*(1f-inset),weight,StrokeCap.Round,
                    if (time == null && !trace.pocket) dash else null,alpha=opacity)
            }
        }
    }
}
