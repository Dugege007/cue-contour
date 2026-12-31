package io.github.dugege007.cuecontour.ui

import io.github.dugege007.cuecontour.core.*

internal enum class CastMode(val label: String, val restMs: Long) {
    OFF("关闭", 0), FUN("趣味", 12000), PARTY("整活", 6000),
}

/** 编号只索引造型。先排除歧义身份，再按组做稳定分配，不解析实物球号。 */
internal fun assignCast(balls: List<Ball>): Map<String, Int> = buildMap {
    val counts = balls.groupingBy { it.id }.eachCount()
    fun cast(kind: BallKind, roles: IntRange) {
        val members = balls.filter { it.kind == kind }
        if (members.size > roles.count()) return
        val stable = members.filter { counts[it.id] == 1 }.sortedWith(compareBy({ it.id.length }, { it.id }))
        stable.zip(roles).forEach { (ball, role) -> put(ball.id, role) }
    }
    cast(BallKind.CUE, 0..0)
    cast(BallKind.SOLID, 1..7)
    cast(BallKind.EIGHT, 8..8)
    cast(BallKind.STRIPE, 9..15)
}

internal data class CastLine(val actor: String, val words: String)

private data class Exchange(val opening: CastLine, val reply: CastLine)

/** 一份只属于当前已确认练习局的剧本。按实际选中方案切换，等待新分析期间不沿用旧表演。 */
internal class CastScript(private val balls: List<Ball>, private val table: TableSpec) {
    val roles = assignCast(balls)
    private val actors = roles.entries.associate { it.value to it.key }
    private val cue = actors[0]
    private val met = mutableSetOf<String>()
    private var request: Long? = null
    private var choice = -1
    private var target: String? = null
    private var since = 0L
    private var settled = false
    private var stable: String? = null
    private var waited = false
    private var blackSpoke = false
    private var exchange: Exchange? = null
    private var started = 0L
    private var quietUntil = 0L
    private var opened = false
    var previous: String? = null
        private set

    fun age(time: Long) = (time - since).coerceAtLeast(0)

    /** 失焦、菜单与精瞄会打断台词，不在返回时重播。 */
    fun interrupt() {
        exchange = null
        previous = null
    }

    fun select(requestId: Long?, planIndex: Int, actual: String?, now: Long) {
        val valid = actual?.takeIf { it in roles && it != cue }
        if (request == requestId && choice == planIndex && target == valid) return
        interrupt()
        request = requestId
        choice = planIndex
        target = valid
        since = now
        settled = false
        waited = false
        // null 请求表示正在重算。明确无解才清除上一位稳定演员。
        if (request != null && target == null) stable = null
    }

    private fun nearCushion(point: TablePoint): Boolean {
        val rails = TableProfiles.forTable(table)?.geometry?.cushions ?: return false
        return rails.any { rail ->
            val dx = rail.b.xMm - rail.a.xMm
            val dy = rail.b.yMm - rail.a.yMm
            val t = ((point.xMm - rail.a.xMm) * dx + (point.yMm - rail.a.yMm) * dy) / (dx * dx + dy * dy)
            t in 0.0..1.0 && point.distanceTo(TablePoint(rail.a.xMm + t * dx, rail.a.yMm + t * dy)) <=
                table.ballDiameterMm * .75
        }
    }

    private fun entrance(id: String, old: String?): Exchange? {
        val white = cue ?: return null
        val first = met.add(id)
        val here = balls.single { it.id == id }.center
        val nearest = balls.filter { it.id != id && it.id in roles }
            .minWithOrNull(compareBy({ it.center.distanceTo(here) }, { it.id }))
        fun lines(a: String, q: String, b: String, r: String) = Exchange(CastLine(a, q), CastLine(b, r))
        return when {
            roles[id] == 8 && !blackSpoke && nearest != null -> {
                blackSpoke = true
                lines(id, "都别慌。", nearest.id, "那腿是谁的？")
            }
            roles[id] == 10 && nearCushion(here) -> lines(id, "我有靠山。", white, "那叫库。")
            nearest != null && here.distanceTo(nearest.center) <= table.ballDiameterMm * 1.25 ->
                lines(id, "说好一起走", nearest.id, "精神上。")
            old != null -> lines(old, "换班！", id, "我？")
            first && roles[id] == 3 -> lines(white, "准备好没？", id, "下局吧。")
            else -> null
        }
    }

    /** 仅在两人可见且首句成功放置后消费冷却。首句丢帧、避让失败均不能留下孤立答句。 */
    fun advance(
        now: Long, mode: CastMode, chat: Boolean, visible: Set<String>, show: (CastLine) -> Boolean,
    ) {
        if (!chat || mode == CastMode.OFF) exchange = null
        val id = target ?: return
        if (request == null) return
        val age = age(now)
        fun offer(pair: Exchange?) {
            if (pair == null || !chat || mode == CastMode.OFF || now < quietUntil) return
            exchange = pair
            started = now
            opened = false
        }
        if (!settled && age >= 350) {
            settled = true
            val old = stable
            stable = id
            if (old != id && age < 1550) {
                previous = old
                offer(entrance(id, old))
            }
        }
        if (age >= 3000) previous = null
        if (!waited && age >= 15000) {
            waited = true
            val sleepy = actors[2]
            if (sleepy != null && sleepy != id && age < 16200) {
                offer(Exchange(CastLine(id, "还打吗？"), CastLine(sleepy, "吃早饭了？")))
            }
        }
        val pair = exchange ?: return
        if (id !in visible || pair.opening.actor !in visible || pair.reply.actor !in visible) {
            exchange = null
            return
        }
        val elapsed = now - started
        when {
            elapsed in 0L..<1200L -> {
                if (!show(pair.opening)) exchange = null
                else if (!opened) {
                    opened = true
                    quietUntil = now + mode.restMs
                }
            }
            !opened || elapsed >= 2600 -> exchange = null
            elapsed >= 1400 -> if (!show(pair.reply)) exchange = null
        }
    }
}
