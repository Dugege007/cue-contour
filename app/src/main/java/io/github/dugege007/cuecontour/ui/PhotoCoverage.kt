package io.github.dugege007.cuecontour.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import io.github.dugege007.cuecontour.core.*

internal val TableZone.label get() = when (this) {
    TableZone.TOP_LEFT -> "左上"
    TableZone.TOP_RIGHT -> "右上"
    TableZone.MIDDLE_LEFT -> "左中"
    TableZone.MIDDLE_RIGHT -> "右中"
    TableZone.BOTTOM_LEFT -> "左下"
    TableZone.BOTTOM_RIGHT -> "右下"
}

private val missingInk = Color(0xFFFFC36B)

private fun FusionReport.suggestion(): String {
    val unseen = TableZone.entries.filter { zoneViews.getValue(it) == 0 }
    val once = TableZone.entries.filter { zoneViews.getValue(it) == 1 }
    fun List<TableZone>.where() = joinToString("、") { it.label }
    return when {
        acceptedViews >= 8 && estimate.needsRescan -> "已对照 8 张，仍有疑点。请返回逐颗核对。"
        unseen.isNotEmpty() -> "竖向图的${unseen.where()}还没看清，请避开遮挡。"
        once.size == 6 -> "换个角度补拍全桌，保留四角。"
        once.isNotEmpty() -> "换个角度，拍清竖向图的${once.where()}。"
        revisit.isNotEmpty() -> "请复核竖向图的${revisit.sortedBy { it.ordinal }.where()}球位。"
        acceptedViews < 3 -> "再换个方向拍全桌，核对候选球。"
        estimate.needsRescan -> "请核对类别、重叠和母球位置。"
        else -> "请逐颗核对，留意漏球和错位。"
    }
}

/** 示意图固定按桌轴竖排。实景未验位，绝不把缺区描到另一张照片上。 */
@Composable
internal fun PhotoCoverage(report: FusionReport) {
    val colors = MaterialTheme.colorScheme
    val seen = report.zoneViews.values.count { it >= 2 }
    val title = "多角度覆盖 $seen/6 区"
    val suggestion = report.suggestion()
    val tags = TableZone.entries.joinToString("，") { "${it.label}${report.zoneViews.getValue(it)}个方向" }
    Row(Modifier.fillMaxWidth().testTag("photoCoverage").semantics(mergeDescendants = true) {
        stateDescription = tags
        liveRegion = LiveRegionMode.Polite
    },verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Canvas(Modifier.size(36.dp,60.dp)) {
            val w = size.width / 2
            val h = size.height / 3
            val inset = 1.5.dp.toPx()
            val corner = CornerRadius(3.dp.toPx())
            for (zone in TableZone.entries) {
                val xy = Offset(w * (zone.ordinal % 2),h * (zone.ordinal / 2))
                val from = xy + Offset(inset,inset)
                val cell = Size(w - 2 * inset,h - 2 * inset)
                val pending = zone in report.revisit
                val ink = if (pending) missingInk else colors.primary
                drawRoundRect(ink.copy(.14f),from,cell,corner)
                drawRoundRect(ink,from,cell,corner,style = Stroke(1.dp.toPx()))
                val center = xy + Offset(w / 2,h / 2)
                val n = minOf(2,report.zoneViews.getValue(zone))
                repeat(n) { i ->
                    val dx = if (n == 1) 0f else (i * 2 - 1) * 2.5.dp.toPx()
                    drawCircle(ink,1.6.dp.toPx(),center + Offset(dx,0f))
                }
            }
        }
        Column(Modifier.weight(1f)) {
            Text(title,style = MaterialTheme.typography.labelLarge)
            Text(suggestion,color = colors.onSurfaceVariant,style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** 只读平面图底层。在球下描缺区，缩放、横握与点球使用同一台面变换。 */
internal fun DrawScope.drawCoverage(report: FusionReport, map: TableMap) {
    val w = map.table.widthMm.toFloat() / 2
    val h = map.table.heightMm.toFloat() / 3
    val dash = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(),4.dp.toPx()))
    for (zone in report.revisit) {
        val x = w * (zone.ordinal % 2)
        val y = h * (zone.ordinal / 2)
        val a = map.at(x,y)
        val b = map.at(x+w,y+h)
        val r = Rect(minOf(a.x,b.x),minOf(a.y,b.y),maxOf(a.x,b.x),maxOf(a.y,b.y)).deflate(4.dp.toPx())
        if (r.width > 0 && r.height > 0) drawRoundRect(missingInk,r.topLeft,r.size,
            CornerRadius(5.dp.toPx()),style = Stroke(1.5.dp.toPx(),pathEffect = dash))
    }
}
