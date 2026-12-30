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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.dugege007.cuecontour.R
import io.github.dugege007.cuecontour.core.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import kotlin.math.roundToInt
import kotlin.random.Random
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType

@Composable
internal fun PracticeScreen(profile: TableProfiles, back: () -> Unit) {
    var session by rememberSaveable(stateSaver = TrainingSession.saver) {
        mutableStateOf(TrainingSession.random(Random.nextInt(100000, 1000000), profile.table).getOrThrow())
    }
    var problem by rememberSaveable { mutableStateOf<String?>(null) }
    var chooseSeed by rememberSaveable { mutableStateOf<Int?>(null) }
    fun load(seed: Int, count: Int) {
        TrainingSession.random(seed, session.draft.table, count).fold(
            onSuccess = { session = it; problem = null; chooseSeed = null },
            onFailure = { problem = it.message; chooseSeed = null },
        )
    }
    TrainingBoard(
        session, { session = it; problem = null }, back, problem,
        title = stringResource(R.string.practice),
        detail = "合成 · ${session.draft.table.widthMm.toInt()} mm · #${session.seed}  ⌄",
        onDetail = { chooseSeed = session.seed },
        actions = {
            TextButton(onClick = {
                val seed = (requireNotNull(session.seed) + Random.nextInt(1, 1000000)) % 1000000
                if (session.draft.previous.isNotEmpty()) chooseSeed = seed else load(seed, session.ballsPerGroup)
            }) { Text("换一局") }
        },
    )
    chooseSeed?.let { seed ->
        var count by rememberSaveable(seed) { mutableIntStateOf(session.ballsPerGroup) }
        var value by rememberSaveable(seed) { mutableStateOf(seed.toString()) }
        AlertDialog(
            onDismissRequest = { chooseSeed = null },
            title = { Text("练习局号") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("同一桌型、局号和球数可复现初始球位。重新生成会替换本局的调整。")
                    OutlinedTextField(
                        value, { if (it.length <= 6 && it.all { c -> c in '0'..'9' }) value = it },
                        Modifier.testTag("seed"),
                        label = { Text("局号，最多六位") },
                        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                    Text("每组 ${count} 颗，含母球和黑八共 ${count * 2 + 2} 颗")
                    Slider(
                        value = count.toFloat(), onValueChange = { count = it.roundToInt() },
                        valueRange = 1f..7f, steps = 5,
                    )
                }
            },
            confirmButton = {
                TextButton({ load(value.toInt(), count) }, enabled = value.isNotEmpty()) { Text("生成球局") }
            },
            dismissButton = { TextButton({ chooseSeed = null }) { Text("取消") } },
        )
    }
}

@Composable
internal fun ScreenHeader(
    title: String,
    detail: String,
    back: () -> Unit,
    onDetail: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = back) {
            Icon(painterResource(R.drawable.ic_chevron), stringResource(R.string.back_home), Modifier.rotate(180f))
        }
        Column(Modifier.weight(1f).padding(start = 4.dp)) {
            Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            if (detail.isNotEmpty()) Text(
                detail, Modifier.testTag("detail").then(
                    if (onDetail != null) Modifier.clickable(onClickLabel = "选择练习局号", onClick = onDetail)
                    else Modifier,
                ), color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp, lineHeight = 17.sp,
            )
        }
        actions()
    }
}

@Composable
internal fun TrainingBoard(
    session: TrainingSession,
    onChange: (TrainingSession) -> Unit,
    back: () -> Unit,
    problem: String?,
    title: String,
    detail: String,
    onDetail: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val draft = session.draft
    val editing = !session.confirmed
    val display = rememberShotDisplay(session)
    var selected by rememberSaveable(session.seed, editing) { mutableStateOf<String?>(null) }
    var adding by rememberSaveable(session.seed, editing) { mutableStateOf(false) }
    fun change(next: LayoutDraft) {
        onChange(session.withEdit(next))
        adding = false
    }
    val ball = draft.balls.find { it.id == selected }

    @Composable
    fun board(modifier: Modifier) {
        TableCanvas(
            draft, selected, editing,
            onTap = { hit, point ->
                if (editing) {
                    when {
                        adding && draft.balls.size < 16 -> {
                            val next = draft.add(point, BallKind.UNKNOWN)
                            selected = next.balls.last().id
                            change(next)
                        }
                        hit != null -> selected = hit.id
                        ball != null -> change(draft.edit(ball.id, center = point))
                    }
                } else {
                    val next = session.tap(hit?.kind)
                    if (next !== session) onChange(next)
                }
            },
            onMove = { id, point ->
                selected = id
                change(draft.edit(id, point))
            },
            modifier.padding(6.dp),
            under = { map -> if (!editing) drawRoutes(display, map) },
            over = { map -> if (!editing) drawHints(display, map) },
        )
    }

    @Composable
    fun controls(modifier: Modifier) {
        Column(
            modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (problem != null) Text(problem, color = MaterialTheme.colorScheme.error)
            if (editing) {
                EditControls(
                    draft, ball, adding,
                    add = { adding = !adding; selected = null },
                    select = { selected = it; adding = false },
                    update = { change(it) },
                    confirm = { onChange(session.copy(confirmed = true)) },
                )
            } else {
                ShotControls(session, onChange, display)
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader(title, detail, back, onDetail, actions)
        BoxWithConstraints(Modifier.weight(1f)) {
            if (maxWidth > maxHeight * 1.15f && maxWidth >= 500.dp) {
                val panelWidth = (maxWidth * .39f).coerceIn(258.dp, 370.dp)
                Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                    board(Modifier.weight(1f).fillMaxHeight())
                    controls(Modifier.width(panelWidth))
                }
            } else {
                val cap = maxHeight * .46f
                Column(Modifier.fillMaxSize()) {
                    board(Modifier.weight(1f).fillMaxWidth())
                    controls(Modifier.fillMaxWidth().heightIn(max = cap))
                }
            }
        }
    }
}

internal val BallKind.label get() = when (this) {
    BallKind.CUE -> "母球"
    BallKind.EIGHT -> "黑八"
    BallKind.SOLID -> "全色"
    BallKind.STRIPE -> "花色"
    BallKind.UNKNOWN -> "待确认"
}

@Composable
private fun EditControls(
    draft: LayoutDraft,
    selected: Ball?,
    adding: Boolean,
    add: () -> Unit,
    select: (String?) -> Unit,
    update: (LayoutDraft) -> Unit,
    confirm: () -> Unit,
) {
    val issue = draft.issue
    val colors = MaterialTheme.colorScheme
    val hint = when {
        adding -> "点台面放球，再选类别"
        selected == null -> "双指缩放，点选或拖动球调整"
        else -> "${selected.kind.label}  ·  ${selected.center.xMm.roundToInt()}, ${selected.center.yMm.roundToInt()} mm"
    }
    Text(
        if (adding) hint else issue?.message ?: hint,
        color = if (issue == null || adding) colors.onSurfaceVariant else colors.error,
        fontSize = 13.sp, lineHeight = 18.sp,
    )
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        TextButton(onClick = add, enabled = draft.balls.size < 16) { Text(if (adding) "取消补球" else "补球") }
        TextButton(onClick = {
            val index = draft.balls.indexOf(selected)
            select(draft.balls[(index + 1) % draft.balls.size].id)
        }, enabled = draft.balls.isNotEmpty()) { Text("下一颗") }
        TextButton(onClick = { selected?.let { update(draft.remove(it.id)); select(null) } }, enabled = selected != null) {
            Text("移除")
        }
        TextButton(onClick = { update(draft.undo()); select(null) }, enabled = draft.previous.isNotEmpty()) {
            Text("撤销")
        }
    }
    run {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (k in listOf(BallKind.CUE, BallKind.EIGHT, BallKind.SOLID, BallKind.STRIPE)) {
                FilterChip(
                    enabled = selected != null && !adding,
                    selected = selected?.kind == k,
                    onClick = { selected?.let { update(draft.edit(it.id, kind = k)) } },
                    label = { Text(k.label) },
                )
            }
        }
    }
    Button(
        onClick = confirm,
        enabled = issue == null && !adding,
        modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
    ) { Text("确认球位") }
}
