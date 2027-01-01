package io.github.dugege007.cuecontour.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import io.github.dugege007.cuecontour.history.ClipOptions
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
import androidx.camera.view.PreviewView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.dugege007.cuecontour.history.ClipArchive
import java.util.Locale
import kotlinx.coroutines.delay

internal class RecordControls(
    val active: Boolean,
    val preparing: Boolean,
    val saving: Boolean,
    val enabled: Boolean,
    val message: String,
    val clipResult: String?,
    val toggle: () -> Unit,
)

internal fun timeLabel(milliseconds: Long): String {
    val seconds = milliseconds / 1000
    return String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60)
}

@Composable
internal fun rememberRecordControls(
    round: ScanRound, feed: CameraFeed?, preview: PreviewView?, live: Boolean, permission: Boolean,
    armed: Boolean, table: TableSpec, options: ClipOptions, arm: (Boolean) -> Unit,
): RecordControls {
    val ctx = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val store = library()
    val archive = remember(store) { ClipArchive(store) }
    val pref = remember(ctx) { RecordingPreferences(ctx) }
    val phase = ClipRecorder.phase
    val mine = ClipRecorder.owner == round
    val active = mine && phase != RecordingPhase.IDLE
    val busy = phase != RecordingPhase.IDLE
    val ready = feed?.ready == true && feed.problem == null
    val video = feed?.video
    val previous = ClipRecorder.message
    val gate = remember { RecordPermissionGate() }
    var selected by remember(round,options) { mutableStateOf(options) }
    var request by remember { mutableStateOf<Long?>(null) }
    var returned by remember { mutableStateOf(false) }
    var resumed by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    var denied by remember(round) { mutableStateOf(false) }
    var feedback by remember(round) { mutableStateOf<String?>(null) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        pref.permission(granted)
        request?.let { id ->
            gate.result(id,granted)
            returned = true
        }
    }
    fun armOnce(next: ClipOptions) {
        if (!permission || busy || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        selected = next
        arm(true)
    }
    fun begin() {
        if (request != null || !resumed) return
        when {
            !options.audio -> armOnce(options)
            ctx.canRecordSound() -> {
                pref.permission(true)
                armOnce(options)
            }
            pref.denied() -> denied = true
            else -> {
                request = gate.begin(round)
                ask.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }
    DisposableEffect(round, lifecycle) {
        val listener = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumed = true
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                resumed = false
                arm(false)
                ClipRecorder.stop(round)
            }
            if (event == Lifecycle.Event.ON_STOP) {
                gate.clear()
                request = null
                returned = false
                denied = false
            }
        }
        lifecycle.addObserver(listener)
        onDispose {
            gate.clear()
            request = null
            returned = false
            lifecycle.removeObserver(listener)
            ClipRecorder.stop(round)
        }
    }
    LaunchedEffect(returned,resumed,round) {
        if (returned && resumed) {
            val accepted = gate.consume(round,true,ctx.canRecordSound())
            request = null
            returned = false
            if (accepted == true) armOnce(options)
            if (accepted == false) denied = true
        }
    }
    if (denied) {
        AlertDialog(onDismissRequest={ denied = false },
            title={ Text("麦克风未授权") },
            text={ Text("可保留当前设置，只将这一段录成无声。也可在设置里重新授权。") },
            confirmButton={ TextButton({ denied = false; armOnce(options.silent()) }) { Text("本段无声") } },
            dismissButton={ TextButton({ denied = false }) { Text("取消") } })
    }
    LaunchedEffect(armed,ready,permission,feed?.problem,video,resumed) {
        if (!permission || feed?.problem != null) ClipRecorder.stop(round)
        if (armed && resumed) {
            when {
                !permission || feed?.problem != null -> feedback = "相机不可用，请重扫后再试"
                ready && !selected.ar && video == null -> feedback = "当前相机不支持原画录像"
                selected.audio && !ctx.canRecordSound() -> denied = true
                ready && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) -> {
                    ClipRecorder.start(ctx,archive,round,requireNotNull(feed),preview?.display?.rotation ?: 0,
                        table,selected)
                }
                else -> {
                    delay(12000)
                    feedback = "相机未就绪，请重试"
                }
            }
            arm(false)
        }
    }
    LaunchedEffect(ClipRecorder.revision) {
        if (mine && previous != null && !busy) feedback = previous
    }
    LaunchedEffect(feedback) {
        if (feedback != null) {
            delay(6000)
            feedback = null
        }
    }
    val preparing = armed || (mine && phase == RecordingPhase.PREPARING)
    val saving = busy && (!mine || phase == RecordingPhase.SAVING)
    val mode = if (options.full) "全数据" else if (options.ar) "原画 + AR" else "原画"
    val sound = when {
        !options.audio -> "无声"
        !ctx.canRecordSound() -> "收音待授权"
        options.stereo -> "优先双声道"
        else -> "收音"
    }
    val detail = when {
        saving -> "正在检查录像"
        preparing -> "正在准备相机"
        active -> ClipRecorder.mode
        feedback != null -> feedback.orEmpty()
        !permission -> "未获相机权限"
        ready && video == null && !options.ar -> "当前设备仅支持扫描"
        !live -> "$mode · $sound · 当前无实景标记"
        else -> "$mode · $sound"
    }
    return RecordControls(
        active,preparing,saving,
        enabled = !saving && request == null && (active || armed ||
            permission && (!live || ready && (video != null || options.ar))),
        message = detail,
        clipResult = previous.takeIf { mine && !busy && !armed },
    ) {
        feedback = null
        when {
            armed -> arm(false)
            active -> ClipRecorder.stop(round)
            else -> begin()
        }
    }
}

@Composable
internal fun RecordButton(controls: RecordControls) {
    val recording = controls.active && !controls.preparing && !controls.saving
    val ink = if (controls.enabled) Color(0xFFFF6767) else Color(0xFF77777D)
    TextButton(
        controls.toggle,
        modifier = Modifier.testTag("record").heightIn(min = 48.dp),
        enabled = controls.enabled,
        contentPadding = PaddingValues(horizontal = 9.dp),
        colors = ButtonDefaults.textButtonColors(
            containerColor = if (recording) Color(0xFF551F26) else Color(0xBB212228),
            contentColor = Color.White,
            disabledContentColor = Color(0xFFBDBDC2),
            disabledContainerColor = Color(0xAA232428),
        ),
    ) {
        Box(Modifier.size(12.dp).background(ink, RoundedCornerShape(if (recording) 3.dp else 7.dp)))
        Spacer(Modifier.width(7.dp))
        Text(when {
            controls.saving -> "保存中"
            controls.preparing -> "取消"
            recording -> "停止"
            else -> "录像"
        }, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun RecordingStatus(controls: RecordControls, modifier: Modifier = Modifier, single: Boolean = false) {
    val running = controls.active && !controls.saving && !controls.preparing
    val clock = if (running) timeLabel(ClipRecorder.elapsedMs) + "   " else ""
    val message = controls.message
    Text(clock + message, modifier.testTag("recordStatus"), fontSize = 12.sp, lineHeight = 16.sp,
        maxLines = if (single) 1 else Int.MAX_VALUE, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        color = if (running) Color(0xFFFFBABC) else Color(0xFFE3E3E9))
}
