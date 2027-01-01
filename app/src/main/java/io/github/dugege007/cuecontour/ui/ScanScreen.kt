package io.github.dugege007.cuecontour.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.net.Uri
import android.provider.Settings
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.horizontalScroll
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.delay

@Composable
internal fun ScanScreen(default: TableProfiles, back: () -> Unit, scan: ScanState = viewModel(),
    fullData: Boolean = false,
) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val profile = scan.custom ?: default
    val latest by rememberUpdatedState(profile)
    var chooseTable by remember { mutableStateOf(false) }
    var showTables by rememberSaveable { mutableStateOf(false) }
    if (showTables) {
        TableShelf(
            profile, back = { showTables = false },
            pick = { scan.useReference(it); showTables = false },
            onCatalog = { catalog ->
                val selected = scan.reference?.head
                if (selected != null && catalog?.entries?.any { it.head == selected } != true) scan.setProfile(null)
            },
        )
        return
    }
    var permission by remember { mutableStateOf(context.hasCameraAccess()) }
    var denied by rememberSaveable { mutableStateOf(false) }
    var attempts by remember { mutableIntStateOf(0) }
    val grant = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        permission = it
        denied = !it
    }
    var importTicket by rememberSaveable { mutableStateOf<String?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val ticket = importTicket
        importTicket = null
        if (uri != null && ticket != null) {
            scan.importPhoto(ticket,latest) { FrozenFrame.read(context.contentResolver, uri) }
        }
    }
    var comparisonTicket by rememberSaveable { mutableStateOf<Long?>(null) }
    val compare = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val ticket = comparisonTicket
        comparisonTicket = null
        if (ticket != null) {
            if (uri == null) scan.cancelComparison(ticket)
            else scan.compare(ticket) { FrozenFrame.read(context.contentResolver, uri) }
        }
    }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) permission = context.hasCameraAccess()
            if (event == Lifecycle.Event.ON_PAUSE) scan.pause()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val image = scan.frame
    val supplement = scan.supplement
    val session = scan.session
    val pose = scan.camera
    var armed by remember(scan.round) { mutableStateOf(false) }
    val recording = ClipRecorder.owner == scan.round && ClipRecorder.phase != RecordingPhase.IDLE
    val adding = scan.supplementLive
    val live = image == null || adding
    val useCamera = permission && (live || armed || recording)
    val defaults = remember(context,fullData) { RecordingPreferences(context).read(fullData) }
    val feed = remember(useCamera,attempts,owner,fullData,defaults.ar) {
        if (useCamera) CameraFeed(
            context,wantDepth=fullData && ScanTrials(context).enabled(ScanTrial.DEPTH),bindRecorder=!defaults.ar,
        ) else null
    }
    val preview = remember(feed) {
        if (feed != null) PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FIT_CENTER
        } else null
    }
    // 实时扫描始终自动跟踪。照片和独立补图保留原有纠错入口。
    val tracking = image == null && !adding && scan.aiming == null && !chooseTable
    val moving = phoneMotion(live && feed != null && !tracking)
    val table = remember(profile,scan.reference) { scan.table(profile) }
    DisposableEffect(feed,owner,table,tracking,scan.round) {
        val lifecycle = owner.lifecycle
        val events = LifecycleEventObserver { _,event ->
            if (tracking && event == Lifecycle.Event.ON_RESUME) feed?.tracking?.target(table)
            if (event == Lifecycle.Event.ON_PAUSE) feed?.tracking?.target(null)
        }
        lifecycle.addObserver(events)
        onDispose {
            lifecycle.removeObserver(events)
            feed?.tracking?.target(null)
        }
    }
    val options = remember(defaults,scan.round) {
        val batch = defaults.batch
        if (batch == null) defaults else defaults.copy(batch=batch.copy(
            game=(batch.game+scan.round.number-1).coerceIn(1,9999)))
    }
    val record = rememberRecordControls(scan.round,feed,preview,live,permission,armed,table,options) { armed = it }
    // 自动对齐不授予瞄准权限。实拍瞄准仍需独立验位与已确认的球局。
    val liveAim = scan.liveAim(feed?.takeIf { live && it.ready && it.problem == null }?.stream,profile)
    val registered = scan.aiming
    LaunchedEffect(registered,liveAim) {
        if (registered != null && registered === scan.aiming && liveAim == null) scan.endAiming()
    }
    val busyRecording = record.active || record.saving || record.preparing
    val edited = session != null && (session.confirmed || session.editCount > 0)
    var pending by remember(scan.round) { mutableStateOf<ScanExit?>(null) }
    fun exitStage(action: ScanExit) {
        if (action != ScanExit.CALIBRATE && (armed || ClipRecorder.phase != RecordingPhase.IDLE)) return
        pending = null
        when (action) {
            ScanExit.CALIBRATE -> scan.corners(scan.points)
            ScanExit.RESCAN -> scan.nextRound(keepSelection = true)
            ScanExit.SWITCH -> {
                scan.newTable(rebuild = false)
                chooseTable = true
            }
            ScanExit.REBUILD -> scan.newTable(rebuild = true)
            ScanExit.HOME -> {
                scan.endAiming()
                back()
            }
        }
    }
    fun leave(action: ScanExit) {
        if (edited || busyRecording && action != ScanExit.CALIBRATE ||
            action == ScanExit.RESCAN || action == ScanExit.REBUILD || action == ScanExit.SWITCH) pending = action
        else exitStage(action)
    }
    BackHandler(enabled = !live || adding || scan.status != null || busyRecording) {
        when {
            scan.status != null || adding -> scan.cancel()
            supplement != null -> scan.discardSupplement()
            session != null -> leave(if (scan.trackedStill) ScanExit.RESCAN else ScanExit.CALIBRATE)
            live -> leave(ScanExit.HOME)
            else -> leave(ScanExit.RESCAN)
        }
    }
    pending?.let { action ->
        val label = scan.reference?.current?.let { "${it.name} · 第 ${it.number} 版" } ?: profile.title
        ScanExitDialog(action,record,label,edited,{ pending = null },::exitStage)
    }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (feed != null && preview != null) {
            val area = if (live) Modifier.fillMaxSize()
            else Modifier.align(Alignment.BottomStart).padding(start = 12.dp, bottom = 4.dp).size(78.dp, 54.dp)
            CameraPreviewSurface(preview, area)
            if (fullData) DirectPreview(feed,area)
            DisposableEffect(feed, owner) {
                val manager = context.getSystemService(DisplayManager::class.java)
                fun rotate() { preview.display?.let { feed.rotate(it.rotation) } }
                var bound = false
                fun attach() {
                    rotate()
                    if (!bound) {
                        bound = true
                        feed.bind(owner, preview, { scan.takeRequest(feed.stream) }) { ticket, frozen, clarity, aligned ->
                            scan.accept(ticket, frozen, latest, feed.stream, clarity, aligned)
                        }
                    }
                }
                // 横屏启动或配置重建时 AndroidView 可能还没有 Display。不能假定此时是竖屏。
                val attachment = object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(view: View) = attach()
                    override fun onViewDetachedFromWindow(view: View) = Unit
                }
                val listener = object : DisplayManager.DisplayListener {
                    override fun onDisplayAdded(displayId: Int) = Unit
                    override fun onDisplayRemoved(displayId: Int) = Unit
                    override fun onDisplayChanged(displayId: Int) = rotate()
                }
                manager.registerDisplayListener(listener, null)
                preview.addOnAttachStateChangeListener(attachment)
                if (preview.isAttachedToWindow) attach()
                onDispose {
                    preview.removeOnAttachStateChangeListener(attachment)
                    manager.unregisterDisplayListener(listener)
                    ClipRecorder.stop(scan.round)
                    feed.close()
                }
            }
        }
        if (liveAim != null) {
            AimingHud(liveAim,record,::leave,Modifier.fillMaxSize())
        } else if (live) {
            LiveScan(
                feed, moving, profile, scan, denied, { if (adding) scan.cancel() else leave(ScanExit.HOME) }, record,
                tracking = tracking, fullData = fullData,
                table = { chooseTable = true },
                grant = { grant.launch(Manifest.permission.CAMERA) },
                settings = {
                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", context.packageName, null)))
                },
                retry = { attempts++ },
                gallery = {
                    importTicket = scan.requestImport()
                    if (importTicket != null) {
                        try { pick.launch(arrayOf("image/*")) }
                        catch (_: ActivityNotFoundException) {
                            importTicket = null
                            scan.problem = "设备没有图片选择器"
                        }
                    }
                },
            )
        } else {
            Column(Modifier.fillMaxSize()) {
                Surface(Modifier.fillMaxWidth().weight(1f), color = MaterialTheme.colorScheme.background) {
                    if (supplement != null) {
                        CalibrationScreen(scan,supplement.image,profile,scan::discardSupplement,{},supplement)
                    } else if (session == null || pose == null) {
                        CalibrationScreen(scan, requireNotNull(image), profile,
                            { leave(ScanExit.RESCAN) }, { chooseTable = true })
                    } else {
                        TrainingBoard(
                            session, { scan.session = it }, { leave(ScanExit.HOME) }, scan.problem,
                            when {
                                scan.trackedStill -> if (session.confirmed) "定格分析" else "自动对齐 · 核对球位"
                                scan.ambiguous -> "手动框选 · 定格分析"
                                session.confirmed -> "定格分析"
                                else -> "核对四角与球位"
                            },
                            "${session.draft.table.widthMm.mmText()} mm · ${session.origin.label}" +
                                when {
                                    session.confirmed -> ""
                                    scan.refinedBalls > 0 -> " · ${scan.refinedBalls} 颗已综合多视角"
                                    else -> " · 金线为短边"
                                },
                            scene = FrozenScene(requireNotNull(image), pose, scan.points),
                            round = scan.round.takeIf { session.origin == Origin.STILL },
                            afterConfirm = { RememberTable(scan, record.active) },
                            review = scan.review,
                            reviewRecording = record.takeIf { busyRecording },
                            addPhoto = add@{ manual, choose ->
                                if (session.origin == Origin.STILL) {
                                    scan.beginSupplementCapture(manual, choose)
                                    return@add
                                }
                                // 连点时保留已交给系统选择器的票号。
                                val ticket = scan.requestComparison(manual) ?: return@add
                                comparisonTicket = ticket
                                try { compare.launch(arrayOf("image/*")) }
                                catch (_: ActivityNotFoundException) {
                                    scan.cancelComparison(ticket)
                                    comparisonTicket = null
                                    scan.problem = "设备没有图片选择器"
                                }
                            },
                            actions = {
                                if (!scan.trackedStill) TextButton({ leave(ScanExit.CALIBRATE) }) { Text("标定") }
                                TextButton({ leave(ScanExit.RESCAN) }) { Text("重扫") }
                            },
                        )
                    }
                }
                if (image.origin == Origin.STILL) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 62.dp).padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (feed != null) Spacer(Modifier.width(90.dp))
                        RecordingStatus(record, Modifier.weight(1f).padding(end = 8.dp))
                        RecordButton(record)
                    }
                }
            }
        }
        if (scan.status != null) {
            Surface(
                Modifier.fillMaxSize().pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) awaitPointerEvent().changes.forEach { it.consume() }
                    }
                },
                color = Color.Black.copy(alpha = .55f),
            ) {
                Column(
                    verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CircularProgressIndicator(Modifier.size(38.dp))
                    Text(scan.status.orEmpty(), Modifier.padding(14.dp))
                    TextButton(scan::cancel) { Text("取消") }
                    if (record.active) {
                        RecordingStatus(record)
                        RecordButton(record)
                    }
                }
            }
        }
    }
    if (chooseTable) {
        var choice by remember { mutableStateOf(scan.custom) }
        var keepReference by remember { mutableStateOf(scan.reference != null) }
        AlertDialog(
            onDismissRequest = { chooseTable = false },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("当前球桌", Modifier.weight(1f))
                    if (record.active) RecordButton(record)
                }
            },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("不能仅凭画面分辨相近桌宽。默认跟随设置，可为本次扫描手动锁定。")
                    TextButton({ chooseTable = false; showTables = true }, enabled = !busyRecording) {
                        Text(if (busyRecording) "停止录像后管理球桌" else "我的球桌")
                    }
                    if (scan.reference != null || image != null || scan.custom != null) {
                        TextButton({ chooseTable = false; leave(ScanExit.SWITCH) }) { Text("换一张桌") }
                    }
                    if (scan.reference != null) {
                        TextButton({ chooseTable = false; leave(ScanExit.REBUILD) }) { Text("重新建桌") }
                    }
                    TextButton({ choice = null; keepReference = false }) { Text("恢复跟随设置") }
                    TableSelector(if (keepReference) null else choice ?: default) { choice = it; keepReference = false }
                    Text(
                        if (keepReference) "手动参考 · ${scan.reference?.current?.name} · 第 ${scan.reference?.current?.number} 版"
                        else if (choice == null) "跟随设置 · ${default.title}" else "已选 · ${choice?.title}",
                        Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
            confirmButton = { TextButton({
                if (!keepReference) scan.setProfile(choice)
                chooseTable = false
            }) { Text("应用") } },
            dismissButton = { TextButton({ chooseTable = false }) { Text("取消") } },
        )
    }
}

private fun Context.hasCameraAccess() =
    ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

@Composable
private fun DirectPreview(feed: CameraFeed, modifier: Modifier) {
    feed.directPreview?.let { Image(it.asImageBitmap(),null,modifier,contentScale=ContentScale.Fit) }
}

@Composable
internal fun CameraPreviewSurface(preview: PreviewView, modifier: Modifier) {
    // 重连时需要新窗口宿主，切换小窗时沿用同一个相机表面。
    key(preview) {
        AndroidView(factory = { preview }, modifier = modifier.testTag("preview"))
    }
}

/** CameraX 报告已打开时，分析器仍可能收不到首帧。只为当前等待中的预览计时。 */
@Composable
internal fun previewTimedOut(waitingFor: PreviewStream?): Boolean {
    var expired by remember(waitingFor) { mutableStateOf(false) }
    LaunchedEffect(waitingFor) {
        if (waitingFor != null) {
            delay(12_000)
            expired = true
        }
    }
    return expired
}

@Composable
private fun LiveScan(
    feed: CameraFeed?, moving: Boolean?, profile: TableProfiles, scan: ScanState, denied: Boolean,
    back: () -> Unit, record: RecordControls, table: () -> Unit, grant: () -> Unit, settings: () -> Unit,
    retry: () -> Unit, gallery: () -> Unit, tracking: Boolean, fullData: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    val adding = scan.supplementLive
    val ready = feed?.ready == true && feed.problem == null
    val alignment by remember(tracking,ready,feed) {
        derivedStateOf(structuralEqualityPolicy()) {
            (if (tracking && ready) feed.tracking.preview else null).status()
        }
    }
    val timedOut = previewTimedOut(feed?.takeIf { !it.ready && it.problem == null }?.stream)
    val error = when {
        feed?.problem != null -> feed.problem
        timedOut && adding -> "相机没有送来画面。请重新连接，或返回原图继续核对。"
        timedOut -> "相机没有送来画面。请重新连接，或选择照片。"
        else -> scan.problem
    }
    val status = when {
        feed == null -> "定格辅助"
        feed.problem != null || timedOut -> "相机不可用"
        !ready -> "正在连接"
        tracking -> alignment.title
        moving == true -> "移动较快 · 请稍停"
        moving == null -> "取景中 · 请保持稳定"
        scan.rebuilding -> "新桌 · 请重新取景"
        else -> "取景中 · 定格辅助"
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth > maxHeight
        @Composable
        fun header() {
            if (adding) {
                ScreenHeader("补拍同一局",status,back,backLabel="返回原图")
                return
            }
            val summary = if (fullData && !feed?.depthLabel.isNullOrEmpty()) "${feed.depthLabel} · $status" else status
            ScreenHeader(if (fullData) "全数据录像" else stringResource(R.string.scan), summary, back) {
                TextButton(table,enabled=!record.active && !record.preparing && !record.saving) {
                    Text(when {
                        scan.reference != null -> "手选 · ${scan.table(profile).widthMm.mmText()}"
                        scan.rebuilding -> "新桌 · ${profile.table.widthMm.mmText()}"
                        scan.custom == null -> profile.title
                        else -> "锁定 · ${profile.table.widthMm.toInt()}"
                    })
                }
            }
        }
        if (feed == null || feed.problem != null || timedOut) {
            Column(
                Modifier.fillMaxSize().background(Color.Black),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                header()
                Column(
                    Modifier.weight(1f).widthIn(max = 460.dp).verticalScroll(rememberScrollState())
                        .padding(horizontal = 22.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                ) {
                    if (!wide) {
                        Icon(painterResource(R.drawable.ic_scan), null, Modifier.size(44.dp))
                        Text(if (feed == null) "拍下完整球桌" else "相机暂不可用",
                            fontWeight = FontWeight.SemiBold, fontSize = 22.sp)
                    }
                    if (scan.rebuilding) Text("原档已保留。核对新球局后，可另存球桌。",color = colors.primary)
                    Text(
                        error ?: if (adding) "需要相机权限才能补拍。返回原图仍可继续核对。"
                        else if (denied) "未获相机权限。仍可选择一张照片，练习和历史不受影响。"
                        else "让四个库边内角都在画面内。照片只在本机处理，不会自动录制。",
                        color = colors.onSurfaceVariant, fontSize = 14.sp, lineHeight = 21.sp,
                    )
                    if (denied) TextButton(settings) { Text("前往权限设置") }
                }
                if (record.active || record.preparing || record.saving) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp),verticalAlignment = Alignment.CenterVertically) {
                        RecordingStatus(record,Modifier.weight(1f))
                        RecordButton(record)
                    }
                }
                Row(
                    Modifier.widthIn(max = 460.dp).fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = if (wide) 6.dp else 18.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val button = Modifier.weight(1f).heightIn(min = 50.dp)
                    OutlinedButton(if (adding) back else gallery, button, enabled = scan.status == null && (adding || !record.active),
                        contentPadding = PaddingValues(6.dp)) { Text(if (adding) "取消补拍" else "选择照片") }
                    Button(if (feed == null) grant else retry, button,
                        enabled = !record.active && !record.preparing && !record.saving,
                        contentPadding = PaddingValues(6.dp)) {
                        Text(if (feed == null) "开启相机" else "重新连接")
                    }
                }
            }
            return@BoxWithConstraints
        }
        if (tracking && ready) TrackingOverlay { feed.tracking.preview }
        val compact = tracking && wide && maxWidth >= 540.dp
        Column(
            Modifier.align(Alignment.TopCenter).background(
                Brush.verticalGradient(0f to Color.Black.copy(.9f), .67f to Color.Black.copy(.73f), 1f to Color.Transparent),
            ).padding(bottom = 24.dp),
        ) { header() }
        Column(
            Modifier.fillMaxWidth().align(Alignment.BottomCenter).background(
                Brush.verticalGradient(0f to Color.Transparent, .32f to Color.Black.copy(if (tracking) .42f else .65f),
                    1f to Color.Black.copy(.90f)),
            ).padding(horizontal = 16.dp).padding(top = if (wide && tracking) 4.dp else 24.dp,
                bottom = if (wide) 6.dp else 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val label = when {
                !ready -> "正在等待相机画面"
                scan.choosingFrame -> "球位不变，换角度拍全四角，最多 ${CaptureRequest.LIMIT} 帧择一"
                adding -> "保持球位不变，换个角度拍全四角"
                tracking -> alignment.hint
                scan.rebuilding -> "原档已保留，请拍全最近桌的四角"
                scan.reference != null -> "手选 · ${scan.reference?.current?.name}，请重新核对四角"
                else -> "只拍最近桌，等球停稳后让四角入镜"
            }
            if (!record.active || error != null || !adding) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                    if (!record.active || error != null || tracking) {
                        Text(error ?: label,Modifier.weight(1f).testTag("trackingHint"),
                            fontSize=13.sp,lineHeight=18.sp,color=if (error == null) Color.White else colors.error)
                    }
                    if (compact) RecordingStatus(record,Modifier.widthIn(max=160.dp),single=true)
                }
            }
            if (!compact) RecordingStatus(record, Modifier.padding(bottom = 5.dp))
            Row(
                Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                TextButton(if (adding) back else gallery, enabled = scan.status == null && (adding || !record.active),
                    contentPadding = PaddingValues(horizontal = 6.dp)) { Text(if (adding) "取消补拍" else "选择照片") }
                Button(
                    onClick = {
                        if (adding) scan.askForSupplement(feed.stream)
                        else if (scan.frame == null) scan.askForFrame(feed.stream,withTracking = true)
                    },
                    modifier = Modifier.heightIn(min = 54.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    enabled = ready && scan.status == null && (adding || tracking && alignment.canFreeze),
                ) {
                    Text(when {
                        scan.choosingFrame -> "连拍择一"
                        adding -> "定格补拍"
                        else -> "定格核球"
                    }, fontWeight = FontWeight.SemiBold)
                }
                RecordButton(record)
            }
        }
    }
}

@Composable
internal fun CalibrationScreen(
    scan: ScanState, image: FrozenFrame, profile: TableProfiles, reset: () -> Unit, table: () -> Unit,
    supplement: ScanState.Supplement? = null,
) {
    val points = supplement?.points ?: scan.points
    val ambiguous = supplement == null && scan.ambiguous
    var picking by remember(image, ambiguous, points.isEmpty()) { mutableStateOf(false) }
    fun update(next: List<ImagePoint>) {
        if (picking && next.size == 1) {
            picking = false
            scan.markTable(image, profile, next.single())
            return
        }
        picking = false
        if (supplement == null) scan.corners(next) else scan.supplementCorners(image,next)
    }
    val message = when {
        scan.problem != null -> scan.problem!!
        picking -> "请点最近桌的空白台布，避开球、库边和人手。"
        ambiguous && points.isEmpty() -> "单图无法判断远近。请从短边起顺时针标出最近桌四角，或点选台布。"
        ambiguous && points.size == 4 -> "请确认亮区只包含最近桌，金线为短边。看不全四角请重扫。"
        supplement != null && points.isEmpty() -> "请从短边起，顺时针点出补图的四个内沿交点。看不全时请取消补图。"
        supplement != null && points.size == 4 -> "拖动圆点对齐内沿，金线为短边。只用于对照，保留原图球位。"
        points.isEmpty() -> "请补拍全桌，或从一条短边起，顺时针点四个库边内沿交点。"
        points.size == 1 -> "点同一条短边的另一个内角，随后按顺时针继续。"
        points.size < 4 -> "继续沿顺时针点第 ${points.size + 1} 个内沿交点。"
        scan.suggested -> "请核对亮区是最近桌，金线为短边。可拖动四角对齐内沿。"
        else -> "请核对四角。金色为短边，按住圆点可微调。球心高度按估算校正。"
    }
    @Composable
    fun controls(modifier: Modifier) {
        Column(modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp)) {
            Text(message, Modifier.testTag("guidance"), fontSize = 13.sp, lineHeight = 19.sp,
                color = if (scan.problem == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
            if (ambiguous && points.isEmpty()) {
                OutlinedButton(
                    { scan.problem = null; picking = !picking },
                    Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = scan.status == null,
                ) { Text(if (picking) "改用手标四角" else "点选台布找四角") }
            }
            val pad = PaddingValues(horizontal = 4.dp)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                TextButton({ update(emptyList()) },contentPadding = pad) { Text("重选") }
                TextButton({ update(points.dropLast(1)) }, enabled = points.isNotEmpty(),
                    contentPadding = pad) { Text("撤回") }
                TextButton({ update(points.drop(1) + points.first()) }, enabled = points.size == 4,
                    contentPadding = pad) { Text("换短边") }
                TextButton(reset, contentPadding = pad) { Text(if (supplement == null) "重扫" else "取消补图") }
            }
            Button(
                {
                    if (supplement == null) scan.locate(profile,manualNearTable=ambiguous)
                    else scan.submitSupplement(supplement)
                }, Modifier.fillMaxWidth().heightIn(min = 48.dp),
                enabled = points.size == 4 && scan.status == null,
                contentPadding = PaddingValues(horizontal = 6.dp),
            ) { Text(when {
                supplement != null -> "加入对照"
                ambiguous -> "已框选最近桌，检查球位"
                else -> "检查球位"
            }) }
        }
    }
    Column(Modifier.fillMaxSize()) {
        if (supplement != null) {
            ScreenHeader("补图标定","第 ${supplement.review.count+1} 张 · 仅用于对照",reset,backLabel="返回原图")
        } else {
            ScreenHeader("四点标定", "${image.origin.label} · ${image.info.widthPx} × ${image.info.heightPx}", reset, backLabel = "返回取景") {
                TextButton(table) {
                    Text(if (scan.reference == null) profile.title else "手选 · ${scan.table(profile).widthMm.mmText()}")
                }
            }
        }
        BoxWithConstraints(Modifier.weight(1f)) {
            if (maxWidth > maxHeight && maxWidth >= 440.dp) {
                val panel = minOf(330.dp, maxWidth * .49f)
                Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                    CornerCanvas(image, points, ::update, Modifier.weight(1f).fillMaxHeight())
                    controls(Modifier.width(panel))
                }
            } else {
                val limit = maxHeight * .47f
                Column(Modifier.fillMaxSize()) {
                    CornerCanvas(image, points, ::update, Modifier.weight(1f).fillMaxWidth())
                    controls(Modifier.fillMaxWidth().heightIn(max = limit))
                }
            }
        }
    }
}

/** 只提示当前角运动。无传感器时用显示方向布局，不把角速度当握持方向或跟踪结果。 */
@Composable
private fun phoneMotion(active: Boolean): Boolean? {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var moving by remember(active) { mutableStateOf<Boolean?>(null) }
    DisposableEffect(context, active, lifecycle) {
        val sensors = context.getSystemService(SensorManager::class.java)
        val gyro = sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        val listener = object : SensorEventListener {
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
            override fun onSensorChanged(event: SensorEvent) {
                val (x,y,z) = event.values
                moving = x*x + y*y + z*z > .12f
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (active && gyro != null && event == Lifecycle.Event.ON_RESUME) {
                sensors.registerListener(listener, gyro, SensorManager.SENSOR_DELAY_UI)
            }
            if (event == Lifecycle.Event.ON_PAUSE) sensors.unregisterListener(listener)
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            sensors.unregisterListener(listener)
        }
    }
    return moving
}
