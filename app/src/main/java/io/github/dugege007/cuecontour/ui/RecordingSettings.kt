package io.github.dugege007.cuecontour.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorManager
import androidx.core.net.toUri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.dugege007.cuecontour.capture.*
import io.github.dugege007.cuecontour.history.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun Context.appPermissions() {
    runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,"package:$packageName".toUri())) }
}

@Composable
private fun ToggleLine(title: String, tag: String, checked: Boolean, update: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min=52.dp).testTag(tag).toggleable(checked,role=Role.Switch,
        onValueChange=update),verticalAlignment=Alignment.CenterVertically) {
        Text(title,Modifier.weight(1f))
        Switch(checked,null)
    }
}

@Composable
internal fun RecordingSettings(full: Boolean = false) {
    val context = LocalContext.current
    val pref = remember(context) { RecordingPreferences(context) }
    var option by remember(full) { mutableStateOf(pref.read(full)) }
    var allowed by remember { mutableStateOf(context.canRecordSound()) }
    var asked by remember { mutableStateOf(pref.denied()) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = context.canRecordSound()
        asked = !allowed
        pref.permission(allowed)
    }
    LifecycleResumeEffect(context) {
        allowed = context.canRecordSound()
        if (allowed) { pref.permission(true); asked = false }
        onPauseOrDispose { }
    }
    fun grant() {
        allowed = context.canRecordSound()
        if (!allowed) request.launch(Manifest.permission.RECORD_AUDIO)
    }
    Surface(shape=MaterialTheme.shapes.large,color=MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(if (full) "本批收音" else "录像",style=MaterialTheme.typography.titleMedium)
            ToggleLine("录制音频","recordAudio",option.audio) {
                pref.setAudio(full,it)
                option = pref.read(full)
                if (it) grant()
            }
            if (option.audio) {
                Text(if (allowed) "麦克风已允许，仅在点录像后采集。" else "需要麦克风权限来记录现场声音。可以只录画面。",
                    color=MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.bodySmall)
                if (!allowed) Row {
                    TextButton(::grant) { Text(if (asked) "重新授权" else "待授权") }
                    if (asked) TextButton({ context.appPermissions() }) { Text("系统设置") }
                }
            }
            if (full && option.audio) {
                ToggleLine("优先双声道","recordStereo",option.stereo) {
                    pref.setStereo(it)
                    option = pref.read(true)
                }
                Text("双声道不可用时尝试单声道。声音仅供复盘和校时。",style=MaterialTheme.typography.bodySmall)
            }
            if (!full) {
                ToggleLine("录制 AR 效果","recordAr",option.ar) {
                    pref.setAr(it)
                    option = pref.read()
                }
                Text("新片段保留干净原画。开启后可在历史中切换 AR。关闭仍可看实时标记。",
                    color=MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
internal fun CaptureTools(back: () -> Unit, scan: () -> Unit, records: () -> Unit) {
    val context = LocalContext.current
    val pref = remember { RecordingPreferences(context) }
    var batch by remember { mutableStateOf(pref.batch()) }
    fun update(value: CaptureBatch) { pref.save(value); batch = value }
    val trials = remember(context) { ScanTrials(context) }
    var toggles by remember { mutableStateOf(ScanTrial.entries.associateWith(trials::enabled)) }
    val depth = toggles[ScanTrial.DEPTH] == true
    var info by remember { mutableStateOf("正在核对设备能力") }
    LifecycleResumeEffect(context) {
        batch = pref.batch()
        onPauseOrDispose { }
    }
    LaunchedEffect(context,depth) {
        info = withContext(Dispatchers.IO) {
            val manager = context.getSystemService(SensorManager::class.java)
            val gyro = manager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null
            val accel = manager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null
            val mb = android.os.StatFs(context.noBackupFilesDir.path).availableBytes/(1024L*1024L)
            val perMinute = if (depth) 260 else 110
            val minutes = (mb-160).coerceAtLeast(0)/perMinute
            "可用 $mb MB，按每分钟约 $perMinute MB 估算可录 $minutes 分钟\n" +
                "陀螺仪${if (gyro) "可用" else "缺失"} · 加速度计${if (accel) "可用" else "缺失"}\n" +
                CameraEvidence.rearDepth(context)
        }
    }
    @Composable fun step(label: String, value: Int, adjust: (Int) -> Unit) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Text("$label $value",Modifier.weight(1f))
            OutlinedButton({ adjust(value-1) },enabled=value > 1) { Text("−") }
            Spacer(Modifier.width(10.dp))
            OutlinedButton({ adjust(value+1) },enabled=value < 9999) { Text("＋") }
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=20.dp,vertical=12.dp),
        verticalArrangement=Arrangement.spacedBy(12.dp)) {
        ScreenHeader("开发者选项","全数据录像",back,backLabel="返回设置")
        Text("一次录制保存原画、当时 AR、可用相机参数和传感器数据。只保存在本机。收音独立设置，退出后恢复普通扫描。",
            style=MaterialTheme.typography.bodyMedium)
        Text(info,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        Row(verticalAlignment=Alignment.CenterVertically) {
            Text("批次 ${batch.id.take(6)}",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
            TextButton({ update(CaptureBatch(venue=batch.venue)) }) { Text("新建批次") }
            TextButton(records) { Text("采集记录") }
        }
        step("场地代号",batch.venue) { update(batch.copy(venue=it)) }
        step("球局代号",batch.game) { update(batch.copy(game=it)) }
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            for (type in TakeType.entries) FilterChip(batch.take == type,{ update(batch.copy(take=type)) },
                label={ Text(type.label) })
        }
        RecordingSettings(full=true)
        Surface(shape=MaterialTheme.shapes.large,color=MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Text("扫描试验",style=MaterialTheme.typography.titleMedium)
                for (item in ScanTrial.entries) {
                    if (item != ScanTrial.LOCAL && item != ScanTrial.DEPTH && toggles[ScanTrial.LOCAL] != true) continue
                    if ((item == ScanTrial.PALETTE || item == ScanTrial.UNIQUE) && toggles[ScanTrial.COLORS] != true) continue
                    ToggleLine(item.title,item.name,toggles.getValue(item)) {
                        trials.save(item,it)
                        toggles = toggles + (item to it)
                    }
                }
                if (toggles[ScanTrial.DEPTH] == true) Text(
                    "深度最多每秒 8 帧，约 2.5 MB/s 以内。可能降低视频分辨率。无法同时采集时恢复普通后摄。",
                    color=MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.bodySmall)
                Text("下次进入扫描时生效。球距微调需先重见四边。号码只辅助核对，推断会单独标明。换局清空配色。",
                    color=MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.bodySmall)
            }
        }
        Button(scan,Modifier.fillMaxWidth().heightIn(min=54.dp)) { Text("全数据录像") }
        Text("进入后点「录像」开始。建议先录再找桌，保留初始化过程。",style=MaterialTheme.typography.bodySmall)
    }
}
