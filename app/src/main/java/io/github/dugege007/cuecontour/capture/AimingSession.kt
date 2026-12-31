package io.github.dugege007.cuecontour.capture

import androidx.compose.runtime.*
import io.github.dugege007.cuecontour.core.*

/** 只消费同一条测量预览流。本机定格、选图和手选参考均没有发放此会话的路径。 */
internal class AimingSession(
    private val lease: PreviewRegistration.Lease, val layout: ConfirmedLayout,
    val nowNs: () -> Long, group: BallGroup = BallGroup.SOLID,
) {
    val profile = requireNotNull(TableProfiles.forTable(layout.table))
    init { require(lease.table === layout.table && lease.shared) }

    class Query internal constructor(
        val layout: ConfirmedLayout, val group: BallGroup, val clear: Boolean, val number: Long,
    ) {
        fun solve() = DirectPlanner.analyze(layout,group,clear,number)
    }

    private val mapping = BallRegistration(lease.key,layout,3.0)
    val fade = AimFade()
    var observed by mutableStateOf<RegisteredBalls?>(null)
        private set
    var request by mutableStateOf(Query(layout,group,false,1L))
        private set
    var analysis by mutableStateOf<ShotAnalysis?>(null)
        private set
    var index by mutableIntStateOf(0)
        private set
    var mode by mutableStateOf(HudMode.TARGET)
        private set
    var ended by mutableStateOf(false)
        private set
    var moving by mutableStateOf(false)
        private set
    val currentPlan get() = analysis?.plans?.getOrNull(index)

    /** 帧按序交回，实测位姿来自持有者。过期球位不能套用到新取景上。 */
    fun observe(witness: BallWitness): RegisteredBalls? {
        if (ended || witness.key != lease.key) return null
        // 击球信号可以先于位姿到达。原局已作废，即便没有新位姿也不能等重定位后再沿用。
        if (witness.moved) {
            moving = true
            close()
            return null
        }
        val now = nowNs()
        val frame = lease.current(now)
        if (frame == null) {
            lost()
            return null
        }
        if (frame.camera.info != witness.info) return null
        if (observed?.frame === frame) return null
        val next = mapping.observe(frame,witness,now)
        observed = next
        if (mapping.stopped) {
            moving = true
            close()
        } else if (next == null) fade.reset()
        return next
    }

    fun accepts(view: RegisteredBalls, now: Long) = !ended && view === observed &&
        view.valid(now) && lease.current(now) === view.frame

    fun lost() {
        observed = null
        mapping.pause()
        fade.reset()
    }

    fun close() {
        ended = true
        lost()
        mapping.stop()
        lease.close()
        analysis = null
        index = 0
    }

    private fun ask(group: BallGroup, cleared: Boolean) {
        if (ended) return
        analysis = null
        index = 0
        fade.reset()
        request = Query(layout,group,cleared,request.number+1)
    }

    fun select(group: BallGroup) {
        if (request.group != group) ask(group,false)
    }

    fun clearGroup() {
        if (analysis?.canConfirmClear == true) ask(request.group,true)
    }

    /** 必须同时命中原请求和不可变球局，即使全色 → 花色 → 全色也不接收第一次结果。 */
    fun submit(query: Query, result: ShotAnalysis): Boolean {
        if (ended || analysis != null || query !== request || result.layout !== layout ||
            result.group != query.group || result.requestId != query.number || result.clearConfirmed != query.clear)
            return false
        analysis = result
        if (result.plans.isEmpty()) mode = HudMode.TARGET
        return true
    }

    fun route(result: ShotAnalysis, position: Int) {
        if (ended || analysis !== result || index == position || position !in result.plans.indices) return
        fade.reset()
        index = position
    }

    fun show(next: HudMode) {
        if (mode == next || ended || next != HudMode.TARGET && currentPlan == null) return
        fade.reset()
        mode = next
    }

    fun choose(view: RegisteredBalls, point: ImagePoint, reachPx: Double): BallPick {
        val now = nowNs()
        if (!accepts(view,now)) return BallPick.None
        val tap = view.pick(point,reachPx,now)
        if (!accepts(view,nowNs())) return BallPick.None
        if (tap is BallPick.Select) select(tap.group)
        return tap
    }

    /** 二次确认必须仍能在当前帧看到同一局的同一颗球。 */
    fun confirm(query: Query, pending: BallPick.Confirm, ball: Ball): Boolean {
        if (query !== request || ball !in pending.candidates || ball !in layout.balls) return false
        val visible = observed ?: return false
        val now = nowNs()
        if (!accepts(visible,now) || !visible.visible(ball,now)) return false
        val group = ball.kind.playingGroup() ?: return false
        select(group)
        return true
    }
}
