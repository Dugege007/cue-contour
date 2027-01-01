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
import android.media.MediaPlayer
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.dugege007.cuecontour.history.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ClipPlayer(
    clip: Clip, archive: ClipArchive, close: () -> Unit, removed: () -> Unit,
) {
    val spec = clip.spec
    val duration = spec?.durationMs?.toInt() ?: 1
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var full by rememberSaveable { mutableStateOf(false) }
    var chrome by remember { mutableStateOf(true) }
    var confirm by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var deleteError by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(spec == null) }
    var position by rememberSaveable { mutableIntStateOf(0) }
    var dragging by remember { mutableStateOf<Float?>(null) }
    var playing by remember { mutableStateOf(false) }
    var ready by remember { mutableStateOf(false) }
    var pendingPlay by rememberSaveable { mutableStateOf(true) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    val view = remember(context, clip.id) { VideoView(context) }
    fun pause() {
        pendingPlay = false
        if (ready) {
            if (view.isPlaying) position = view.currentPosition.coerceIn(0, duration)
            view.pause()
        }
        playing = false
    }
    fun seek(ms: Int) {
        position = ms.coerceIn(0, duration)
        player?.seekTo(position.toLong(), MediaPlayer.SEEK_CLOSEST)
    }
    fun start() {
        if (position >= duration) seek(0)
        view.start()
        playing = true
    }
    BackHandler {
        if (full) { full = false; chrome = true } else close()
    }
    DisposableEffect(view, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) pause()
        }
        lifecycle.addObserver(observer)
        if (spec != null) {
            view.setOnPreparedListener { media ->
                player = media
                ready = true
                if (position > 0) seek(position)
                if (pendingPlay && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) start()
                else if (position == 0) seek(0)
                pendingPlay = false
            }
            view.setOnCompletionListener {
                playing = false
                position = duration
                chrome = true
            }
            view.setOnErrorListener { _, _, _ ->
                ready = false
                playing = false
                failed = true
                full = false
                true
            }
            view.setVideoPath(archive.video(clip.id).path)
        }
        onDispose {
            lifecycle.removeObserver(observer)
            view.setOnCompletionListener(null)
            view.setOnErrorListener(null)
            view.setOnPreparedListener(null)
            view.stopPlayback()
        }
    }
    LaunchedEffect(playing, ready) {
        while (playing && ready) {
            if (dragging == null && view.isPlaying) position = view.currentPosition.coerceIn(0, duration)
            delay(180)
        }
    }
    LaunchedEffect(full, chrome, playing, dragging) {
        if (full && chrome && playing && dragging == null) {
            delay(3000)
            chrome = false
        }
    }
    @Composable
    fun controls(modifier: Modifier) {
        Column(modifier.background(Color.Black.copy(.74f)).padding(horizontal = 14.dp)) {
            Slider(
                value = dragging ?: position.toFloat(),
                onValueChange = { dragging = it },
                onValueChangeFinished = {
                    dragging?.let { seek(it.toInt()) }
                    dragging = null
                },
                valueRange = 0f..duration.toFloat(), modifier = Modifier.testTag("timeline"), enabled = ready,
            )
            Row(
                Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                TextButton({ if (playing) pause() else start() }, enabled = ready) {
                    Text(when {
                        playing -> "暂停"
                        position >= duration -> "重播"
                        else -> "播放"
                    })
                }
                Text(
                    timeLabel(dragging?.toLong() ?: position.toLong()) + " / " + timeLabel(duration.toLong()),
                    Modifier.testTag("playTime"), color = Color.White, fontSize = 13.sp,
                )
                TextButton({ full = !full; chrome = true }) { Text(if (full) "退出全屏" else "全屏") }
            }
        }
    }

    Column(Modifier.fillMaxSize().background(Color.Black)) {
        if (!full) {
            ScreenHeader("历史录像", clip.created.localTime(), close, backLabel = "返回历史") {
                TextButton({ pause(); confirm = true }) { Text("删除录像") }
            }
        }
        BoxWithConstraints(
            Modifier.weight(1f).fillMaxWidth().testTag("videoFrame"), contentAlignment = Alignment.Center,
        ) {
            if (failed || spec == null) {
                Text("这段录像缺失或暂时无法播放。其他记录不受影响。", Modifier.padding(24.dp))
            } else {
                val aspect = spec.displayWidth.toFloat() / spec.displayHeight
                val width = minOf(maxWidth, maxHeight * aspect)
                AndroidView(factory = { view }, modifier = Modifier.size(width, width / aspect))
                if (!ready) CircularProgressIndicator()
                if (full) {
                    Box(Modifier.matchParentSize().clickable { chrome = !chrome })
                    if (chrome) controls(Modifier.fillMaxWidth().align(Alignment.BottomCenter))
                }
            }
        }
        if (!full && !failed && spec != null) {
            val fps = spec.declaredFps?.let { " · 标称 $it fps" }.orEmpty()
            Text(
                "${clip.recordingLabel} · ${spec.displayWidth} × ${spec.displayHeight}$fps",
                Modifier.align(Alignment.CenterHorizontally).padding(top = 6.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp,
            )
            controls(Modifier.fillMaxWidth())
        }
        if (deleteError) Text("删除失败，请稍后重试", Modifier.padding(12.dp), color = MaterialTheme.colorScheme.error)
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { if (!deleting) confirm = false },
            title = { Text("删除这段录像？") },
            text = { Text("只移除这段本机视频和对应的回放、采集资料。已保存的球局和其他录像都会保留。") },
            confirmButton = {
                TextButton({
                    if (!deleting) {
                        deleting = true
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { archive.remove(clip.id) }
                                removed()
                            } catch (cancel: kotlinx.coroutines.CancellationException) {
                                throw cancel
                            } catch (_: Exception) {
                                deleteError = true
                            } finally {
                                confirm = false
                                deleting = false
                            }
                        }
                    }
                }, enabled = !deleting) { Text("确认删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton({ confirm = false }, enabled = !deleting) { Text("取消") } },
        )
    }
}
