package io.github.dugege007.cuecontour.core

/** 不可变取景快照。原始证据只用于当前核对和开发诊断，手工修订不会改写既有录像。 */
class NumberSnapshot private constructor(
    val timeNs: Long, val revision: Long, val options: NumberOptions, val references: Int,
    val choices: Map<Long,NumberChoice>, val readings: Map<Long,List<NumberEvidence>>,
    private val rows: List<NumberRow>, private val visible: Set<Long>,
) {
    fun correct(key: Long, number: Int?): NumberSnapshot {
        require(key in visible && (number == null || number in 1..15))
        val current = rows.single { it.key == key }
        require(number == null || current.kind != BallKind.CUE)
        val next = rows.map {
            if (it.key != key) it else it.copy(manual=number,suppressed=number == null)
        }
        return create(timeNs,revision+1,next,visible,LocalPalette.build(next,options),options)
    }

    internal fun without(keys: Set<Long>): NumberSnapshot {
        if (keys.isEmpty()) return this
        val next = rows.filterNot { it.key in keys }
        return create(timeNs,revision+1,next,visible-keys,LocalPalette.build(next,options),options)
    }

    /** 只让同一曝光、距离足够近且前后向唯一的原图检测承接临时轨迹。 */
    fun review(detected: List<Ball>, frame: LiveBallFrame, diameterMm: Double): NumberReview? {
        if (timeNs != frame.info.timestampNs || frame.moved || frame.continuity?.local == true) return null
        val links = mutableMapOf<String,Long>()
        for (ball in detected) {
            if (ball.kind == BallKind.CUE) continue
            val dot = frame.visible.singleOrNull { it.evidence.ball.center.distanceTo(ball.center) < .38*diameterMm }
                ?: continue
            val key = dot.track?.key ?: continue
            if (key !in choices || choices[key] == null || rows.single { it.key == key }.kind == BallKind.CUE) continue
            if (detected.count { it.center.distanceTo(dot.evidence.ball.center) < .38*diameterMm } == 1)
                links[ball.id] = key
        }
        return if (links.isEmpty()) null else NumberReview(this,links,detected.associateBy { it.id },diameterMm)
    }

    companion object {
        internal fun create(
            time: Long, revision: Long, rows: List<NumberRow>, visible: Set<Long>,
            palette: LocalPalette, options: NumberOptions,
        ): NumberSnapshot {
            val active = rows.filter { it.key in visible }
            val proposed = linkedMapOf<Long,NumberChoice>()
            val held = mutableSetOf<Int>()
            for (row in rows) {
                val direct = row.direct(options.digits)
                // 遮挡期间保留已确认号。此前确实给过的推断仍需有原证据，不能补猜或转贴。
                if (row.key !in visible && direct?.state != NumberState.CONFIRMED) {
                    if (row.lastInferred != null) {
                        val again = palette.propose(row)
                        if (again.state == NumberState.INFERRED && again.number == row.lastInferred)
                            held += row.lastInferred
                    }
                    continue
                }
                proposed[row.key] = direct ?: if (options.colors) palette.propose(row)
                    else NumberChoice.unknown("NO_READING")
            }
            val safe = NumberAssignment.resolve(proposed,options.allocate && !palette.mixed,held)
            return NumberSnapshot(time,revision,options,palette.size,safe.filterKeys { it in visible },
                active.associate { it.key to it.evidence.toList() },rows,visible.toSet())
        }
    }
}

/** 只在未确认的扫描草稿里提供参考号，不更改 Ball.id、球组、球位或确认状态。 */
@ConsistentCopyVisibility
data class NumberReview internal constructor(
    val snapshot: NumberSnapshot, val keys: Map<String,Long>,
    private val original: Map<String,Ball>, private val diameterMm: Double,
) {
    /** 只有从定格时到现在都能唯一对应的球可继续承接号码。分多次微调也比较初始锚点。 */
    fun retain(balls: List<Ball>): NumberReview? {
        val keep = keys.filterKeys { id ->
            val anchor = original.getValue(id)
            val matched = balls.singleOrNull { it.center.distanceTo(anchor.center) < .38*diameterMm }
            matched?.id == id && matched.kind == anchor.kind
        }
        if (keep.isEmpty()) return null
        if (keep == keys) return this
        return copy(snapshot=snapshot.without(keys.values.toSet()-keep.values.toSet()),keys=keep)
    }
    fun choice(id: String) = keys[id]?.let { snapshot.choices[it] }
    fun correct(id: String, number: Int?) = copy(snapshot=snapshot.correct(keys.getValue(id),number))
}

internal object NumberAssignment {
    private fun dispute(choice: NumberChoice, reason: String) = choice.copy(state=NumberState.CONFLICT,
        number=choice.number.takeIf { choice.source == NumberSource.MANUAL },reason=reason)

    fun resolve(
        input: Map<Long,NumberChoice>, allocate: Boolean, held: Set<Int> = emptySet(),
    ): Map<Long,NumberChoice> {
        val output = input.toMutableMap()
        val blocked = held.toMutableSet()
        val confirmed = input.filterValues { it.state == NumberState.CONFIRMED }
        for ((n,group) in confirmed.entries.groupBy { requireNotNull(it.value.number) }) {
            blocked += n
            if (group.size >= 2) for ((key,choice) in group) output[key] = dispute(choice,"CONFIRMATION_COLLISION")
        }
        for (choice in input.values) if (choice.state == NumberState.CONFLICT &&
            choice.source == NumberSource.DIGIT) blocked += choice.candidates.keys
        val open = input.filterValues { it.state == NumberState.TENTATIVE || it.state == NumberState.INFERRED }
        val keys = open.keys.sorted()
        val contenders = open.values.groupingBy { it.number }.eachCount()
        for ((key,c) in open) {
            if (c.number in blocked) output[key] = dispute(c,"RESERVED")
            else if (!allocate && contenders[c.number] != 1) output[key] = dispute(c,"DUPLICATE_SUGGESTION")
        }
        if (!allocate || keys.isEmpty()) return output
        // 15 列实物号 + 每条轨迹自己的未知项。没有足够本球证据的候选不参与。
        fun benefit(i: Int,j: Int): Double {
            if (j >= 15) return if (j-15 == i) .0 else -2.0
            if (j+1 in blocked) return -2.0
            return (open.getValue(keys[i]).candidates[j+1] ?: .0)-.40
        }
        fun solve(skip: Int = -1, reject: Int = -1): Pair<IntArray,Double> {
            val picks = BallAssociation.minimum(keys.size,15+keys.size) { i,j ->
                if (i == skip && j == reject) 4.0 else 1-benefit(i,j)
            }
            return picks to picks.indices.sumOf { benefit(it,picks[it]) }
        }
        val (chosen,total) = solve()
        for (i in keys.indices) {
            val key = keys[i]
            val c = open.getValue(key)
            if (output.getValue(key).state == NumberState.CONFLICT) continue
            val target = chosen[i]
            if (target >= 15 || target+1 != c.number) {
                output[key] = dispute(c,"UNSUPPORTED_REASSIGNMENT")
                continue
            }
            val alternative = solve(i,target).second
            if (total-alternative < .105) output[key] = dispute(c,"CLOSE_ASSIGNMENTS")
        }
        return output
    }
}
