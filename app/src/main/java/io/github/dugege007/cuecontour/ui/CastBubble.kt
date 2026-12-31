package io.github.dugege007.cuecontour.ui

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs

internal data class SpeechBox(val panel: Rect, val tip: Offset, val anchor: Offset)
internal data class ReservedLine(val from: Offset, val to: Offset, val pad: Float) {
    /** 分离轴为矩形两轴与线段法向，含线宽及容错。 */
    fun crosses(rect: Rect): Boolean {
        val half = rect.size.center + Offset(pad, pad)
        val d = (to - from) * .5f
        val v = from + d - rect.center
        return abs(v.x) <= half.x + abs(d.x) && abs(v.y) <= half.y + abs(d.y) &&
            abs(v.x * d.y - v.y * d.x) <= half.x * abs(d.y) + half.y * abs(d.x)
    }
}

/** 位置和尾尖都要让位。尾尖过近时不能跨越其他球或指向另一颗球。 */
internal fun placeSpeech(
    center: Offset, radius: Float, box: Size, clip: Rect,
    others: List<Rect>, route: List<ReservedLine>, gap: Float,
): SpeechBox? {
    for (direction in listOf(Offset(0f, -1f), Offset(-1f, 0f), Offset(1f, 0f), Offset(0f, 1f))) {
        val tip = center + direction * (radius * 1.5f + gap * .45f)
        val anchor = tip + direction * gap
        val mid = anchor + Offset(direction.x * box.width * .5f, direction.y * box.height * .5f)
        val panel = Rect(mid - box.center, box)
        if (!clip.contains(panel.topLeft) || !clip.contains(panel.bottomRight)) continue
        val neck = Rect(
            minOf(tip.x, anchor.x), minOf(tip.y, anchor.y), maxOf(tip.x, anchor.x), maxOf(tip.y, anchor.y),
        ).inflate(gap * .53f)
        if (others.any { it.overlaps(panel) || it.overlaps(neck) }) continue
        if (route.any { it.crosses(panel) || it.crosses(neck) }) continue
        return SpeechBox(panel, tip, anchor)
    }
    return null
}

internal class CastBubble {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
        color = 0xff18212b.toInt()
    }

    fun show(
        scope: DrawScope, line: CastLine, map: TableMap, display: ShotDisplay, positions: Map<String, Offset>,
    ): Boolean = with(scope) {
        val center = positions[line.actor] ?: return false
        val radius = map.radius
        // 擦肩有额外弧段和折线，保守让出整个台面。
        if (display.shoulder != null || display.bands.isNotEmpty()) return false
        val gap = 7.dp.toPx()
        val clip = Rect(Offset.Zero, size).deflate(4.dp.toPx())
        val obstacles = positions.filterKeys { it != line.actor }.values.map { Rect(it, radius * 1.85f) }.toMutableList()
        obstacles += Rect(size.width - 102.dp.toPx(), 0f, size.width, 62.dp.toPx())
        val lines = mutableListOf<ReservedLine>()
        val aim = display.aim ?: return false
        val plan = display.plan ?: return false
        if (display.options.contact) {
            val ghost = map.at(aim.ghost)
            obstacles += Rect(ghost, radius * 1.35f)
            lines += ReservedLine(map.at(aim.cue), ghost, radius)
            display.travel?.legs?.forEach { lines += ReservedLine(map.at(it.start), map.at(it.end), radius) }
        }
        val entry = map.at(plan.dropPoint)
        val sweep = maxOf((entry - map.at(plan.firstEdge)).getDistance(), (entry - map.at(plan.lastEdge)).getDistance())
        lines += ReservedLine(map.at(aim.target), entry, maxOf(sweep, radius * .7f))
        paint.textSize = 13.sp.toPx()
        val metrics = paint.fontMetrics
        val box = Size(paint.measureText(line.words) + gap * 2.7f, metrics.descent - metrics.ascent + gap * 1.4f)
        val (panel, tip, anchor) = placeSpeech(center, radius, box, clip, obstacles, lines, gap) ?: return false
        val side = if (anchor.x == tip.x) Offset(gap * .59f, 0f) else Offset(0f, gap * .59f)
        val color = Color(0xFFFFF8DF)
        val corner = CornerRadius(gap * 1.6f)
        drawRoundRect(Color.Black.copy(.25f), panel.topLeft + Offset(0f, gap * .35f), panel.size, corner)
        drawRoundRect(color, panel.topLeft, panel.size, corner)
        drawPath(Path().apply {
            moveTo(tip.x, tip.y)
            val base = anchor + (anchor - tip) * .2f
            lineTo(base.x + side.x, base.y + side.y)
            lineTo(base.x - side.x, base.y - side.y)
            close()
        }, color)
        drawContext.canvas.nativeCanvas.drawText(
            line.words, panel.center.x, panel.center.y - (metrics.ascent + metrics.descent) / 2, paint,
        )
        true
    }
}
