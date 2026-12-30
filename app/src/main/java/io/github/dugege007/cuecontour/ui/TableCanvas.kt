package io.github.dugege007.cuecontour.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.dugege007.cuecontour.core.*
import android.content.res.Configuration
import androidx.compose.foundation.gestures.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toSize

/** 纯比例变换。横屏把整桌顺时针旋转，局内坐标和左右切向不变。 */
internal class TableMap(
    val table: TableSpec, private val size: Size, private val wide: Boolean,
    zoom: Float = 1f, pan: Offset = Offset.Zero,
) {
    private val center = size.center + pan
    private val width = table.widthMm.toFloat()
    private val height = table.heightMm.toFloat()
    val margin = 94f
    val scale = zoom * minOf(
        (if (wide) size.height else size.width) / (width + margin * 2),
        (if (wide) size.width else size.height) / (height + margin * 2),
    )
    val radius = table.ballDiameterMm.toFloat() * scale / 2

    fun at(x: Float, y: Float): Offset {
        val dx = x - width / 2
        val dy = y - height / 2
        return center + (if (wide) Offset(-dy, dx) else Offset(dx, dy)) * scale
    }

    fun at(point: TablePoint) = at(point.xMm.toFloat(), point.yMm.toFloat())

    fun toTable(point: Offset): TablePoint {
        val d = (point - center) / scale
        return TablePoint(
            (width / 2 + if (wide) d.y else d.x).toDouble(),
            (height / 2 + if (wide) -d.x else d.y).toDouble(),
        )
    }

    /** 保持放大倍率，在不移出台边的前提下让选中球尽量居中。 */
    fun focusPan(point: TablePoint): Offset {
        val offset = center - at(point)
        val full = bounds(margin).size
        val limitX = ((full.width - size.width) / 2).coerceAtLeast(0f)
        val limitY = ((full.height - size.height) / 2).coerceAtLeast(0f)
        return Offset(offset.x.coerceIn(-limitX, limitX), offset.y.coerceIn(-limitY, limitY))
    }

    fun bounds(pad: Float = 0f): Rect {
        val a = at(-pad, -pad)
        val b = at(width + pad, height + pad)
        return Rect(minOf(a.x, b.x), minOf(a.y, b.y), maxOf(a.x, b.x), maxOf(a.y, b.y))
    }
}

@Composable
internal fun TableCanvas(
    draft: LayoutDraft,
    selected: String?,
    editing: Boolean,
    onTap: (Ball?, TablePoint) -> Unit,
    onMove: (String, TablePoint) -> Unit,
    modifier: Modifier,
    focusRequest: Int,
    under: DrawScope.(TableMap) -> Unit = {},
    over: DrawScope.(TableMap) -> Unit = {},
) {
    val table = draft.table
    val colors = MaterialTheme.colorScheme
    val felt = colors.primary == Skin.Felt.colors.primary
    val latest by rememberUpdatedState(draft)
    val tap by rememberUpdatedState(onTap)
    val move by rememberUpdatedState(onMove)
    var dragged by remember(table, editing) { mutableStateOf<Ball?>(null) }
    var measured by remember { mutableStateOf(IntSize.Zero) }
    val wide = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    var zoom by remember(measured, table, wide) { mutableFloatStateOf(1f) }
    var pan by remember(measured, table, wide) { mutableStateOf(Offset.Zero) }
    val map = remember(table, measured, wide, zoom, pan) { TableMap(table, measured.toSize(), wide, zoom, pan) }
    val currentMap by rememberUpdatedState(map)
    LaunchedEffect(focusRequest) {
        if (focusRequest > 0 && editing && zoom > 1f) {
            draft.balls.find { it.id == selected }?.let { pan = map.focusPan(it.center) }
        }
    }
    val invalid = remember(draft) { draft.issue?.ids.orEmpty() }
    val touch = with(LocalDensity.current) { 20.dp.toPx() }
    Box(modifier.clipToBounds()) {
        Canvas(
            Modifier.fillMaxSize().testTag("table").onSizeChanged { measured = it }
                .semantics { contentDescription = "球桌，共 ${draft.balls.size} 颗球" }
                .pointerInput(table, measured, wide, editing) {
                    if (measured == IntSize.Zero) return@pointerInput
                    val base = TableMap(table, measured.toSize(), wide)
                    val size0 = base.bounds(base.margin).size
                    fun transform(center: Offset, delta: Offset, factor: Float) {
                        val next = (zoom * factor).coerceIn(1f, 5f)
                        val focal = center - measured.toSize().center
                        val p = focal + delta + (pan - focal) * (next / zoom)
                        val x = ((size0.width * next - measured.width) / 2).coerceAtLeast(0f)
                        val y = ((size0.height * next - measured.height) / 2).coerceAtLeast(0f)
                        zoom = next
                        pan = Offset(p.x.coerceIn(-x, x), p.y.coerceIn(-y, y))
                    }
                    try {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            val view = currentMap
                            val nearest = latest.balls.minByOrNull { (view.at(it.center) - down.position).getDistance() }
                                ?.takeIf { (view.at(it.center) - down.position).getDistance() <= maxOf(view.radius * 1.5f, touch) }
                            var moved = false
                            var multi = false
                            do {
                                val event = awaitPointerEvent()
                                if (event.changes.any { it.isConsumed }) break
                                if (event.changes.size > 1) {
                                    multi = true
                                    dragged = null
                                    val centroid = event.calculateCentroid(useCurrent = false)
                                    if (centroid.isSpecified) transform(centroid, event.calculatePan(), event.calculateZoom())
                                } else if (!multi) {
                                    val change = event.changes.first()
                                    val offset = change.position - down.position
                                    if (offset.getDistance() > viewConfiguration.touchSlop) moved = true
                                    if (moved && editing && nearest != null) {
                                        val pt = view.toTable(view.at(nearest.center) + offset)
                                        dragged = nearest.copy(
                                            center = TablePoint(
                                                pt.xMm.coerceIn(0.0, table.widthMm),
                                                pt.yMm.coerceIn(0.0, table.heightMm),
                                            ),
                                        )
                                    } else if (moved && zoom > 1f) {
                                        transform(change.previousPosition, change.position - change.previousPosition, 1f)
                                    }
                                    if (!change.pressed) {
                                        if (!moved && (nearest != null || view.bounds().contains(down.position))) {
                                            tap(nearest, view.toTable(down.position))
                                        } else dragged?.let { move(it.id, it.center) }
                                    }
                                }
                                event.changes.forEach { it.consume() }
                            } while (event.changes.any { it.pressed })
                            dragged = null
                        }
                    } finally {
                        dragged = null
                    }
                },
        ) {
            if (map.scale <= 0f) return@Canvas
            drawTable(map, felt)
            under(map)
            for (ball in draft.balls) {
                val current = dragged?.takeIf { it.id == ball.id } ?: ball
                val p = map.at(current.center)
                val warning = ball.id in invalid
                if (warning) {
                    drawCircle(colors.error, map.radius + 4.dp.toPx(), p, style = Stroke(1.5.dp.toPx()))
                }
                if (current.id == (dragged?.id ?: selected)) {
                    val gap = if (warning) 7.dp else 4.dp
                    drawCircle(Color.White, map.radius + gap.toPx(), p, style = Stroke(1.5.dp.toPx()))
                }
                drawBall(current.kind, p, map.radius, current.id)
            }
            over(map)
            dragged?.let { ball ->
                val p = map.at(ball.center)
                val v = if (p.y > 92.dp.toPx()) -72f else 72f
                val lens = Offset(p.x.coerceIn(size.width * .15f, size.width * .85f), p.y + v.dp.toPx())
                val radius = 33.dp.toPx()
                drawCircle(Color(0xFF14252A), radius, lens)
                clipPath(Path().apply { addOval(Rect(lens, radius)) }) {
                    for (other in draft.balls) {
                        val offset = if (other.id == ball.id) Offset.Zero else (map.at(other.center) - p) * 2.3f
                        drawBall(other.kind, lens + offset, map.radius * 2.3f, other.id)
                    }
                }
                drawCircle(Color.White, radius, lens, style = Stroke(1.dp.toPx()))
            }
        }
        if (zoom > 1.01f) {
            FilledTonalButton(
                onClick = { zoom = 1f; pan = Offset.Zero },
                modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
                contentPadding = PaddingValues(horizontal = 14.dp),
            ) { Text("全桌", fontSize = 13.sp) }
        }
    }
}

private fun DrawScope.drawTable(map: TableMap, green: Boolean) {
    val table = map.table
    val rail = map.bounds(84f)
    val bed = map.bounds()
    val r = map.radius
    val cloth = if (green) Color(0xFF125946) else Color(0xFF293F49)
    val soft = if (green) Color(0xFF268566) else Color(0xFF476773)
    drawRoundRect(
        Brush.linearGradient(listOf(Color(0xFF5F6067), Color(0xFF191B20), Color(0xFF373940))),
        rail.topLeft, rail.size, CornerRadius(r * 1.9f),
    )
    drawRoundRect(Color.White.copy(.16f), rail.topLeft, rail.size, CornerRadius(r * 1.9f), style = Stroke(1f))
    val inner = map.bounds(33f)
    drawRect(soft, inner.topLeft, inner.size)
    val surface = Brush.radialGradient(listOf(soft, cloth), center, bed.maxDimension * .67f)
    drawRect(surface, bed.topLeft, bed.size)
    val geometry = TableProfiles.forTable(table)?.geometry ?: return
    for (cushion in geometry.cushions) {
        drawLine(Color.Black.copy(.48f), map.at(cushion.a), map.at(cushion.b), r * .24f)
    }
    val w = table.widthMm.toFloat()
    val h = table.heightMm.toFloat()
    for (side in listOf(-59f, w + 59f)) {
        for (i in 1..7) if (i != 4) drawCircle(Color.White.copy(.5f), r * .14f, map.at(side, h * i / 8))
    }
    for (side in listOf(-59f, h + 59f)) {
        for (i in 1..3) drawCircle(Color.White.copy(.5f), r * .14f, map.at(w * i / 4, side))
    }
    drawLine(Color.White.copy(.24f), map.at(0f, h * .75f), map.at(w, h * .75f), 1.dp.toPx())
    drawCircle(Color.White.copy(.4f), r * .18f, map.at(w / 2, h * .25f))
    for (pocket in geometry.pockets.values) drawPocket(pocket, map, surface, soft)
}

/** 库鼻沿计算弧线画到袋内。台布切线、后沿和阴影仅作示意，绝不参与碰撞。 */
private fun DrawScope.drawPocket(pocket: PocketModel, map: TableMap, cloth: Brush, edge: Color) {
    val corners = pocket.corner
    val steps = 36
    val left = List(steps + 1) { map.at(pocket.lip(-1, it.toDouble() / steps)) }
    val right = List(steps + 1) { map.at(pocket.lip(1, it.toDouble() / steps)) }
    val mouth = if (corners) 22 else 31
    val lip = if (corners) 18 else 16
    val aperture = Path().apply {
        moveTo(left[lip].x, left[lip].y)
        for (i in lip + 1..mouth) lineTo(left[i].x, left[i].y)
        fun arc(to: Offset, index: Int, depth: Double) {
            val z = pocket.local(pocket.lip(1, index.toDouble() / steps)).y
            val control = map.at(pocket.world(0.0, 2 * depth - z))
            quadraticTo(control.x, control.y, to.x, to.y)
        }
        arc(right[mouth], mouth, if (corners) 64.0 else 74.0)
        for (i in mouth - 1 downTo lip) lineTo(right[i].x, right[i].y)
        arc(left[lip], lip, if (corners) -19.0 else 10.0)
        close()
    }
    // 从直库切点之间补齐台布，肩部仅向栏杆一侧加厚。
    val bed = Path().apply {
        moveTo(left[0].x, left[0].y)
        for (i in 1..mouth) lineTo(left[i].x, left[i].y)
        for (i in mouth downTo 0) lineTo(right[i].x, right[i].y)
        close()
    }
    drawPath(bed, cloth)
    val shoulders = listOf(left, right).map { points ->
        Path().apply {
            moveTo(points.first().x, points.first().y)
            for (i in 1..mouth) lineTo(points[i].x, points[i].y)
        }
    }
    shoulders.forEachIndexed { index, shoulder ->
        val band = Path().apply {
            addPath(shoulder)
            for (i in mouth downTo 0) {
                val p = map.at(pocket.lip(if (index == 0) -1 else 1, i.toDouble() / steps, 28.0))
                lineTo(p.x, p.y)
            }
            close()
        }
        drawPath(band, edge)
    }
    drawPath(aperture, Color(0xFF08090A))
    for (shoulder in shoulders) drawPath(shoulder, Color.Black.copy(.48f), style = Stroke(map.radius * .24f))
}

internal fun DrawScope.drawBall(kind: BallKind, pos: Offset, r: Float, id: String = "", shadow: Boolean = true) {
    if (r <= 0) return
    val tint = when (kind) {
        BallKind.CUE -> Color(0xFFFFF9EB)
        BallKind.EIGHT -> Color(0xFF101113)
        BallKind.UNKNOWN -> Color(0xFFADABB4)
        else -> when (id.toIntOrNull()?.rem(8)) {
            1 -> Color(0xFFFFBC25)
            2 -> Color(0xFF3273FF)
            3 -> Color(0xFFEE4140)
            4 -> Color(0xFFA262DC)
            5 -> Color(0xFFFF732D)
            6 -> Color(0xFF229859)
            7 -> Color(0xFF9B3134)
            else -> if (kind == BallKind.STRIPE) Color(0xFF4088FF) else Color(0xFFEE5B3D)
        }
    }
    val white = Color(0xFFFFFCF6)
    if (shadow) drawCircle(Color.Black.copy(.42f), r * 1.04f, pos + Offset(r * .09f, r * .23f))
    drawCircle(if (kind == BallKind.STRIPE) white else tint, r, pos)
    if (kind == BallKind.STRIPE) {
        rotate(-28f, pos) {
            clipRect(pos.x - r, pos.y - r * .45f, pos.x + r, pos.y + r * .45f) {
                drawCircle(tint, r, pos)
            }
        }
    }
    if (kind == BallKind.EIGHT) {
        drawCircle(white, r * .52f, pos)
        for (y in listOf(-1, 1)) drawCircle(
            tint, .155f * r, pos + Offset(0f, y * .15f * r), style = Stroke(r * .095f),
        )
    } else if (kind == BallKind.UNKNOWN) {
        drawCircle(Color(0xFFFFC462), r * .52f, pos, style = Stroke(r * .2f))
    }
    drawCircle(
        Brush.radialGradient(
            0f to Color.White.copy(.47f), .35f to Color.Transparent, .65f to Color.Black.copy(.08f),
            1f to Color.Black.copy(.45f), center = pos - Offset(r * .32f, r * .41f), radius = r * 1.5f,
        ),
        r, pos,
    )
    drawCircle(Color.White.copy(.76f), .13f * r, pos - Offset(r * .42f, r * .52f))
    drawCircle(Color.White.copy(.24f), r, pos, style = Stroke(r * .045f))
}
