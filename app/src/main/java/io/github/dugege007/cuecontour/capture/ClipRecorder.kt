package io.github.dugege007.cuecontour.capture

import android.content.Context
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.compose.runtime.*
import androidx.core.content.ContextCompat
import io.github.dugege007.cuecontour.history.*
import kotlinx.coroutines.*

internal enum class RecordingPhase { IDLE, PREPARING, RECORDING, SAVING }

/** 只有扫描页能发起录制。进程级作用域负责在页面退出以后完成同一段的封装和校验。 */
internal object ClipRecorder {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private class Active(val round: ScanRound, val archive: ClipArchive) {
        var recording: Recording? = null
        var ticket: ClipTicket? = null
        var finishing = false
        var cancelled = false
    }
    private var current: Active? = null
    var phase by mutableStateOf(RecordingPhase.IDLE)
        private set
    var elapsedMs by mutableLongStateOf(0L)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var owner by mutableStateOf<ScanRound?>(null)
        private set
    var revision by mutableIntStateOf(0)
        private set

    fun start(
        context: Context, archive: ClipArchive, round: ScanRound, video: VideoCapture<Recorder>, rotation: Int,
    ) {
        if (current != null) return
        val app = context.applicationContext
        val op = Active(round, archive)
        current = op
        owner = round
        phase = RecordingPhase.PREPARING
        elapsedMs = 0
        message = null
        scope.launch {
            try {
                val ticket = withContext(Dispatchers.IO) { archive.prepare(op.round) }
                op.ticket = ticket
                if (op.cancelled) {
                    complete(op, true, "已取消录像")
                    return@launch
                }
                val output = FileOutputOptions.Builder(ticket.file).setFileSizeLimit(ticket.byteLimit).build()
                video.targetRotation = rotation
                // 有意不启用录音，也不请求麦克风权限。
                op.recording = video.output.prepareRecording(app, output)
                    .start(ContextCompat.getMainExecutor(app)) { event ->
                        if (current === op && !op.finishing) onEvent(op, event)
                    }
            } catch (_: NoClipSpace) {
                complete(op, true, "可用空间不足，请清理空间后再录制")
            } catch (_: Exception) {
                complete(op, true, "无法开始录像，请检查相机与存储空间")
            }
        }
        scope.launch {
            delay(12000)
            if (current === op && phase == RecordingPhase.PREPARING) stop(op.round)
        }
    }

    private fun onEvent(op: Active, event: VideoRecordEvent) {
        when (event) {
            is VideoRecordEvent.Start -> if (!op.cancelled) phase = RecordingPhase.RECORDING
            is VideoRecordEvent.Status -> {
                elapsedMs = maxOf(elapsedMs, event.recordingStats.recordedDurationNanos / 1_000_000)
            }
            is VideoRecordEvent.Finalize -> {
                val message = when (event.error) {
                    VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE,
                    VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED -> "可用空间不足，录像已停止"
                    VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA -> "录像过短，未保存"
                    else -> "录像未能保存，请重试"
                }
                complete(op, event.hasError(), message)
            }
        }
    }

    fun stop(round: ScanRound) {
        val op = current ?: return
        if (op.round != round || op.cancelled || op.finishing) return
        op.cancelled = true
        phase = RecordingPhase.SAVING
        try {
            op.recording?.stop()
        } catch (_: Exception) {
            complete(op, true, "录制中断，请在历史记录中检查")
        }
    }

    private fun complete(op: Active, interrupted: Boolean, failure: String) {
        if (op.finishing || current !== op) return
        op.finishing = true
        op.recording = null
        phase = RecordingPhase.SAVING
        scope.launch {
            val result = try {
                val id = op.ticket?.clip?.id
                val clip = id?.let { withContext(Dispatchers.IO) { op.archive.finish(it, interrupted) } }
                val info = clip?.spec
                when {
                    info == null -> failure
                    interrupted -> "录制中断，可播放部分已保存"
                    else -> "录像已保存 · ${info.displayWidth} × ${info.displayHeight}"
                }
            } catch (_: Exception) {
                "未能确认保存结果，请在历史记录中检查"
            }
            if (current === op) {
                current = null
                message = result
                phase = RecordingPhase.IDLE
                revision++
            }
        }
    }
}
