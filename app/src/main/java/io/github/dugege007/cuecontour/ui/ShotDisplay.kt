package io.github.dugege007.cuecontour.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import io.github.dugege007.cuecontour.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class LineStyle(val label: String) {
    RIBBON("台面渐隐带"), DASH("球心虚线"),
}

internal class ViewOptions(private val settings: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences("appearance", Context.MODE_PRIVATE))
    var style by mutableStateOf(LineStyle.entries.find { it.name == settings.all["guide"] }
        ?: LineStyle.RIBBON)
        private set
    var contact by mutableStateOf(settings.all["contact"] as? Boolean ?: true)
        private set
    var automaticAim by mutableStateOf(settings.all["automaticAim"] as? Boolean ?: true)
        private set
    var experimental by mutableStateOf(false)
    var travelMode by mutableStateOf(
        when (settings.all["cueMotion"]) {
            "off" -> null
            CueMotion.ROLL.name -> CueMotion.ROLL
            else -> CueMotion.STUN
        }
    )
        private set
    fun chooseTravel(next: CueMotion?) {
        travelMode = next
        settings.edit { putString("cueMotion", next?.name ?: "off") }
    }
    fun choose(next: LineStyle) {
        style = next
        settings.edit { putString("guide", next.name) }
    }
    fun toggleContact() {
        contact = !contact
        settings.edit { putBoolean("contact", contact) }
    }
    fun toggleAutomaticAim() {
        automaticAim = !automaticAim
        settings.edit { putBoolean("automaticAim", automaticAim) }
    }
}

internal data class ShotDisplay(
    val analysis: ShotAnalysis?,
    val plan: ShotPlan?,
    val aim: CueAim?,
    val bands: List<ShoulderBand>,
    val shoulder: ShoulderBand?,
    val options: ViewOptions,
    val showAim: Boolean,
    val toggleAim: () -> Unit,
    val preview: (Int) -> Unit,
    val travel: CueTravel?,
) {
    val ball get() = analysis?.layout?.balls?.find { it.id == plan?.targetBallId }
}

@Composable
internal fun rememberShotDisplay(session: TrainingSession): ShotDisplay {
    val context = LocalContext.current.applicationContext
    val options = remember(context) { ViewOptions(context) }
    var showAim by rememberSaveable { mutableStateOf(false) }
    val draft = session.draft
    val confirmed = session.confirmed
    val group = session.group
    val clear = session.clearConfirmed
    // 隔离状态容器和协程。旧球局的计算结束时不能写进新球局的结果。
    val analysis = key(draft, confirmed, group, clear, session.seed) {
        val data by produceState<ShotAnalysis?>(null) {
            if (confirmed && session.seed != null && TableProfiles.forTable(draft.table) != null) {
                value = withContext(Dispatchers.Default) {
                    DirectPlanner.analyze(draft.confirm(), group, clear, System.nanoTime())
                }
            }
        }
        data
    }
    val plan = analysis?.plans?.getOrNull(session.planIndex) ?: analysis?.plans?.firstOrNull()
    val bands = key(analysis, plan, options.experimental) {
        val data by produceState<List<ShoulderBand>>(emptyList()) {
            if (options.experimental && plan != null && analysis != null) {
                value = withContext(Dispatchers.Default) { analysis.shoulderPreview(plan) }
            }
        }
        data
    }
    var preview by remember(analysis, plan, bands) { mutableIntStateOf(-1) }
    val shoulder = bands.getOrNull(preview)
    val aim = remember(analysis, plan, shoulder) {
        if (plan == null) null else CueAim.solve(
            draft.balls.single { it.kind == BallKind.CUE }.center,
            draft.balls.single { it.id == plan.targetBallId }.center,
            shoulder?.sample?.impactCenter ?: plan.dropPoint,
            draft.table.ballDiameterMm,
        )
    }
    val motion = options.travelMode.takeIf { options.contact }
    val travel = remember(analysis, aim, motion) {
        if (aim != null && analysis != null && motion != null) aim.travel(analysis.layout, motion) else null
    }
    return ShotDisplay(analysis, plan, aim, bands, shoulder, options,
        showAim, { showAim = !showAim }, { preview = it }, travel)
}
