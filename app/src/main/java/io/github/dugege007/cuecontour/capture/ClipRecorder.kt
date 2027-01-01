package io.github.dugege007.cuecontour.capture

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import io.github.dugege007.cuecontour.core.TableSpec
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Recording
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
        var controlled: ScanRecording? = null
        var quiet = false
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

    var mode by mutableStateOf("")
        private set

    fun start(
        context: Context, archive: ClipArchive, round: ScanRound, feed: CameraFeed, rotation: Int,
        table: TableSpec, options: ClipOptions,
    ) {
        if (current != null) return
        val app = context.applicationContext
        val op = Active(round, archive)
        current = op
        owner = round
        phase = RecordingPhase.PREPARING
        elapsedMs = 0
        message = null
        mode = ""
        val video = feed.video
        val calibration = if (options.full) {
            val trials = ScanTrials(app)
            feed.calibration().put("numbers",trials.numbers().manifest())
                .put("localFollow",trials.enabled(ScanTrial.LOCAL))
                .put("refineGroup",trials.enabled(ScanTrial.LOCAL) && trials.enabled(ScanTrial.DISTANCES))
        } else org.json.JSONObject()
        val preexisting = feed.tracking.preview?.showing == true
        scope.launch {
            try {
                val ticket = withContext(Dispatchers.IO) { archive.prepare(op.round,options) }
                op.ticket = ticket
                if (op.cancelled) {
                    complete(op, true, "已取消录像")
                    return@launch
                }
                if (options.ar) {
                    val journal = withContext(Dispatchers.IO) {
                        @Suppress("DEPRECATION")
                        val version = app.packageManager.getPackageInfo(app.packageName,0).versionName.orEmpty()
                        CaptureJournal(archive.data(ticket.clip.id),ticket.clip,calibration,table,version,preexisting)
                    }
                    val session = ScanRecording(app,ticket,journal)
                    op.controlled = session
                    val ok = try {
                        if (!op.cancelled) feed.start(session) else session.stop()
                        withContext(Dispatchers.IO) {
                            session.run { elapsed,channels ->
                                scope.launch {
                                    if (current === op && !op.cancelled && !op.finishing) {
                                        mode = (if (options.full) "全数据" else "AR") + when (channels) {
                                            2 -> " · 双声道"
                                            1 -> " · 单声道"
                                            else -> " · 无声"
                                        }
                                        phase = RecordingPhase.RECORDING
                                        elapsedMs = elapsed
                                    }
                                }
                            }
                        }
                    } finally {
                        feed.end(session)
                        withContext(Dispatchers.IO) { journal.close() }
                    }
                    op.quiet = session.quiet
                    complete(op,!ok,if (op.cancelled && elapsedMs == 0L) "已取消录像" else session.failure)
                    return@launch
                }
                requireNotNull(video)
                val output = FileOutputOptions.Builder(ticket.file).setFileSizeLimit(ticket.byteLimit).build()
                video.targetRotation = rotation
                val pending = video.output.prepareRecording(app,output)
                if (options.audio) {
                    if (ContextCompat.checkSelfPermission(app,Manifest.permission.RECORD_AUDIO) !=
                        PackageManager.PERMISSION_GRANTED) throw AudioUnavailable()
                    pending.withAudioEnabled()
                }
                mode = if (options.audio) "原画 · 收音" else "原画 · 无声"
                op.recording = pending.start(ContextCompat.getMainExecutor(app)) { event ->
                    if (current === op && !op.finishing) onEvent(op,event)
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
            op.controlled?.stop()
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
                    interrupted || clip.interrupted -> "录制不完整，可播放部分已保存"
                    op.quiet -> "已保存 · 有音轨，未检出声音信号"
                    else -> "已保存 · ${clip.recordingLabel} · ${info.displayWidth} × ${info.displayHeight}"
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
