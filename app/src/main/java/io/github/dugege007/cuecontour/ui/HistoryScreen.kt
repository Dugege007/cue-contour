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
import io.github.dugege007.cuecontour.capture.*
import io.github.dugege007.cuecontour.core.*
import io.github.dugege007.cuecontour.history.*
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val LocalLibrary = staticCompositionLocalOf<TrainingLibrary?> { null }

@Composable
internal fun library(): TrainingLibrary {
    val context = LocalContext.current.applicationContext
    return LocalLibrary.current ?: remember(context) { TrainingLibrary(context) }
}

@Composable
internal fun SaveGameButton(session: TrainingSession, round: ScanRound?, copy: Boolean) {
    val store = library()
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf(false) }
    val key = remember(session) { session.encode(includeTransient = false).toString() }
    var savedKey by rememberSaveable { mutableStateOf<String?>(null) }
    val saved = savedKey == key
    TextButton(
        onClick = {
            if (!saving && !saved) {
                saving = true
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { store.save(session, round) }
                        savedKey = key
                    } catch (cancel: kotlinx.coroutines.CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        failure = true
                    } finally {
                        saving = false
                    }
                }
            }
        },
        contentPadding = PaddingValues(horizontal = 6.dp),
        enabled = !saving && !saved,
        colors = ButtonDefaults.textButtonColors(disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant),
        modifier = Modifier.testTag("saveGame"),
    ) {
        if (saved) {
            Icon(painterResource(R.drawable.ic_confirm), null, Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
        }
        Text(when {
            saving -> "写入中"
            saved -> "已保存"
            copy -> "另存"
            else -> "保存"
        })
    }
    if (failure) {
        AlertDialog(
            onDismissRequest = { failure = false },
            title = { Text("无法保存球局") },
            text = { Text("请检查设备可用空间后重试。当前球位仍可继续调整。") },
            confirmButton = { TextButton({ failure = false }) { Text("知道了") } },
        )
    }
}

internal fun Long.localTime(): String = Instant.ofEpochMilli(this).atZone(ZoneId.systemDefault())
    .format(DateTimeFormatter.ofPattern("yyyy.MM.dd   HH:mm", Locale.ROOT))

@Composable
internal fun HistoryScreen(back: () -> Unit) {
    val store = library()
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    var revision by remember { mutableIntStateOf(0) }
    var current by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<SavedGame?>(null) }
    var deleting by remember { mutableStateOf(false) }
    var index by remember { mutableStateOf<LibraryIndex?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val list = rememberLazyListState()
    LaunchedEffect(revision) {
        error = null
        try {
            index = withContext(Dispatchers.IO) { store.load() }
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (_: Exception) {
            error = "暂时无法读取本机历史"
        }
    }
    val data = index
    val game = data?.games?.find { it.id == current }
    if (game != null) {
        val close = {
            current = null
            revision++
            Unit
        }
        BackHandler { close() }
        key(game.id) {
            var session by rememberSaveable(stateSaver = TrainingSession.saver) { mutableStateOf(game.session) }
            val detail = session.draft.table.widthMm.toInt().toString() + " mm · " +
                (session.seed?.let { "合成 #$it" } ?: session.origin.label)
            TrainingBoard(
                session, { session = it }, close, null, "球局回看", detail, fromHistory = true,
                actions = {
                    TextButton({ pendingDelete = game }) { Text("删除") }
                },
            )
        }
    } else {
        Column(Modifier.fillMaxSize()) {
            ScreenHeader("历史记录", "仅保存在这台设备", back) {
                if (data != null) {
                    Text("${data.games.size} 局", Modifier.padding(end = 16.dp),
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
            }
            if (error != null) {
                Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(requireNotNull(error), Modifier.weight(1f), color = colors.error)
                    TextButton({ revision++ }) { Text("重试") }
                }
            }
            if (data == null) {
                if (error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            } else {
                LazyColumn(
                    state = list, modifier = Modifier.fillMaxWidth().weight(1f).testTag("history"),
                    contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 10.dp, bottom = 36.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (data.unreadable > 0) item {
                        Text("${data.unreadable} 条记录损坏或版本不兼容，已保留原文件。", color = colors.error)
                    }
                    if (data.games.isEmpty()) item {
                        HistoryEmpty()
                    }
                    items(data.games, key = { it.id }) { entry ->
                        GameCard(entry, { current = entry.id })
                    }
                }
            }
        }
    }
    pendingDelete?.let { entry ->
        AlertDialog(
            onDismissRequest = { if (!deleting) pendingDelete = null },
            title = { Text("删除这局记录？") },
            text = { Text("将移除 ${entry.created.localTime()} 的球局。其他球局和录像不受影响。") },
            confirmButton = {
                TextButton({
                    if (!deleting) {
                        deleting = true
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { store.removeGame(entry.id) }
                                current = null
                                revision++
                            } catch (cancel: kotlinx.coroutines.CancellationException) {
                                throw cancel
                            } catch (_: Exception) {
                                current = null
                                error = "无法删除这条球局"
                            } finally {
                                pendingDelete = null
                                deleting = false
                            }
                        }
                    }
                }, enabled = !deleting) { Text("确认删除", color = colors.error) }
            },
            dismissButton = { TextButton({ pendingDelete = null }, enabled = !deleting) { Text("取消") } },
        )
    }
}

@Composable
private fun HistoryEmpty() {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 52.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(painterResource(R.drawable.ic_history), null, Modifier.size(44.dp))
        Text("还没有训练记录", fontWeight = FontWeight.SemiBold, fontSize = 20.sp)
        Text("在随机练习或定格确认后点「保存」，下次就能从这里接着练。",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun GameCard(game: SavedGame, open: () -> Unit) {
    val s = game.session
    val t = s.draft.table
    val colors = MaterialTheme.colorScheme
    val title = s.seed?.let { "随机练习  ·  #$it" } ?: s.origin.label
    val group = if (s.group == BallGroup.SOLID) "全色" else "花色"
    Surface(
        onClick = open, shape = RoundedCornerShape(20.dp), color = colors.surfaceContainer,
        modifier = Modifier.fillMaxWidth().testTag("game-${game.id}"),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.width(62.dp).height(106.dp)) {
                val map = TableMap(t, size, false)
                val area = map.bounds()
                drawRoundRect(colors.outline, area.topLeft, area.size, androidx.compose.ui.geometry.CornerRadius(4.dp.toPx()))
                val bed = map.bounds(-30f)
                drawRect(if (colors.primary == Skin.Felt.colors.primary) Color(0xFF126148) else Color(0xFF354B55),
                    bed.topLeft, bed.size)
                for (ball in s.draft.balls) {
                    drawBall(ball.kind, map.at(ball.center), map.radius * 1.45f, ball.id, shadow = false)
                }
            }
            Column(Modifier.weight(1f).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(game.created.localTime(), fontSize = 12.sp, color = colors.onSurfaceVariant)
                Text(title, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                Text("${t.widthMm.toInt()} mm · ${s.draft.balls.size} 颗 · $group",
                    fontSize = 13.sp, color = colors.onSurfaceVariant)
                if (s.initialCandidates != null || s.editCount > 0) {
                    val count = s.initialCandidates?.let { "初检 $it 颗 · " }.orEmpty()
                    Text("${count}调整 ${s.editCount} 次", fontSize = 12.sp, color = colors.primary)
                }
            }
            Icon(painterResource(R.drawable.ic_analysis), null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
        }
    }
}
