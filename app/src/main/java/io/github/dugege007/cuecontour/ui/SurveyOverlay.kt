package io.github.dugege007.cuecontour.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import io.github.dugege007.cuecontour.core.*

internal enum class SurveyPause(val label: String) {
    SEARCH("请靠近一张球桌"), MOVING("请等球停稳"), LOST("请重新对齐"),
    MANUAL("手动核对"), REVIEWED("已手动核对"), AIM(""),
}

/**
 * 仅供有同步测点的来源。预览、绘制和触点共用同一个窗口，不因顶部或录像区改变坐标。
 * 无投影时只留下文字。核对按钮由调用方放在取景控件中，不吸收画面或录像按钮的触摸。
 */
@Composable
internal fun SurveyOverlay(
    state: SurveyFrame?, pause: SurveyPause?, nowNs: () -> Long, modifier: Modifier = Modifier,
    name: String? = null, top: Dp = 0.dp, bottom: Dp = 0.dp, simplify: Boolean = false,
) {
    if (pause == SurveyPause.AIM) return
    val scale = rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    val reduced = simplify || scale == 0f
    val clock by rememberUpdatedState(nowNs)
    val density = LocalDensity.current
    val stroke = with(density) { 1.6.dp.toPx() }
    val source = state.takeIf { pause == null }
    val tick = rememberPreviewTime(source,clock) { source?.valid(it) == true }
    val time = tick ?: 0L
    BoxWithConstraints(modifier) {
        val tracked = source?.takeIf {
            tick != null && it.frame.preview.width == constraints.maxWidth &&
                it.frame.preview.height == constraints.maxHeight && it.valid(time)
        }
        val drawing = remember(tracked,stroke) { tracked?.let { SurveyDrawing(it,time,stroke) } }
        val aligned = tracked != null && !tracked.ready && !tracked.unresolved &&
            time - tracked.alignedNs < 220_000_000L && !reduced
        val title = when {
            pause != null -> pause.label
            tracked == null || drawing == null -> SurveyPause.LOST.label
            aligned && tracked.returning -> (name?.take(12) ?: "球桌") + "已对齐 · 正在查球"
            aligned -> "正在建立球桌"
            else -> drawing.hint
        }
        val check = tracked?.ready == true && (tracked.completedNs != null || reduced)
        if (drawing != null) {
            Canvas(Modifier.matchParentSize().testTag("surveyInk")) {
                val y1 = top.toPx()
                val y2 = size.height-bottom.toPx()
                if (y1 < y2) clipRect(top=y1,bottom=y2) { drawing.draw(this,clock(),reduced) }
            }
        }
        Box(Modifier.fillMaxSize().padding(top=top,bottom=bottom).padding(horizontal=10.dp),
            contentAlignment = Alignment.TopCenter) {
            Surface(color=Color(0xE314201F),contentColor=Color.White,shape=RoundedCornerShape(14.dp),
                modifier=Modifier.semantics(mergeDescendants=true) { liveRegion = LiveRegionMode.Polite }
                    .testTag("surveyStatus")) {
                Row(Modifier.padding(horizontal=14.dp,vertical=7.dp),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    if (check) {
                        val start = tracked.completedNs
                        Canvas(Modifier.size(19.dp).testTag("surveyCheck")) {
                            val u = if (reduced || start == null) 1f
                                else ((time-start)/180_000_000f).coerceIn(0f,1f)
                            val a = Offset(size.width*.1f,size.height*.53f)
                            val b = Offset(size.width*.38f,size.height*.8f)
                            val c = Offset(size.width*.9f,size.height*.18f)
                            drawLine(scanMint,a,a+(b-a)*(u/.32f).coerceAtMost(1f),2.4.dp.toPx(),StrokeCap.Round)
                            if (u > .32f) drawLine(scanMint,b,b+(c-b)*((u-.32f)/.68f),2.4.dp.toPx(),StrokeCap.Round)
                        }
                    }
                    Column(Modifier.weight(1f,fill=false)) {
                        Text(title,maxLines=2,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.labelLarge)
                        if (tracked != null && !tracked.ready && !aligned) {
                            val stable = tracked.fusion.evidence.count { it.views >= 2 && !it.locked }
                            Text("库 ${tracked.rails.size}/6   袋 ${tracked.pockets.size}/6   " +
                                "区 ${6-tracked.missing.size}/6   复见 $stable 颗",
                                color=scanMint,style=MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}

/** 只返回可编辑的草稿。即使完成事件刚刚出现也必须重新检查帧和目标。 */
@Composable
internal fun SurveyReviewButton(
    state: SurveyFrame, nowNs: () -> Long, show: (LayoutDraft, Boolean) -> Unit,
) {
    if (rememberPreviewTime(state,nowNs,state::valid) == null) return
    val caption = if (state.ready) "核对球位" else "手动核对"
    Button({
        if (state.valid(nowNs())) show(LayoutDraft(state.frame.table,state.fusion.estimate.balls),state.ready)
    }) { Text(caption) }
}
