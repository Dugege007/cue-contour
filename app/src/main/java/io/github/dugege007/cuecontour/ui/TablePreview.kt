package io.github.dugege007.cuecontour.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.dugege007.cuecontour.core.*
import kotlin.math.*

/** 只使用本次展示的修订重建网格。不加载相机、旧局或外部贴图。 */
@Composable
internal fun TablePreview(shape: TableShape) {
    var degrees by rememberSaveable { mutableFloatStateOf(63f) }
    val surfaces = remember(shape) { runCatching { ShapeBuilder(.12).build(shape) }.getOrNull() }
    if (surfaces == null) {
        Text("暂时无法生成预览，保留原参数。", color = MaterialTheme.colorScheme.error)
        return
    }
    val colors = MaterialTheme.colorScheme
    val ink = colors.onSurfaceVariant
    val angle = ((degrees.roundToInt() % 360) + 360) % 360
    Column(
        Modifier.fillMaxWidth().background(colors.surface, RoundedCornerShape(18.dp)).padding(12.dp),
    ) {
        Canvas(
            Modifier.fillMaxWidth().height(184.dp).testTag("tablePreview")
                .semantics { contentDescription = "球桌预览，已旋转 $angle 度" }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures { _, dx -> degrees = (degrees + dx * 180f / size.width) % 360f }
                },
        ) {
            val w = shape.width.mm
            val l = shape.length.mm
            val c = cos(degrees * PI / 180)
            val s = sin(degrees * PI / 180)
            val scale = min(size.width / (abs(w * c) + abs(l * s) + 370),
                size.height / ((abs(w * s) + abs(l * c) + 340) * .64 + 160))
            fun depth(x: Double, y: Double) = (x - w / 2) * s + (y - l / 2) * c
            fun point(x: Double, y: Double, z: Double = .0) = center + Offset(
                (((x - w / 2) * c - (y - l / 2) * s) * scale).toFloat(),
                ((depth(x, y) * .64 - z * .768) * scale).toFloat(),
            )
            fun ring(extra: Double, z: Double) = listOf(
                point(-extra, -extra, z), point(w + extra, -extra, z),
                point(w + extra, l + extra, z), point(-extra, l + extra, z),
            )
            fun path(points: List<Offset>) = Path().apply {
                moveTo(points.first().x, points.first().y)
                for (p in points.drop(1)) lineTo(p.x, p.y)
                close()
            }
            val top = ring(116.0, 0.0)
            val below = ring(116.0, -116.0)
            drawPath(path(ring(136.0, -142.0)), Color.Black.copy(.32f))
            for (i in top.indices) {
                val j = (i + 1) % 4
                drawPath(path(listOf(top[i], top[j], below[j], below[i])),
                    if (i % 2 == 0) Color(0xff42413e) else Color(0xff343535))
            }
            drawPath(path(top), Color(0xff303734))
            drawPath(path(top), Color(0xffaaa289), style = Stroke(.85.dp.toPx()))
            drawPath(path(ring(.0, .0)), Brush.linearGradient(
                listOf(Color(0xff22936c), Color(0xff155945)), point(.0, .0), point(w, l),
            ))
            drawLine(Color.White.copy(.20f), point(.0, l * .75), point(w, l * .75), .8.dp.toPx())
            drawCircle(Color.White.copy(.65f), 1.2.dp.toPx(), point(w / 2, l * .25))
            // 将真实弧线顶面和前缘投到同一视角。没有测线的库段保留空缺。
            for ((_, rail) in surfaces.cushions.entries.sortedBy { (_, rail) ->
                rail.nose.sumOf { depth(it.x, it.y) } / rail.nose.size
            }) {
                val vertices = rail.solid.vertices.map { point(it.x, it.y, it.z) }
                for ((a, b, d) in rail.solid.faces) {
                    val u = vertices[b] - vertices[a]
                    val v = vertices[d] - vertices[a]
                    if (u.x * v.y - u.y * v.x <= 0f) continue
                    val heights = rail.solid.vertices
                    val topFace = heights[a].z == heights[b].z && heights[a].z == heights[d].z
                    val color = if (topFace) Color(0xff3caa82) else Color(0xff154735)
                    val face = path(listOf(vertices[a], vertices[b], vertices[d]))
                    drawPath(face, color)
                    drawPath(face, color, style = Stroke(.55f))
                }
            }
            for (id in PocketId.entries) {
                val p = shape.anchor(id)
                val at = point(p.xMm, p.yMm, 3.0)
                val radius = (scale * 53).toFloat()
                val corner = at - Offset(radius, radius * .64f)
                val hole = Size(radius * 2, radius * 1.28f)
                drawOval(Color(0xff0a1211), corner, hole)
                drawOval(Color(0xffb59e70), corner, hole, style = Stroke(.85.dp.toPx()))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("拖动旋转  $angle°", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = ink)
            TextButton({ degrees = (degrees + 90) % 360 }) { Text("转 90°") }
            TextButton({ degrees = 63f }) { Text("复位") }
        }
    }
}
