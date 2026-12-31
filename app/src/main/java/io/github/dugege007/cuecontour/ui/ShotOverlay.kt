package io.github.dugege007.cuecontour.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.withSaveLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.dugege007.cuecontour.R
import io.github.dugege007.cuecontour.core.*
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private val chosen = Color(0xFFFFD07A)
private val cuePath = Color(0xFFD6F8FF)
private val blocked = Color(0xFFFF867C)

private fun DrawScope.wedge(a: Offset, b: Offset, c: Offset, ink: Color) {
    drawPath(Path().apply {
        moveTo(a.x, a.y)
        lineTo(b.x, b.y)
        lineTo(c.x, c.y)
        close()
    }, ink)
}

/** 合成台面上，直进中心与擦肩示意分开绘制。 */
internal fun DrawScope.drawRoutes(view: ShotDisplay, map: TableMap) {
    val plan = view.plan ?: return
    val aim = view.aim ?: return
    val cue = map.at(aim.cue)
    val ghost = map.at(aim.ghost)
    val target = map.at(aim.target)
    val entry = map.at(plan.dropPoint)
    val pocket = TableProfiles.forTable(map.table)?.geometry?.pockets?.get(plan.pocketId) ?: return
    val width = (map.radius * .16f).coerceIn(1.dp.toPx(), 2.5.dp.toPx())
    for (band in view.bands) {
        val arc = band.window
        val steps = 14
        for (i in 0 until steps) {
            val lo = arc.from + arc.width * i / steps
            val hi = arc.from + arc.width * (i + 1) / steps
            val alpha = if (band.sample.side < 0) (i + .5f) / steps else 1f - (i + .5f) / steps
            wedge(
                target, map.at(pocket.dropPoint(aim.target, lo)), map.at(pocket.dropPoint(aim.target, hi)),
                chosen.copy(alpha = .08f + .38f * alpha),
            )
        }
    }
    wedge(target, map.at(plan.firstEdge), map.at(plan.lastEdge), chosen.copy(.53f))
    drawLine(chosen, target, entry, width, StrokeCap.Round)
    val d = entry - target
    val normal = Offset(-d.y, d.x) / d.getDistance()
    val tip = target + d * .62f
    val wing = tip - d / d.getDistance() * map.radius
    for (sign in listOf(-1, 1)) {
        drawLine(chosen, tip, wing + normal * (sign * map.radius * .53f), width, StrokeCap.Round)
    }
    view.shoulder?.sample?.let { hit ->
        val b = map.at(hit.impactCenter)
        drawLine(Color.White.copy(.86f), target, b, width * .73f)
        drawLine(Color.White, b, map.at(hit.exit), width * .73f)
        drawCircle(chosen, width * 2, map.at(hit.contact))
    }
    if (!view.options.contact) return
    view.travel?.let { drawTravel(it, view.options.style, map, width) }
    if (view.options.style == LineStyle.RIBBON) {
        val path = Path().apply {
            for ((i, point) in aim.ribbon(map.table.ballDiameterMm / 2).withIndex()) {
                val p = map.at(point)
                if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y)
            }
            close()
        }
        val stops = Array(17) { i ->
            i / 16f to cuePath.copy(ribbonAlpha(i / 16.0).toFloat())
        }
        drawPath(path, Brush.linearGradient(*stops, start = cue, end = ghost))
    } else {
        val segment = ghost - cue
        val pieces = max(1, (segment.getDistance() / (map.radius * 2)).roundToInt())
        for (i in 0..pieces) {
            val a = ((i - .30f) / pieces).coerceAtLeast(0f)
            val b = ((i + .30f) / pieces).coerceAtMost(1f)
            drawLine(cuePath, cue + segment * a, cue + segment * b, width, StrokeCap.Round)
        }
    }
}

internal fun DrawScope.drawTravel(travel: CueTravel, style: LineStyle, map: TableMap, width: Float) {
    if (travel.legs.size <= 1) {
        paintTravel(travel, style, map, width, BlendMode.SrcOver)
        return
    }
    // 正碰库会原路返回。只在透明层上替换，先过的那段盖住后来较淡的线，不能叠深或擦掉台面。
    drawContext.canvas.withSaveLayer(Rect(Offset.Zero, size), Paint()) {
        paintTravel(travel, style, map, width, BlendMode.Src)
    }
}

private fun DrawScope.paintTravel(
    travel: CueTravel, style: LineStyle, map: TableMap, width: Float, blend: BlendMode,
) {
    val ink = if (travel.scratch != null) Color(0xFFFF525D) else Color(0xFF98FFDA)
    val r = map.radius
    for (leg in travel.legs.asReversed()) {
        val from = map.at(leg.start)
        val to = map.at(leg.end)
        val delta = to - from
        if (delta.getDistance() < .1f) continue
        val ribbon = style == LineStyle.RIBBON
        fun colorAt(t: Double): Color {
            val fraction = (leg.beforeMm + leg.lengthMm * t) / travel.budgetMm
            return ink.copy(alpha = travelOpacity(fraction, ribbon).toFloat())
        }
        val stops = Array(17) { i -> i / 16f to colorAt(i / 16.0) }
        val fade = Brush.linearGradient(*stops, start = from, end = to)
        if (ribbon) {
            drawLine(fade, from, to, 2 * r, blendMode = blend)
        } else {
            val count = max(1, (delta.getDistance() / (2 * r)).roundToInt())
            for (i in 0..count) {
                drawLine(fade, from + delta * max(0f, (i - .30f) / count),
                    from + delta * min(1f, (i + .30f) / count), width, StrokeCap.Round, blendMode = blend)
            }
        }
        if (leg.beforeMm > 0) {
            drawCircle(colorAt(0.0), width * 1.45f, from, blendMode = blend)
            if (delta.getDistance() > 2 * r) {
                val u = delta / delta.getDistance()
                val tip = from + u * (1.7f * r)
                for (sign in listOf(-1, 1)) {
                    drawLine(fade, tip, tip - u * (.8f * r) + Offset(-u.y, u.x) * (sign * .48f * r),
                        width, StrokeCap.Round, blendMode = blend)
                }
            }
        }
    }
}

internal fun DrawScope.drawHints(view: ShotDisplay, map: TableMap) {
    val result = view.analysis ?: return
    val r = map.radius
    val w = (r * .17f).coerceIn(1.dp.toPx(), 2.6.dp.toPx())
    for (ball in result.layout.balls) {
        val p = map.at(ball.center)
        if (ball.id == view.plan?.targetBallId || ball.kind == BallKind.CUE) {
            val ink = if (ball.kind == BallKind.CUE) cuePath else chosen
            drawCircle(ink.copy(.18f), r + w * 3, p, style = Stroke(w * 2.3f))
            drawCircle(ink, r + w * 2, p, style = Stroke(w))
        } else if (result.reports.any { it.id == ball.id && it.status == BallStatus.UNREACHABLE }) {
            drawCircle(blocked, r + w * 2, p, style = Stroke(w))
            val v = Offset(r, -r) * .96f
            drawLine(blocked, p - v, p + v, w, StrokeCap.Round)
        }
    }
    val aim = view.aim ?: return
    val ball = view.ball ?: return
    if (view.options.contact) {
        val g = map.at(aim.ghost)
        drawGhost(g, r)
        drawContact(map.at(aim.contact), max(1.7.dp.toPx(), r * .205f))
        if (view.options.style == LineStyle.DASH) {
            val cue = map.at(aim.cue)
            val line = g - cue
            drawLine(Color(0xFF304954), cue, cue + line * (r / line.getDistance()), w)
            for (p in listOf(cue, g)) {
                drawCircle(Color(0xFF182428), w * 1.4f, p)
                drawCircle(cuePath, w * 1.4f, p, style = Stroke(w * .65f))
            }
        }
    }
    if (view.showAim) drawAim(aim, ball, view.options.contact)
}

private fun DrawScope.drawContact(point: Offset, radius: Float) {
    drawCircle(Color.Black.copy(.8f), radius * 1.35f, point)
    drawCircle(Color(0xFFFFD47D), radius, point)
}

private fun DrawScope.drawGhost(center: Offset, radius: Float) {
    val dash = PathEffect.dashPathEffect(floatArrayOf(radius * .36f, radius * .2f))
    val width = max(1.1.dp.toPx(), radius * .048f)
    drawCircle(Color.White.copy(.16f), radius, center)
    drawCircle(Color.Black.copy(.5f), radius, center, style = Stroke(width * 2, pathEffect = dash))
    drawCircle(Color.White, radius, center, style = Stroke(width, pathEffect = dash))
}

internal fun DrawScope.drawAim(aim: CueAim, ball: Ball, contact: Boolean, radiusPx: Float? = null) {
    // 锁定在上半屏的等径正交投影，和球桌的旋转、缩放、平移无关。
    val r = radiusPx ?: minOf(size.height * .109f, size.width * .12f, 45.dp.toPx())
    val mid = Offset(size.width / 2, r * 1.55f)
    val delta = Offset(aim.signedOffset.toFloat() * r, 0f)
    val g = mid - delta
    val t = mid + delta
    drawBall(ball.kind, t, r, ball.id, shadow = false)
    drawGhost(g, r)
    if (contact) drawContact(g + Offset(2 * r * aim.contactOffset.toFloat(), 0f), r * .083f)
    val y = mid.y + 1.22f * r
    val x1 = max(t.x, g.x) - r
    val x2 = min(t.x, g.x) + r
    for (stroke in listOf(3f, 1.4f)) {
        val ink = if (stroke > 2) Color.Black.copy(.65f) else Color.White
        drawLine(ink, Offset(x1, y), Offset(x2, y), stroke.dp.toPx())
        for (x in listOf(x1, x2)) {
            drawLine(ink, Offset(x, y - r * .10f), Offset(x, y + r * .10f), stroke.dp.toPx())
        }
    }
}
