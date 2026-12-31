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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.dugege007.cuecontour.R
import io.github.dugege007.cuecontour.core.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import java.util.Locale
import kotlin.math.roundToInt

internal val PocketId.label get() = when (this) {
    PocketId.TOP_LEFT -> "左上角袋"
    PocketId.TOP_RIGHT -> "右上角袋"
    PocketId.MIDDLE_LEFT -> "左中袋"
    PocketId.MIDDLE_RIGHT -> "右中袋"
    PocketId.BOTTOM_LEFT -> "左下角袋"
    PocketId.BOTTOM_RIGHT -> "右下角袋"
}

internal val CutDirection.label get() = when (this) {
    CutDirection.LEFT -> "左切"
    CutDirection.RIGHT -> "右切"
    CutDirection.STRAIGHT -> "直球"
}

internal fun degrees(value: Double) = String.format(Locale.ROOT, "%.1f°", value)
internal val ShotPlan.level get() = when {
    score > .70 -> "较易"
    score > .51 -> "适中"
    else -> "较难"
}

@Composable
internal fun GroupChooser(group: BallGroup, compact: Boolean = false, select: (BallGroup) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.background(colors.surfaceVariant, RoundedCornerShape(26.dp))
            .padding(horizontal = 3.dp, vertical = 2.dp).selectableGroup(),
    ) {
        for (option in BallGroup.entries) {
            val active = group == option
            Surface(
                color = if (active) colors.primary else Color.Transparent,
                contentColor = if (active) colors.onPrimary else colors.onSurfaceVariant,
                shape = RoundedCornerShape(23.dp),
            ) {
                Box(
                    Modifier.selectable(selected = active, role = Role.RadioButton, onClick = { select(option) })
                        .heightIn(min = 42.dp).padding(horizontal = if (compact) 7.dp else 16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(if (option == BallGroup.SOLID) "全色" else "花色", fontSize = if (compact) 13.sp else 14.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

@Composable
internal fun ShotControls(
    session: TrainingSession,
    update: (TrainingSession) -> Unit,
    display: ShotDisplay,
    cast: CastOptions? = null,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val textWidth = maxWidth / density.fontScale
        val narrow = textWidth < 242.dp
        // 切组会依次经历计算、无解或有解。保持控件区的最小高度，避免改变台面尺寸和缩放。
        val minHeight = if (session.seed == null) 0.dp else {
            // 三行读数及大字体中文的实际字面高度，窄屏的厚度另起一行。
            val stats = with(density) { (if (narrow) 85.sp else 64.sp).toDp() }
            val chips = if (display.options.experimental) 54.dp else 0.dp
            // 组别行、读数或下一条按钮、路线操作行，含间距和像素取整余量。
            48.dp + maxOf(48.dp, stats) + 48.dp + 20.dp + chips
        }
        Column(Modifier.heightIn(min = minHeight), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ShotDetails(session, update, display, textWidth < 290.dp, narrow, cast)
        }
    }
}

@Composable
private fun ShotDetails(
    session: TrainingSession,
    update: (TrainingSession) -> Unit,
    display: ShotDisplay,
    compact: Boolean,
    narrow: Boolean,
    cast: CastOptions?,
) {
    val colors = MaterialTheme.colorScheme
    val result = display.analysis
    val plan = display.plan
    val aim = display.aim
    var routes by remember { mutableStateOf(false) }
    var view by remember { mutableStateOf(false) }
    val real = session.seed == null
    val available = TableProfiles.forTable(session.draft.table) != null
    Row(
        Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
    ) {
        GroupChooser(session.group, compact) { update(session.choose(it)) }
        Spacer(Modifier.width(if (compact) 4.dp else 6.dp))
        val padding = PaddingValues(horizontal = if (compact) 0.dp else 8.dp)
        val font = if (narrow) 12.sp else 14.sp
        if (!real && available) TextButton(
            { view = true }, modifier = if (compact) Modifier.weight(.72f) else Modifier,
            contentPadding = padding,
        ) { Text("视图", fontSize = font) }
        TextButton(
            { update(session.withEdit(session.draft)) },
            modifier = if (compact) Modifier.weight(1.18f) else Modifier,
            contentPadding = padding,
        ) { Text("调整球位", fontSize = font) }
    }
    if (!available) {
        Text(
            if (real && session.draft.table.revision.startsWith("local-"))
                "定格球位已确认 · 使用手动参考，暂不推荐实拍球路"
            else "缺少原桌型轮廓，保留原尺寸与球位，暂停球路推荐。",
            color = colors.onSurfaceVariant,
        )
        return
    }
    if (real) {
        Text(
            "定格球位已确认 · 桌型未经实测，暂不推荐实拍球路",
            color = colors.onSurfaceVariant, fontSize = 13.sp,
        )
        return
    }
    if (result == null) {
        Text("正在计算直进路线", color = colors.onSurfaceVariant)
        return
    }
    if (plan == null || aim == null) {
        NoPlan(result) { update(session.copy(clearConfirmed = true, planIndex = 0)) }
    } else {
        val index = result.plans.indexOf(plan)
        val focused = requireNotNull(display.ball)
        Row(
            Modifier.fillMaxWidth().padding(vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (narrow) 4.dp else 10.dp),
        ) {
            Canvas(Modifier.size(if (narrow) 26.dp else 34.dp)) { drawBall(focused.kind, center, size.minDimension * .45f, focused.id) }
            Column(Modifier.weight(1f)) {
                val label = if (index == 0) "推荐" else "方案 ${index + 1}"
                val detail = if (display.shoulder != null) "擦肩试验" else plan.level
                Text(
                    if (narrow) "${plan.pocketId.label} · $detail" else "$label · ${plan.pocketId.label} · $detail",
                    fontSize = if (narrow) 12.sp else 13.sp,
                    color = colors.onSurfaceVariant, lineHeight = 19.sp,
                )
                val angle = "${aim.direction.label} ${degrees(aim.cutAngleDeg)}"
                val thickness = "厚度 ${(aim.thickness * 100).roundToInt()}%"
                Text(
                    if (narrow) "$angle\n$thickness" else "$angle   $thickness",
                    Modifier.testTag("shotStats"), fontSize = if (compact) 16.sp else 18.sp,
                    lineHeight = 21.sp, fontWeight = FontWeight.SemiBold,
                )
                display.travel?.let { path ->
                    Text(path.caption, Modifier.testTag("travelHint"),
                        color = if (path.scratch != null) colors.error else colors.onSurfaceVariant,
                        style = MaterialTheme.typography.labelSmall, lineHeight = 16.sp)
                }
            }
            if (result.plans.size > 1) {
                IconButton({ update(session.copy(planIndex = (index + 1) % result.plans.size)) }) {
                    Icon(painterResource(R.drawable.ic_chevron), "下一条路线")
                }
            }
        }
        if (display.options.experimental) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(display.shoulder == null, { display.preview(-1) }, label = { Text("直进") })
                display.bands.forEachIndexed { i, band ->
                    FilterChip(display.shoulder == band, { display.preview(i) }, label = {
                        Text(if (band.sample.side < 0) "左肩试验" else "右肩试验")
                    })
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(
                { routes = true }, Modifier.weight(1f).heightIn(min = 48.dp),
                contentPadding = PaddingValues(horizontal = 8.dp),
            ) { Text("路线 ${index + 1} / ${result.plans.size}") }
            Button(
                display.toggleAim, Modifier.weight(1f).heightIn(min = 48.dp),
                contentPadding = PaddingValues(horizontal = 8.dp),
            ) { Text(if (display.showAim) "收起瞄准" else "瞄准示意") }
        }
    }
    if (view) ViewDialog(display.options, cast) { view = false }
    if (routes) RouteDialog(result, plan, { routes = false }) { i ->
        update(session.copy(planIndex = i))
        routes = false
    }
}

@Composable
private fun NoPlan(result: ShotAnalysis, confirm: () -> Unit) {
    val message = when {
        result.canConfirmClear -> "本组已无目标球，确认清组后才能推荐黑八。"
        result.reports.any { it.status == BallStatus.CONTACT_ONLY } -> "能碰到本组球，当前没有可用的直进路线。"
        result.reports.any { it.status == BallStatus.TOUCHING } -> "母球已贴住目标，请核对球位。"
        result.reports.any { it.status == BallStatus.UNREACHABLE } -> "红色标记的球被挡住，母球无法直接先碰。"
        result.reports.any { it.status == BallStatus.UNCALIBRATED } -> "这张桌缺少已知几何，已关闭推荐。"
        else -> "当前没有本组球或黑八，请核对球位或换组。"
    }
    Text(message, style = MaterialTheme.typography.bodyMedium)
    if (result.canConfirmClear) {
        Button(confirm) { Text("确认已清组") }
    } else {
        val other = if (result.group == BallGroup.SOLID) BallKind.STRIPE else BallKind.SOLID
        if (result.layout.balls.any { it.kind == other }) {
            Text("可点桌上的${other.label}球换组查看。", color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun ViewDialog(options: ViewOptions, cast: CastOptions?, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text("球路视图") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                GuideChoices(options)
                if (cast != null) {
                    HorizontalDivider(Modifier.padding(vertical = 14.dp))
                    CastChoices(cast)
                }
                HorizontalDivider(Modifier.padding(vertical = 14.dp))
                Row(
                    Modifier.fillMaxWidth().clickable { options.experimental = !options.experimental },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("单次擦肩试验", Modifier.weight(1f))
                    Switch(options.experimental, { options.experimental = it })
                }
                Text(
                    "浅色区只演示一次反弹。袋肩和碰撞系数未经实测，直进中线保持不变。",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = { TextButton(close) { Text("完成") } },
    )
}

@Composable
private fun RouteDialog(result: ShotAnalysis, selected: ShotPlan?, close: () -> Unit, choose: (Int) -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text("直进路线") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "按切角、距离和容错排序。金色为当前方案，红圈斜线表示碰不到。方向以桌面竖放为准。",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(8.dp))
                RouteChoices(result, selected, choose)
            }
        },
        confirmButton = { TextButton(close) { Text("返回") } },
    )
}

@Composable
internal fun GuideChoices(options: ViewOptions) {
    Row(
        Modifier.fillMaxWidth().clickable { options.toggleContact() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("显示击球点", Modifier.weight(1f))
        Switch(options.contact, onCheckedChange = { options.toggleContact() })
    }
    Text("标出目标球的接触点、假想母球和引导线。", style = MaterialTheme.typography.bodySmall)
    HorizontalDivider(Modifier.padding(vertical = 14.dp))
    Text("母球引导线", fontWeight = FontWeight.Bold)
    Column(Modifier.selectableGroup()) {
        for (style in LineStyle.entries) {
            val active = style == options.style
            Row(
                Modifier.fillMaxWidth().selectable(active, role = Role.RadioButton) { options.choose(style) }
                    .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(style.label, Modifier.weight(1f))
                RadioButton(active, null, Modifier.padding(end = 10.dp))
            }
        }
    }
    if (options.contact) {
        Text("母球走位", fontWeight = FontWeight.Bold)
        FlowRow(Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((value, label) in listOf(CueMotion.STUN to "定杆", CueMotion.ROLL to "自然滚动", null to "不显示")) {
                FilterChip(options.travelMode == value, { options.chooseTravel(value) },
                    label = { Text(label) }, modifier = Modifier.testTag("travel-${value?.name ?: "off"}"))
            }
        }
        Text("绿线示意碰后方向，长度取来程一半。红线提示自落风险。定杆按碰撞时无前后旋计算，滚动只示意最终方向。均不预测停球点。",
            style = MaterialTheme.typography.bodySmall)
    }
}

internal val CueTravel.caption: String get() {
    if (end == TravelEnd.STOP) return "定杆 · 正碰停球"
    val label = if (motion == CueMotion.STUN) "定杆" else "滚动"
    val angle = degrees(requireNotNull(separationDeg)).replace(".0°", "°")
    val detail = when {
        beyond -> "延长防自落"
        scratch != null -> "自落风险"
        end == TravelEnd.BALL -> "遇球截断"
        end == TravelEnd.JAW -> "袋肩待判"
        legs.size > 1 -> "碰库"
        else -> return "$label · 分离角 $angle"
    }
    return "$label $angle · $detail"
}

@Composable
internal fun RouteChoices(result: ShotAnalysis, selected: ShotPlan?, choose: (Int) -> Unit) {
    result.plans.forEachIndexed { i, item ->
        val ball = result.layout.balls.single { it.id == item.targetBallId }
        Row(
            Modifier.fillMaxWidth().selectable(item == selected, role = Role.RadioButton) { choose(i) }
                .padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Canvas(Modifier.size(25.dp)) { drawBall(ball.kind, center, size.minDimension * .46f, ball.id) }
            Column(Modifier.weight(1f)) {
                Text("${item.pocketId.label} · ${item.level}", fontWeight = FontWeight.SemiBold)
                Text(
                    "${item.direction.label} ${degrees(item.cutAngleDeg)} · 厚度 ${(item.thickness * 100).roundToInt()}%",
                    fontSize = 12.sp,
                )
            }
            RadioButton(item == selected, null)
        }
    }
}
