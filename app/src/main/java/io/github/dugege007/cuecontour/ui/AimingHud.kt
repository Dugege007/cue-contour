package io.github.dugege007.cuecontour.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import io.github.dugege007.cuecontour.capture.AimingSession
import io.github.dugege007.cuecontour.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private enum class AimPane { VIEW, ROUTES, PICK }
private val hudInk = Color(0xff101919).copy(.90f)

/** 由持有同一条预览与录像流的页面提供安全区。此处不申请相机、不写录像。 */
@Composable
internal fun AimingHud(
    session: AimingSession, record: RecordControls, exit: (ScanExit) -> Unit,
    modifier: Modifier = Modifier, preferences: ViewOptions? = null,
) = key(session) {
    val context = LocalContext.current.applicationContext
    val options = preferences ?: remember(context) { ViewOptions(context) }
    val query = session.request
    val result = session.analysis
    var pane by remember(query,session.ended) { mutableStateOf<AimPane?>(null) }
    var pending by remember(query) { mutableStateOf<BallPick.Confirm?>(null) }
    var cue by remember(query) { mutableStateOf(false) }
    val active = session.observed
    val density = LocalDensity.current
    val tick = rememberPreviewTime(active,session.nowNs) { active != null && session.accepts(active,it) }
    val time = tick ?: 0L
    val scale = rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    val stroke = with(density) { 1.6.dp.toPx().toDouble() }
    val style = HudStyle(session.mode,options.contact,options.style == LineStyle.RIBBON,stroke,options.travelMode)
    val index = session.index
    LaunchedEffect(query,session.ended) {
        if (!session.ended && session.analysis == null) {
            val computed = withContext(Dispatchers.Default) { query.solve() }
            session.submit(query,computed)
        }
    }
    LaunchedEffect(cue) { if (cue) { delay(1800); cue = false } }
    BackHandler { if (pane != null) pane = null else exit(ScanExit.HOME) }
    BoxWithConstraints(modifier) {
        val wide = maxWidth > maxHeight
        val top = 48.dp
        val row = with(density) { maxOf(42.dp,21.sp.toDp()+8.dp) }
        val bottom = row+52.dp
        val topPx = with(density) { top.roundToPx().toFloat() }
        val endPx = constraints.maxHeight-with(density) { bottom.roundToPx().toFloat() }
        val view = active?.takeIf {
            tick != null && it.frame.preview.width == constraints.maxWidth &&
                it.frame.preview.height == constraints.maxHeight && session.accepts(it,time)
        }
        val drawing = remember(view,result,index,style) {
            if (view != null && result != null)
                view.projectShot(result,index,style,time)?.let(::AimDrawing)
            else null
        }
        val shot = drawing?.shot
        fun stillValid(now: Long) = view != null && session.accepts(view,now) &&
            session.analysis === result && session.index == index && session.mode == style.mode &&
            options.contact == style.contact && options.travelMode == style.motion &&
            (options.style == LineStyle.RIBBON) == style.ribbon
        val opacity = remember(shot,time,options.automaticAim,scale) {
            if (view == null && tick != null) 0f // 转屏时暂等匹配的变换，不重置渐显进度。
            else session.fade.sample(if (options.automaticAim) shot?.stance(time) else null,time,scale == 0f).toFloat()
        }
        val reach = with(density) { 24.dp.toPx().toDouble() }
        val tap by rememberUpdatedState<(Offset) -> Unit> { p ->
            if (p.y >= topPx && p.y < endPx) {
                if (pane != null) pane = null
                else if (view != null && session.request === query) {
                    val pick = session.choose(view,ImagePoint(p.x.toDouble(),p.y.toDouble()),reach)
                    cue = pick == BallPick.Cue
                    if (pick is BallPick.Confirm) {
                        pending = pick
                        pane = AimPane.PICK
                    }
                }
            }
        }
        Canvas(Modifier.fillMaxSize().testTag("aimPreview").pointerInput(pane,query) {
            detectTapGestures { tap(it) }
        }) {
            val now = session.nowNs()
            if (drawing != null && stillValid(now)) drawing.draw(this,topPx,endPx,now)
        }
        if (opacity > 0f && shot != null && pane == null) {
            AimOverlap(shot,opacity,{ options.automaticAim && stillValid(session.nowNs()) },
                Modifier.align(Alignment.TopCenter).padding(top = top)
                    .height((minOf(maxHeight/2,maxHeight-bottom)-top).coerceAtLeast(0.dp)).fillMaxWidth())
        }
        val travel = shot?.travel
        val title = when {
            session.moving -> "球已移动，请停稳后重扫"
            session.ended -> "本局已结束，请重扫"
            view == null -> "请重新对齐"
            cue -> "母球 · 点全色球或花色球换组"
            result == null -> "正在计算直进路线"
            result.canConfirmClear -> "核对本组 · 确认已清组"
            session.currentPlan == null -> "暂无直进 · 查看原因"
            shot?.aim == null -> "请让母球和目标球同时入画"
            travel?.scratch != null -> travel.caption
            else -> {
                val plan = requireNotNull(session.currentPlan)
                val hint = if (!options.contact && style.mode != HudMode.TARGET) " · 击球点已关" else ""
                "${style.mode.label} · ${plan.pocketId.label} · ${index+1}/${result.plans.size}$hint"
            }
        }
        fun switch(next: AimPane) { pane = if (pane == next) null else next }
        AimHeader(session.profile.title,pane != null,top,exit) {
            if (pane == null) pane = AimPane.VIEW else pane = null
        }
        AimFooter(session,record,title,row,wide,view != null && result != null,
            { switch(AimPane.ROUTES) },{ pane = null; session.select(it) },
            Modifier.align(Alignment.BottomCenter))
        if (pane != null) {
            val pick = pending
            val edge = if (wide) Alignment.TopEnd else Alignment.TopCenter
            Surface(Modifier.align(edge).padding(top = top,bottom = bottom)
                .widthIn(max = 340.dp).fillMaxWidth().testTag("aimMenu"),
                shape = RoundedCornerShape(bottomStart = 18.dp,bottomEnd = 18.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                key(pane) {
                    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        when (pane) {
                            AimPane.VIEW -> AimViewChoices(session,options) { pane = null }
                            AimPane.ROUTES -> if (view == null) Text("请重新对齐")
                                else AimRouteChoices(session) { pane = null }
                            AimPane.PICK -> if (view == null || pick == null) Text("请重新对齐")
                                else AimPickChoices(session,pick,view,time) { pane = null }
                            null -> Unit
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AimHeader(
    table: String, open: Boolean, height: Dp, exit: (ScanExit) -> Unit, toggle: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().height(height).background(hudInk).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        @Composable
        fun control(title: String, modifier: Modifier = Modifier, action: () -> Unit) {
            TextButton(action,modifier,contentPadding = PaddingValues(horizontal = 4.dp)) {
                Text(title,color = Color.White,fontSize = 14.sp,maxLines = 1,overflow = TextOverflow.Ellipsis)
            }
        }
        control("返回") { exit(ScanExit.HOME) }
        control(table,Modifier.weight(1f)) { exit(ScanExit.SWITCH) }
        control("重扫") { exit(ScanExit.RESCAN) }
        control(if (open) "收起" else "视图",action = toggle)
    }
}

@Composable
private fun AimFooter(
    session: AimingSession, record: RecordControls, status: String, row: Dp, wide: Boolean,
    enabled: Boolean, routes: () -> Unit, choose: (BallGroup) -> Unit, modifier: Modifier,
) {
    Column(modifier.fillMaxWidth().background(hudInk).padding(horizontal = 8.dp)) {
        val compact = wide
        Row(Modifier.fillMaxWidth().height(row),verticalAlignment = Alignment.CenterVertically) {
            TextButton(routes,Modifier.weight(1f).testTag("aimPlan"),enabled = enabled,
                contentPadding = PaddingValues(0.dp)) {
                Text(status,color = Color.White,fontSize = 13.sp,lineHeight = 16.sp,
                    maxLines = 1,overflow = TextOverflow.Ellipsis)
            }
            if (!compact) RecordingStatus(record,Modifier.padding(start = 6.dp).widthIn(max = 126.dp),single = true)
        }
        Row(Modifier.fillMaxWidth().height(52.dp),verticalAlignment = Alignment.CenterVertically) {
            if (!session.ended) GroupChooser(session.request.group,compact = true,select = choose)
            if (compact) RecordingStatus(record,Modifier.weight(1f).padding(horizontal = 14.dp),single = true)
            else Spacer(Modifier.weight(1f))
            RecordButton(record)
        }
    }
}
