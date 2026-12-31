package io.github.dugege007.cuecontour.ui

import android.animation.ValueAnimator
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.dugege007.cuecontour.core.*
import kotlinx.coroutines.delay

/** 只活在一次随机练习中。不落盘，不接入相机、录像、历史或分析。 */
internal class CastOptions {
    var mode by mutableStateOf(CastMode.OFF)
    var chat by mutableStateOf(true)
}

@Composable
internal fun CastChoices(options: CastOptions) {
    val colors = MaterialTheme.colorScheme
    Text("球生欲", style = MaterialTheme.typography.titleSmall)
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (item in CastMode.entries) {
            val selected = options.mode == item
            Surface(
                Modifier.weight(1f), shape = RoundedCornerShape(20.dp),
                color = if (selected) colors.primary else colors.surfaceContainer,
                contentColor = if (selected) colors.onPrimary else colors.onSurface,
            ) {
                Box(
                    Modifier.selectable(selected, role = Role.RadioButton) { options.mode = item }
                        .heightIn(min = 44.dp), contentAlignment = Alignment.Center,
                ) {
                    Text(item.label)
                }
            }
        }
    }
    if (options.mode != CastMode.OFF) {
        Row(
            Modifier.fillMaxWidth().toggleable(options.chat, role = Role.Switch) { options.chat = it },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("对话气泡", Modifier.weight(1f))
            Switch(options.chat, null)
        }
        Text(
            "双指放大看表情，瞄准时自动收起。", style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
        var open by remember { mutableStateOf(false) }
        TextButton({ open = !open }) { Text(if (open) "收起图鉴" else "16 球角色图鉴") }
        if (open) CastPortraits()
    }
    HorizontalDivider(Modifier.padding(vertical = 10.dp))
}

/** 合成图鉴只演示造型，不把索引标在台面球上。 */
@Composable
private fun CastPortraits() {
    Canvas(Modifier.fillMaxWidth().aspectRatio(1f)) {
        val cell = size.minDimension * .25f
        val radius = cell * .253f
        for (role in 0..15) {
            val p = Offset(cell * (role % 4 + .5f), cell * (role / 4 + .5f))
            val kind = when (role) {
                0 -> BallKind.CUE
                8 -> BallKind.EIGHT
                in 1..7 -> BallKind.SOLID
                else -> BallKind.STRIPE
            }
            drawBall(kind, p, radius, role.toString())
            drawCastFace(role, p, radius, 0, Offset(-1f, 0f), Offset(1f, -.6f),
                CastMode.PARTY, lead = false, relieved = false, handover = false, roomy = true, still = true)
        }
    }
}

/** 时间只在绘制阶段读取。分析、布局和触摸不随表情重组。 */
@Composable
internal fun rememberPracticeCast(
    draft: LayoutDraft, seed: Int, options: CastOptions, display: ShotDisplay,
): PracticeCast? {
    val script = remember(draft, seed) { CastScript(draft.balls, draft.table) }
    if (options.mode == CastMode.OFF) {
        SideEffect { script.interrupt() }
        return null
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var resumed by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    DisposableEffect(lifecycle, script) {
        val observer = LifecycleEventObserver { _, event ->
            resumed = event == Lifecycle.Event.ON_RESUME || lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            if (!resumed) script.interrupt()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val active = resumed && LocalWindowInfo.current.isWindowFocused && !(display.showAim && display.aim != null)
    if (!active) {
        SideEffect { script.interrupt() }
        return null
    }
    val clock = remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    val reduced = !ValueAnimator.areAnimatorsEnabled()
    LaunchedEffect(clock, reduced) {
        while (true) {
            delay(if (reduced) 100L else 40L)
            clock.longValue = SystemClock.elapsedRealtime()
        }
    }
    val paint = remember { CastBubble() }
    return PracticeCast(script, draft.balls, options, clock, reduced, paint)
}

internal class PracticeCast(
    private val script: CastScript, private val balls: List<Ball>, private val options: CastOptions,
    private val clock: LongState, private val still: Boolean, private val bubble: CastBubble,
) {
    private fun Offset.unit(): Offset = if (getDistance() < .01f) Offset.Zero else this / getDistance()

    fun draw(scope: DrawScope, map: TableMap, display: ShotDisplay) = with(scope) {
        val now = clock.longValue
        val result = display.analysis
        val plan = display.plan
        val target = plan?.targetBallId
        script.select(result?.requestId, result?.plans?.indexOf(plan) ?: -1, target, now)
        if (result == null || options.mode == CastMode.OFF || (display.showAim && display.aim != null)) return@with
        val radius = map.radius
        if (radius < 2.7f * density) {
            script.interrupt()
            return@with
        }
        val points = balls.associate { it.id to map.at(it.center) }
        val cue = points[balls.single { it.kind == BallKind.CUE }.id] ?: return@with
        val focus = points[target]
        val clip = Rect(Offset.Zero, size).deflate(radius)
        val visible = points.filterValues { clip.contains(it) }.keys
        val age = script.age(now)
        val pocket = plan?.let { map.at(it.dropPoint) }
        for ((id, role) in script.roles) {
            if (id !in visible) continue
            val p = points.getValue(id)
            val lead = id == target
            val roomy = points.none { (other, pos) -> other != id && (p - pos).getDistance() < radius * 3.75f }
            val gaze = if (lead || role == 10) cue else focus ?: cue
            drawCastFace(
                role, p, radius, age, (gaze - p).unit(), ((pocket ?: p) - p).unit(), options.mode,
                lead, script.previous == id, script.previous != null, roomy, still,
            )
        }
        script.advance(now, options.mode, options.chat && radius >= 3.5f * density, visible) {
            bubble.show(scope, it, map, display, points)
        }
    }
}
