package io.github.dugege007.cuecontour.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.dugege007.cuecontour.capture.AimingSession
import io.github.dugege007.cuecontour.core.*

internal val HudMode.label get() = when (this) {
    HudMode.TARGET -> "目标球"
    HudMode.ROUTE -> "球路"
    HudMode.CONTACT -> "击球点"
    HudMode.AIM -> "瞄准"
}

@Composable
internal fun AimViewChoices(session: AimingSession, options: ViewOptions, close: () -> Unit) {
    Text("视图", style = MaterialTheme.typography.titleMedium)
    Column(Modifier.selectableGroup()) {
        for (mode in HudMode.entries) {
            val active = mode == session.mode
            val enabled = !session.ended && (mode == HudMode.TARGET || session.currentPlan != null)
            Row(
                Modifier.fillMaxWidth().selectable(active,enabled,Role.RadioButton) {
                    session.show(mode)
                    close()
                }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(mode.label,Modifier.weight(1f),color = MaterialTheme.colorScheme.onSurface.copy(
                    alpha = if (enabled) 1f else .45f))
                RadioButton(active,null,Modifier.padding(end = 10.dp),enabled = enabled)
            }
        }
    }
    HorizontalDivider(Modifier.padding(vertical = 8.dp))
    Row(Modifier.fillMaxWidth().clickable { options.toggleAutomaticAim() },
        verticalAlignment = Alignment.CenterVertically) {
        Text("自动瞄准示意", Modifier.weight(1f))
        Switch(options.automaticAim, { options.toggleAutomaticAim() })
    }
    Text("在瞄准视图中，站到母球后方左右 15° 内查看厚度。", style = MaterialTheme.typography.bodySmall)
    HorizontalDivider(Modifier.padding(vertical = 8.dp))
    GuideChoices(options)
}

@Composable
internal fun AimRouteChoices(session: AimingSession, close: () -> Unit) {
    val result = session.analysis ?: return
    Text("当前方案",style = MaterialTheme.typography.titleMedium)
    val blocked = result.reports.count { it.status == BallStatus.UNREACHABLE }
    val noPlan = result.reports.count { it.status == BallStatus.CONTACT_ONLY }
    val notice = when {
        result.canConfirmClear -> "请先核对有无漏掉的本组球，确认后可查看黑八。"
        result.reports.any { it.status == BallStatus.TOUCHING } -> "有球紧贴母球，请重扫核对。"
        blocked + noPlan > 0 -> listOfNotNull(
            if (blocked > 0) "红色断环的 $blocked 颗球被挡住，无法直接先碰。" else null,
            if (noPlan > 0) "另有 $noPlan 颗球可以碰到，暂无直进路线。" else null,
        ).joinToString("")
        result.plans.isEmpty() -> "本组没有可用路线，请核对球位或切换球组。"
        else -> "按切角、距离和容错排序。袋口方位以球桌竖放为准。"
    }
    Text(notice,style = MaterialTheme.typography.bodySmall)
    if (result.canConfirmClear) {
        Button({ if (session.analysis === result) session.clearGroup(); close() }) { Text("确认已清组") }
    } else {
        Column(Modifier.selectableGroup()) {
            RouteChoices(result,session.currentPlan) {
                session.route(result,it)
                close()
            }
        }
    }
}

/** 扩展触控区有多个候选时，依照它们在当前画面中的相对位置放大，不改动选择。 */
@Composable
internal fun AimPickChoices(
    session: AimingSession, pending: BallPick.Confirm, visible: RegisteredBalls, time: Long, close: () -> Unit,
) {
    val query = session.request
    val radius = session.layout.table.ballDiameterMm/2
    val centers = pending.candidates.mapNotNull { ball ->
        if (!visible.visible(ball,time)) null
        else visible.frame.project(ball.center.atHeight(radius),time)?.let { ball to it }
    }
    Text("选择要分析的球组",style = MaterialTheme.typography.titleMedium)
    if (centers.size != pending.candidates.size) {
        Text("球位被遮挡，请收起后重新点选。")
        return
    }
    val midX = (centers.minOf { it.second.xPx }+centers.maxOf { it.second.xPx })/2
    val midY = (centers.minOf { it.second.yPx }+centers.maxOf { it.second.yPx })/2
    val extent = centers.maxOf { maxOf(kotlin.math.abs(it.second.xPx-midX),kotlin.math.abs(it.second.yPx-midY)) }
    Canvas(Modifier.fillMaxWidth().height(116.dp).testTag("aimMagnifier")) {
        if (!session.accepts(visible,session.nowNs())) return@Canvas
        val scale = size.minDimension*.30f / extent.coerceAtLeast(1.0)
        for ((ball,point) in centers) {
            val p = Offset(((point.xPx-midX)*scale).toFloat(),((point.yPx-midY)*scale).toFloat())
            drawBall(ball.kind,center+p,17.dp.toPx(),ball.id)
        }
    }
    for ((ball,_) in centers.distinctBy { it.first.kind }) {
        if (ball.kind.playingGroup() == null) continue
        OutlinedButton({
            session.confirm(query,pending,ball)
            close()
        },Modifier.fillMaxWidth()) {
            Text("选${ball.kind.label}球",fontWeight = FontWeight.Medium)
        }
    }
}
