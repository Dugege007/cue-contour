package io.github.dugege007.cuecontour.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.dugege007.cuecontour.capture.*
import io.github.dugege007.cuecontour.core.*
import androidx.compose.foundation.gestures.*
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt

internal data class FrozenScene(
    val image: FrozenFrame, val camera: CameraCalibration, val corners: List<ImagePoint>,
)

private data class Mark(
    val point: ImagePoint,
    val ink: Color,
    val radiusPx: Double = 0.0,
    val number: Int? = null,
    val selected: Boolean = false,
)

@Composable
internal fun CornerCanvas(
    image: FrozenFrame,
    corners: List<ImagePoint>,
    set: (List<ImagePoint>) -> Unit,
    modifier: Modifier,
) {
    val marks = corners.mapIndexed { i, point ->
        Mark(point, if (i <= 1) Color(0xFFFFD078) else Color.White, number = i + 1)
    }
    fun replace(i: Int, pt: ImagePoint) = set(corners.toMutableList().apply { this[i] = pt })
    FrozenCanvas(
        image, marks, true, true, modifier.testTag("corners"),
        tap = { index, pt ->
            if (index == null && corners.size < 4) set(corners + pt)
            else if (index != null) replace(index, pt)
        },
        move = ::replace,
    )
}

@Composable
internal fun BallCanvas(
    scene: FrozenScene,
    draft: LayoutDraft,
    selected: String?,
    editing: Boolean,
    onTap: (Ball?, TablePoint) -> Unit,
    onMove: (String, TablePoint) -> Unit,
    modifier: Modifier,
    focusRequest: Int,
) {
    val pose = scene.camera
    val invalid = draft.issue?.ids.orEmpty()
    val marks = draft.balls.map { ball ->
        val color = when {
            ball.kind == BallKind.UNKNOWN -> Color(0xFFFFD283)
            ball.id in invalid -> Color(0xFFFF7373)
            else -> Color.White
        }
        Mark(
            pose.ballPixel(ball.center), color, pose.radiusPx(ball.center),
            selected = ball.id == selected,
        )
    }
    fun position(point: ImagePoint): TablePoint? = pose.ballAt(point)?.takeIf {
        it.xMm in 0.0..draft.table.widthMm && it.yMm in 0.0..draft.table.heightMm
    }
    FrozenCanvas(
        scene.image, marks, false, editing, modifier.testTag("photoBalls"), focusRequest,
        guide = if (editing) scene.corners else emptyList(),
        tap = { index, pt ->
            val ball = index?.let { draft.balls.getOrNull(it) }
            val at = position(pt) ?: ball?.center
            if (at != null) onTap(ball, at)
        },
        move = { index, pt ->
            val ball = draft.balls.getOrNull(index)
            val at = position(pt)
            if (ball != null && at != null) onMove(ball.id, at)
        },
    )
}

@Composable
private fun FrozenCanvas(
    frame: FrozenFrame, marks: List<Mark>, corners: Boolean, editing: Boolean,
    modifier: Modifier,
    focusRequest: Int = 0,
    guide: List<ImagePoint> = emptyList(),
    tap: (Int?, ImagePoint) -> Unit,
    move: (Int, ImagePoint) -> Unit,
) {
    val image = remember(frame) { frame.bitmap.asImageBitmap() }
    val latest by rememberUpdatedState(marks)
    val click by rememberUpdatedState(tap)
    val drag by rememberUpdatedState(move)
    var measured by remember { mutableStateOf(IntSize.Zero) }
    val fit = remember(frame, measured) {
        FitFrame(image.width, image.height, maxOf(1, measured.width), maxOf(1, measured.height))
    }
    var mapping by remember(fit) { mutableStateOf(fit) }
    var active by remember(fit) { mutableStateOf<Pair<Int, Offset>?>(null) }
    val touch = with(LocalDensity.current) { 22.dp.toPx() }
    fun screen(p: ImagePoint): Offset = mapping.screen(p).let { Offset(it.xPx.toFloat(), it.yPx.toFloat()) }
    fun Offset.px() = ImagePoint(x.toDouble(), y.toDouble())
    fun point(p: Offset) = mapping.image(p.px())
    val center = ImagePoint(measured.width * .5, measured.height * .5)
    val chosen = marks.indexOfFirst { it.selected }.takeIf { it >= 0 }
    LaunchedEffect(chosen, focusRequest) {
        if (chosen != null && mapping.zoom > 1) {
            mapping = mapping.transform(mapping.screen(marks[chosen].point), center, 1.0)
        }
    }
    fun inside(p: ImagePoint) = p.xPx in 0.0..image.width.toDouble() && p.yPx in 0.0..image.height.toDouble()
    fun nearest(p: Offset): Int? = latest.indices.minByOrNull { (screen(latest[it].point) - p).getDistance() }
        ?.takeIf { (screen(latest[it].point) - p).getDistance() <= maxOf(touch, (latest[it].radiusPx * mapping.scale).toFloat()) }
    val paint = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.BLACK
        textAlign = android.graphics.Paint.Align.CENTER
        isFakeBoldText = true
    } }
    Box(modifier.clipToBounds().background(Color.Black)) {
        Canvas(
            Modifier.fillMaxSize().onSizeChanged { measured = it }
                .pointerInput(fit, editing) {
                    if (measured == IntSize.Zero) return@pointerInput
                    try {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            val index = nearest(down.position)
                            val start = index?.let { screen(latest[it].point) }
                            var moved = false
                            var multi = false
                            do {
                                val event = awaitPointerEvent()
                                if (event.changes.any { it.isConsumed }) break
                                if (event.changes.size > 1) {
                                    multi = true
                                    active = null
                                    val from = event.calculateCentroid(useCurrent = false)
                                    if (from.isSpecified) {
                                        mapping = mapping.transform(
                                            from.px(), (from + event.calculatePan()).px(), event.calculateZoom().toDouble(),
                                        )
                                    }
                                } else if (!multi) {
                                    val change = event.changes.first()
                                    val delta = change.position - down.position
                                    if (delta.getDistance() > viewConfiguration.touchSlop) moved = true
                                    if (moved && editing && index != null && start != null) {
                                        if (inside(point(start + delta))) active = index to (start + delta)
                                    } else if (moved && mapping.zoom > 1) {
                                        mapping = mapping.transform(change.previousPosition.px(), change.position.px(), 1.0)
                                    }
                                    if (!change.pressed) {
                                        if (moved) active?.let { (i, p) -> drag(i, point(p)) }
                                        else if (inside(point(down.position))) click(index, point(down.position))
                                    }
                                }
                                event.changes.forEach { it.consume() }
                            } while (event.changes.any { it.pressed })
                            active = null
                        }
                    } finally {
                        active = null
                    }
                },
        ) {
            val area = IntSize(
                (image.width * mapping.scale).roundToInt().coerceAtLeast(1),
                (image.height * mapping.scale).roundToInt().coerceAtLeast(1),
            )
            drawImage(image, dstOffset = IntOffset(mapping.left.roundToInt(), mapping.top.roundToInt()), dstSize = area)
            val pts = marks.mapIndexed { i, mark -> active?.takeIf { it.first == i }?.second ?: screen(mark.point) }
            // 核对球位时沿用标定图的边线和同一缩放映射。四角不参与球的点击和拖动。
            val outline = if (corners) pts else guide.map(::screen)
            if (outline.size == 4) {
                val outside = Path().apply {
                    fillType = PathFillType.EvenOdd
                    addRect(Rect(Offset.Zero, size))
                    moveTo(outline[0].x, outline[0].y)
                    for (i in 1..3) lineTo(outline[i].x, outline[i].y)
                    close()
                }
                drawPath(outside, Color.Black.copy(if (corners) .58f else .36f))
            }
            for (i in outline.indices) {
                if (i == outline.lastIndex && outline.size != 4) break
                val a = outline[i]
                val b = outline[(i + 1) % outline.size]
                drawLine(Color.Black.copy(.54f), a, b, 3.dp.toPx())
                drawLine(if (i == 0) Color(0xFFFFD078) else Color.White, a, b, 1.5.dp.toPx())
            }
            if (!corners) outline.forEachIndexed { i, p ->
                drawCircle(Color.Black.copy(.6f), 4.dp.toPx(), p)
                drawCircle(if (i <= 1) Color(0xFFFFD078) else Color.White, 3.dp.toPx(), p)
            }
            marks.forEachIndexed { i, mark ->
                val p = pts[i]
                if (corners) {
                    drawCircle(Color.Black.copy(.58f), 13.dp.toPx(), p)
                    drawCircle(mark.ink, 11.dp.toPx(), p)
                    paint.textSize = 12.sp.toPx()
                    drawContext.canvas.nativeCanvas.drawText(mark.number.toString(), p.x, p.y + paint.textSize * .36f, paint)
                } else {
                    val r = maxOf(3.dp.toPx(), (mark.radiusPx * mapping.scale).toFloat()) + 1.dp.toPx()
                    drawCircle(Color.Black.copy(.58f), r, p, style = Stroke(3.dp.toPx()))
                    drawCircle(mark.ink, r, p, style = Stroke(1.4.dp.toPx()))
                    if (mark.selected) {
                        drawCircle(Color(0xFFFFD078), r + 5.dp.toPx(), p, style = Stroke(2.dp.toPx()))
                        drawCircle(Color(0xFFFFD078), 3.dp.toPx(), p - Offset(0f, r + 11.dp.toPx()))
                    }
                }
            }
            active?.let { (_, p) ->
                val r = minOf(46.dp.toPx(), size.minDimension * .22f)
                val x = if (p.x < size.width / 2) size.width - r - 6.dp.toPx() else r + 6.dp.toPx()
                val lens = Offset(x, r + 6.dp.toPx())
                val q = point(p)
                val zoom = maxOf(1f, mapping.scale.toFloat() * 3)
                clipPath(Path().apply { addOval(Rect(lens, r)) }) {
                    drawCircle(Color.Black, r, lens)
                    drawImage(
                        image,
                        dstOffset = IntOffset((x - q.xPx * zoom).roundToInt(), (lens.y - q.yPx * zoom).roundToInt()),
                        dstSize = IntSize((image.width * zoom).roundToInt(), (image.height * zoom).roundToInt()),
                    )
                    val v = Offset(12.dp.toPx(), 0f)
                    val u = Offset(0f, 12.dp.toPx())
                    drawLine(Color.White, lens - v, lens + v, 1.dp.toPx())
                    drawLine(Color.White, lens - u, lens + u, 1.dp.toPx())
                }
                drawCircle(Color.White, r, lens, style = Stroke(1.dp.toPx()))
            }
        }
        if (active == null) {
            FilledTonalButton(
                onClick = {
                    val focus = chosen?.let { mapping.screen(marks[it].point) } ?: center
                    mapping = if (mapping.zoom > 1) fit else fit.transform(focus, center, 3.0)
                },
                modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = Color(0xB32B2C2F), contentColor = Color.White,
                ),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
            ) { Text(if (mapping.zoom > 1) "全图" else "放大") }
        }
    }
}
