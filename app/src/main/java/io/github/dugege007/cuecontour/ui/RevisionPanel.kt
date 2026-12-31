package io.github.dugege007.cuecontour.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.dugege007.cuecontour.core.*
import io.github.dugege007.cuecontour.history.*
import java.util.Locale
import kotlin.math.*

internal val ShoulderSite.title get() = "${pocket.label} · ${rail.label}侧"
internal fun Double.measureLabel() = if (kotlin.math.abs(this) < .0005) "0"
    else String.format(Locale.ROOT,"%.3f",this).trimEnd('0').trimEnd('.')

@Composable
internal fun DimensionChanges(old: TableShape, new: TableShape, profile: Boolean = false) {
    val palette = MaterialTheme.colorScheme
    @Composable
    fun row(label: String, a: Dimension?, b: Dimension?) {
        if (a == b) return
        val before = a?.mm?.measureLabel() ?: "未测"
        val after = b?.mm?.measureLabel() ?: "未测"
        val delta = if (a != null && b != null) {
            val shift = b.mm-a.mm
            val prefix = if (shift > 0) "+" else ""
            "（$prefix${shift.measureLabel()}）"
        } else ""
        val locked = if (b?.locked == true) " · 已锁定" else ""
        Text("$label  $before → $after mm$delta$locked",style=MaterialTheme.typography.bodySmall,color=palette.primary)
    }
    Column(Modifier.fillMaxWidth().testTag("dimensionChanges"),verticalArrangement=Arrangement.spacedBy(3.dp)) {
        row("内沿宽",old.width,new.width)
        row("内沿长",old.length,new.length)
        row("球径",old.ball,new.ball)
        for (rail in RailId.entries) {
            row("${rail.label}高度",old.rails[rail]?.height,new.rails[rail]?.height)
            for (start in listOf(true,false)) {
                val site = ShoulderSite(rail,start)
                val a = site.jaw(old)
                val b = site.jaw(new)
                if (a == b) continue
                Text(site.title,style=MaterialTheme.typography.labelLarge)
                row("切点距",a?.tangent,b?.tangent)
                row("圆弧半径",a?.radius,b?.radius)
                if (profile && a != null && b != null) ShoulderDetail(a,b)
            }
        }
    }
}

/** 两条轮廓在同一个毫米坐标系中等比放大，网格为 10 mm。 */
@Composable
private fun ShoulderDetail(old: Shoulder, next: Shoulder) {
    val colors = MaterialTheme.colorScheme
    val ink = if (colors.surface.luminance() < .35f) Color(0xFF68EBC7) else Color(0xFF006953)
    val base = colors.onSurfaceVariant
    val label = "袋肩局部 · 虚线原版，实线候选，每格 10 mm"
    Surface(Modifier.fillMaxWidth(),shape=MaterialTheme.shapes.medium,color=colors.surfaceContainer) {
        Column(Modifier.padding(horizontal=10.dp,vertical=8.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            Text(label,style=MaterialTheme.typography.labelSmall)
            Canvas(Modifier.fillMaxWidth().height(134.dp).testTag("jawProfile").semantics {
                contentDescription=label
            }) {
                val first = min(old.tangent.mm-old.radius.mm,next.tangent.mm-next.radius.mm)
                val last = max(old.tangent.mm,next.tangent.mm)+8
                val depth = max(old.radius.mm,next.radius.mm)
                val scale = min(size.width/(last-first+8),size.height/(depth+7))
                fun at(x: Double,y: Double) = center + Offset(((x-(first+last)/2)*scale).toFloat(),
                    ((depth/2-y)*scale).toFloat())
                val grid = base.copy(.18f)
                val nx = ceil(size.width/scale/20).toInt()
                val ny = ceil(size.height/scale/20).toInt()
                for (i in -nx..nx) {
                    val x = center.x+(i*10*scale).toFloat()
                    drawLine(grid,Offset(x,0f),Offset(x,size.height),1f)
                }
                for (i in -ny..ny) {
                    val y = center.y+(i*10*scale).toFloat()
                    drawLine(grid,Offset(0f,y),Offset(size.width,y),1f)
                }
                fun plot(j: Shoulder, color: Color, dash: Boolean) {
                    val r = j.radius.mm
                    val t = j.tangent.mm
                    val path = Path()
                    val from = at(last,.0)
                    path.moveTo(from.x,from.y)
                    for (i in 0..96) {
                        val a = i*PI/192
                        val p = at(t-r*sin(a),r*(1-cos(a)))
                        path.lineTo(p.x,p.y)
                    }
                    val effect = if (dash) PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(),4.dp.toPx())) else null
                    drawPath(path,color,style=Stroke(if (dash) 1.2.dp.toPx() else 2.dp.toPx(),pathEffect=effect))
                    for (p in listOf(at(t,.0),at(t-r,r))) drawCircle(color,if (dash) 1.8.dp.toPx() else 2.6.dp.toPx(),p)
                }
                plot(next,ink,false)
                plot(old,base,true)
            }
        }
    }
}

@Composable
internal fun RevisionResult(proof: RevisionEvidence) {
    val part = proof.parts[proof.latest]
    if (part != null) {
        val left = part.before
        val right = part.after
        Text("${part.coverage.site.title} · ${part.views} 个有效方向",style=MaterialTheme.typography.titleSmall)
        Text("独立复核 · 拟合值，尚未验证实拍球路",style=MaterialTheme.typography.labelMedium)
        @Composable
        fun score(label: String, a: Double, b: Double, unit: String = "mm") {
            Text("$label  ${a.measureLabel()} → ${b.measureLabel()} $unit",style=MaterialTheme.typography.bodySmall)
        }
        score("袋肩误差 P95",left.p95Mm,right.p95Mm)
        score("袋肩最大误差",left.maxMm,right.maxMm)
        score("邻肩最大误差",left.neighbourMm,right.neighbourMm)
        score("整桌投影最大误差",left.registrationPx,right.registrationPx,"px")
        score("球心最大误差",left.ballMm,right.ballMm)
    } else if (proof.addedSites > 0) {
        Text("新增 ${proof.addedSites} 处已复核的静态定位细节，几何尺寸未变。",style=MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun RevisionPanel(
    previous: TableShape, candidate: TableShape, proof: RevisionEvidence?, busy: Boolean, error: String?,
    cancel: () -> Unit, accept: () -> Unit,
) {
    val critical = proof?.latest != null || proof == null
    var showingOld by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest={ if (!busy) cancel() },
        title={ Text(if (showingOld) "当前版本" else "复核新版本") },
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(7.dp)) {
                DimensionChanges(previous,candidate,profile=true)
                if (proof != null) RevisionResult(proof)
                else Text("手动指定的改动将锁定。不会自动认桌或提供实拍推荐。",style=MaterialTheme.typography.bodySmall)
                Text(if (critical) "保存后下次选用。请重新核对四角和球位，已存球局不受影响。"
                    else "仅补充经验证的定位细节，下次扫描仍需重新对齐。",style=MaterialTheme.typography.bodySmall)
                if (critical) {
                    TextButton({ showingOld = !showingOld }) { Text(if (showingOld) "查看候选" else "查看原版") }
                    TablePreview(if (showingOld) previous else candidate)
                }
                if (error != null) Text(error,color=MaterialTheme.colorScheme.error)
            }
        },
        confirmButton={ TextButton(accept,enabled=!busy && !showingOld) { Text("采纳新版本") } },
        dismissButton={ TextButton(cancel,enabled=!busy) { Text("暂不采纳") } },
    )
}
