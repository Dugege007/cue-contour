package io.github.dugege007.cuecontour.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.dugege007.cuecontour.capture.ClipRecorder
import io.github.dugege007.cuecontour.history.*
import io.github.dugege007.cuecontour.sharing.ShareDialog
import io.github.dugege007.cuecontour.sharing.ShareFilesButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ExportScreen(back: () -> Unit, developer: Boolean, initial: String? = null) {
    val store = library()
    val context = LocalContext.current
    val archive = remember(store) { ClipArchive(store) }
    val scope = rememberCoroutineScope()
    var rows by remember { mutableStateOf<List<Clip>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var batch by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf(setOfNotNull(initial)) }
    var mute by remember { mutableStateOf(false) }
    var ar by remember { mutableStateOf(false) }
    var ask by remember { mutableStateOf<ExportSelection?>(null) }
    var choosing by remember { mutableStateOf<ExportSelection?>(null) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    val results = remember { mutableStateListOf<SavedExport>() }
    var sharing by remember { mutableStateOf<ExportSharing?>(null) }
    var remaining by remember { mutableStateOf<List<ExportSelection>>(emptyList()) }
    var stopping by remember { mutableStateOf(false) }
    LaunchedEffect(archive,ClipRecorder.revision) {
        try {
            rows = withContext(Dispatchers.IO) {
                archive.load().clips.filter { it.spec != null && (!developer || it.options?.full == true) }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            error = "读取失败，请返回重试"
        }
    }
    val clips = rows.orEmpty()
    val visible = clips.filter { batch == null || it.options?.batch?.id == batch }
    val chosen = clips.filter { it.id in selected }
    val broken = chosen.any { it.interrupted }
    val hasAr = chosen.any { !it.interrupted && it.arAvailable }
    val hidden = chosen.size-visible.count { it.id in selected }
    val locked = busy || choosing != null || remaining.isNotEmpty()
    val cache = remember(context) { context.cacheDir }
    val estimate by produceState<Long?>(null,chosen,ar,hasAr,broken,archive) {
        value = null
        if (chosen.isNotEmpty()) value = withContext(Dispatchers.IO) {
            ClipExport(archive,cache).estimate(ExportSelection(chosen,false,ar && hasAr,recoverInterrupted=broken))
        }
    }

    fun save(selection: ExportSelection, uri: Uri?) {
        if (busy || remaining.firstOrNull() !== selection) return
        if (uri != null && results.any { it.uri == uri }) {
            error = "此位置已有本次导出的文件，请为下一包另选位置。"
            return
        }
        busy = true
        stopping = false
        error = null
        progress = 0f
        scope.launch {
            try {
                // 下载目录可依次创建独立文件。系统另存为的 URI 只用于当前这一包。
                do {
                    val part = remaining.first()
                    val done = results.size
                    val total = done + remaining.size
                    progress = done.toFloat()/total
                    val saved = withContext(Dispatchers.IO) {
                        ExportDestination(context.applicationContext,archive).save(part,uri) {
                            ensureActive()
                            if (stopping) throw CancellationException("用户停止导出")
                            val value = (done+it)/total
                            if (value-progress >= .002f || it == 1f) progress = value
                        }
                    }
                    results.add(saved)
                    remaining = remaining.drop(1)
                } while (remaining.isNotEmpty() && uri == null && !stopping)
            } catch (cancel: CancellationException) {
                ensureActive()
                error = if (uri == null) "已停止。已完成的文件保留。" else
                    "已停止。请忽略刚才另存位置中未完成的文件。"
            } catch (failure: Exception) {
                val hint = when (failure) {
                    is ExportReadbackFailed -> "写后未通过校验，请更换位置重试。"
                    is ExportSpaceLow -> "空间不足，请减少片段或更换位置。"
                    is ExportClipFailure -> "片段 ${failure.clip.created.localTime()} 读取失败，请核对原片和侧录。"
                    else -> "导出未完成，请检查位置、空间和片段完整性。"
                }
                error = hint + if (uri == null) "" else "请勿使用刚才另存的未核验文件。"
            } finally {
                stopping = false
                busy = false
            }
        }
    }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { response ->
        val ticket = choosing
        choosing = null
        val uri = response.data?.data
        if (response.resultCode == android.app.Activity.RESULT_OK && ticket != null && uri != null)
            save(ticket,uri)
        else if (results.isEmpty()) remaining = emptyList()
    }
    fun pick(selection: ExportSelection) {
        if (choosing != null || remaining.firstOrNull() !== selection) return
        choosing = selection
        try {
            create.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = selection.mime
                putExtra(Intent.EXTRA_TITLE,selection.name)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            })
        } catch (_: Exception) {
            choosing = null
            error = "设备没有可用的文件保存器"
        }
    }
    fun begin(plan: ExportPlan?, chooseFile: Boolean) {
        if (plan == null || locked || plan.source !== ask) return
        ask = null
        results.clear()
        remaining = plan.parts
        error = null
        if (chooseFile) pick(plan.parts.first()) else save(plan.parts.first(),null)
    }
    fun confirm(movie: Boolean) {
        val selection = ExportSelection(chosen,mute,hasAr && ar,movie,recoverInterrupted=broken)
        ask = selection
    }
    BackHandler { if (!busy && choosing == null) back() }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(if (developer) "采集记录" else "导出录像","已选 ${chosen.size} 段",{ if (!busy && choosing == null) back() },
            backLabel="返回") {
            ShareFilesButton(enabled = !busy && choosing == null && sharing == null && ask == null)
        }
        val batches = clips.mapNotNull { it.options?.batch?.id }.distinct()
        if (batches.isNotEmpty()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                .padding(horizontal=16.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            FilterChip(batch == null,{ batch=null },label={ Text("全部") },enabled=!locked)
            for (key in batches) FilterChip(batch == key,{ batch=key },label={ Text("批次 ${key.take(6)}") },
                enabled=!locked)
        }
        BoxWithConstraints(Modifier.weight(1f)) {
            @Composable fun list(modifier: Modifier) {
                LazyColumn(modifier,contentPadding=PaddingValues(14.dp),
                    verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    if (rows == null && error == null) item { LinearProgressIndicator() }
                    else if (visible.isEmpty()) item { Text("暂无可导出的片段。录制并保存后再来查看。") }
                    else item {
                        FlowRow {
                            TextButton({ selected=selected+visible.map { it.id } },enabled=!locked) {
                                Text(if (batch != null) "选择整批" else "选择全部可见片段")
                            }
                            TextButton({ selected=emptySet() },enabled=!locked && selected.isNotEmpty()) {
                                Text("清空选择")
                            }
                        }
                    }
                    items(visible,key={ it.id }) { clip ->
                        val checked = clip.id in selected
                        Surface(shape=MaterialTheme.shapes.medium,color=if (checked)
                            MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer) {
                            Row(Modifier.fillMaxWidth().clickable(enabled=!locked) {
                                selected = if (checked) selected-clip.id else selected+clip.id
                            }.padding(10.dp),verticalAlignment=Alignment.CenterVertically) {
                                Checkbox(checked,null,enabled=!locked)
                                val picture = clipPicture(archive,clip)
                                Box(Modifier.padding(horizontal=8.dp).width(70.dp).height(64.dp)
                                        .clip(MaterialTheme.shapes.small),contentAlignment=Alignment.Center) {
                                    if (picture != null) Image(picture,null,Modifier.matchParentSize()
                                        .testTag("cover-${clip.id}"),contentScale=ContentScale.Crop)
                                    else Text("录像",style=MaterialTheme.typography.bodySmall)
                                }
                                Column(Modifier.weight(1f)) {
                                    Text(clip.created.localTime()+" · "+timeLabel(requireNotNull(clip.spec).durationMs))
                                    Text(clip.recordingLabel,style=MaterialTheme.typography.bodySmall)
                                    clip.options?.batch?.let {
                                        Text(it.label,style=MaterialTheme.typography.bodySmall)
                                    }
                                    ClipInfo(archive,clip)
                                }
                            }
                        }
                    }
                }
            }
            @Composable fun actions(modifier: Modifier) {
                Column(modifier.verticalScroll(rememberScrollState()).padding(horizontal=16.dp,vertical=8.dp),
                    verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    val next = remaining.firstOrNull()
                    if (busy) {
                        LinearProgressIndicator(progress={ progress },modifier=Modifier.fillMaxWidth())
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                            val state = if (stopping) "正在停止" else if (next == null) "导出完成"
                                else if (next.part == null) "写入并校验" else "第 ${next.part.index} / ${next.part.count} 包"
                            Text(state,Modifier.weight(1f))
                            TextButton({ stopping=true },enabled=!stopping && next != null) { Text("停止导出") }
                        }
                    }
                    if (error != null) Text(requireNotNull(error),color=MaterialTheme.colorScheme.error)
                    if (next != null && !busy && choosing == null) {
                        Text("已完成 ${results.size} 份，还剩 ${remaining.size} 份。下一份 ${next.name}",
                            style=MaterialTheme.typography.bodySmall)
                        if (Build.VERSION.SDK_INT >= 29) Button({ save(next,null) }) { Text("继续导出到下载目录") }
                        OutlinedButton({ pick(next) }) { Text("系统另存为") }
                        TextButton({ remaining=emptyList(); error=null }) { Text("结束本次导出") }
                    }
                    if (results.isNotEmpty()) {
                        Button({ sharing = ExportSharing(results) }, Modifier.fillMaxWidth(),
                            enabled = !busy && choosing == null) { Text("分享本次导出") }
                    }
                    for (saved in results) {
                        Text("已导出至 ${saved.label}",style=MaterialTheme.typography.bodySmall)
                        if (results.size > 1) TextButton({ sharing = ExportSharing(results, saved) },
                            enabled = !busy && choosing == null) { Text("仅分享这一包") }
                    }
                    if (hidden > 0) Text("包含其他批次已选的 $hidden 段",style=MaterialTheme.typography.bodySmall)
                    estimate?.let { amount ->
                        val sound = !mute && chosen.any { (it.spec?.channels ?: 0) > 0 }
                        Text("所选 ZIP 约 ${mb(amount)} MB · "+(if (sound) "含声音" else "无声")+
                            (if (mute) "（按原片估算）" else ""),style=MaterialTheme.typography.bodySmall)
                    }
                    if (chosen.any { (it.spec?.channels ?: 0) > 0 }) {
                        Check("去掉声音",mute,!locked) { mute=it }
                    }
                    if (hasAr) Check("包含带 AR 的成片",ar,!locked) { ar=it }
                    if (broken) Text("残缺片段仅导出原画，其他片段保留已有资料。",
                        style=MaterialTheme.typography.bodySmall)
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                        Button({ confirm(false) },Modifier.weight(1f),enabled=!locked && chosen.isNotEmpty()) {
                            Text(if (busy) "正在导出" else "导出 ZIP")
                        }
                        if (chosen.size == 1) OutlinedButton({ confirm(true) },Modifier.weight(1f),enabled=!locked) {
                            Text(if (hasAr && ar) "导出 AR 视频" else "导出原画")
                        }
                    }
                }
            }
            if (maxWidth > maxHeight && maxWidth > 480.dp) {
                Row(Modifier.fillMaxSize()) { list(Modifier.weight(1f)); actions(Modifier.weight(1f)) }
            } else {
                Column(Modifier.fillMaxSize()) {
                    list(Modifier.weight(1f))
                    actions(Modifier.fillMaxWidth().heightIn(max=this@BoxWithConstraints.maxHeight*.53f))
                }
            }
        }
    }
    sharing?.let {
        ShareDialog(it.review, "分享本次导出", it.summary(), it.labels) { sharing = null }
    }
    ask?.let { selection ->
        val plan by produceState<ExportPlan?>(null,selection) {
            value = withContext(Dispatchers.IO) { ExportPlan(selection,ClipExport(archive,cache)) }
        }
        AlertDialog(onDismissRequest={ ask=null },title={ Text("确认导出 ${selection.clips.size} 段") },
            text={
                val what = when {
                    selection.movie -> if (selection.includeAr) "带 AR 的 MP4" else "原画 MP4"
                    selection.clips.all { it.interrupted || it.options?.ar != true } -> "仅原画"
                    selection.clips.any { !it.interrupted && it.options?.full == true } -> "原片、已有 AR、传感器和相机资料"
                    else -> "原片及已有回放资料"
                }
                val extra = buildString {
                    if (hidden > 0) append("。其中 $hidden 段在其他批次")
                    plan?.let { current ->
                        if (current.parts.size > 1) append("。按完整片段分为 ${current.parts.size} 包，系统另存需逐包选位置")
                        if (current.largeSingle) append("。含大文件，请确认目标位置支持")
                    }
                }
                Text(what+(if (!selection.movie && selection.includeAr) "，附 AR 视频" else "")+
                    (if (selection.sound) "，含声音" else "，无声")+
                    (plan?.let { "。预计 ${mb(it.estimated)} MB" } ?: "。正在估算大小")+extra+
                    (if (!selection.movie && selection.recoverInterrupted)
                        "。其中 ${selection.clips.count { it.interrupted }} 段资料残缺，仅导出原画" else "")+"。\n\n"+
                    "文件可由其他应用或电脑读取。"+if (Build.VERSION.SDK_INT >= 29)
                    "默认目录为 Download/CueContour/Exports。" else "请在系统中选择保存位置。")
            },
            confirmButton={
                if (Build.VERSION.SDK_INT >= 29) TextButton({ begin(plan,false) },enabled=plan != null) { Text("导出到下载目录") }
                else TextButton({ begin(plan,true) },enabled=plan != null) { Text("系统另存为") }
            },
            dismissButton={
                if (Build.VERSION.SDK_INT >= 29) TextButton({ begin(plan,true) },enabled=plan != null) { Text("系统另存为") }
                TextButton({ ask=null }) { Text("取消") }
            })
    }
}

private fun mb(bytes: Long) = ((bytes+1048575L)/1048576L).coerceAtLeast(1)

@Composable
private fun Check(label: String, value: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min=44.dp).clickable(enabled=enabled) { change(!value) },
        verticalAlignment=Alignment.CenterVertically) {
        Checkbox(value,null,enabled=enabled)
        Spacer(Modifier.width(12.dp))
        Text(label)
    }
}
