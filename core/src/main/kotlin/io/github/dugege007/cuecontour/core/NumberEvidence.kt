package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** 一个实例属于同一扫描会话、球局、镜头和取景裁剪，使用者在边界处销毁。 */
data class NumberOptions(
    val digits: Boolean = true, val colors: Boolean = true,
    val adapt: Boolean = false, val allocate: Boolean = false,
) {
    val active get() = digits || colors
}

enum class NumberState { CONFIRMED, INFERRED, TENTATIVE, CONFLICT, UNKNOWN }
enum class NumberSource { MANUAL, DIGIT, PATTERN, LOCAL_COLOR, NONE }

data class NumberEvidence(
    val key: Long, val stamp: Long, val radiusPx: Double, val direction: Vec3?,
    val paint: BallSurface?, val glyph: DigitRead?, val association: Double,
) {
    init {
        require(key > 0 && stamp >= 0 && radiusPx > 0 && radiusPx.isFinite() && association in .0..1.0)
        require(direction == null || abs(direction.length-1) < .001)
        require(glyph?.number == null || glyph.number in 1..15)
    }

    /** 无已知相机方向时，须有可定位的印字底圈发生独立角度变化。平移屏幕或数字缩放不算。 */
    internal fun distinct(other: NumberEvidence): Boolean {
        if (abs(stamp-other.stamp) < 125_000_000L) return false
        if (direction != null && other.direction != null && direction.dot(other.direction) < .985) return true
        val a = glyph ?: return false
        val b = other.glyph ?: return false
        return hypot(a.diskX-b.diskX,a.diskY-b.diskY) >= .22
    }
    internal val quality get() = association*(paint?.quality ?: .0)*min(1.0,radiusPx/14)
}

data class NumberChoice(
    val state: NumberState, val number: Int?, val source: NumberSource, val candidates: Map<Int,Double>,
    val evidenceNs: List<Long>, val reason: String, val learnedFrom: List<Long> = emptyList(),
) {
    val show get() = number != null && (state == NumberState.CONFIRMED || state == NumberState.INFERRED)
    fun description(timestampNs: Long): String {
        val past = if (evidenceNs.isNotEmpty() && timestampNs > evidenceNs.max()) " · 沿用早先画面" else ""
        val numbers = candidates.keys.take(2).joinToString(" / ")
        return when (state) {
            NumberState.CONFIRMED -> if (source == NumberSource.MANUAL) "$number 号 · 人工校正" else "$number 号 · 已读到$past"
            NumberState.INFERRED -> "推断 $number 号$past"
            NumberState.TENTATIVE -> "$number 号？ · 换个角度核对"
            NumberState.CONFLICT -> if (source == NumberSource.MANUAL) "$number 号 · 人工校正，存在冲突"
                else if (numbers.isEmpty()) "号码有冲突 · 待核" else "$numbers · 待核"
            NumberState.UNKNOWN -> "已跟踪 · 未知号"
        }
    }

    companion object {
        internal fun unknown(why: String) = NumberChoice(NumberState.UNKNOWN,null,NumberSource.NONE,
            emptyMap(),emptyList(),why)
    }
}

internal data class NumberRow(
    val key: Long, val kind: BallKind, val evidence: List<NumberEvidence>, val manual: Int? = null,
    val lastSeen: Long, val suppressed: Boolean = false, val lastInferred: Int? = null,
) {
    fun direct(enabled: Boolean): NumberChoice? {
        if (kind == BallKind.CUE || suppressed) return null
        if (manual != null) return NumberChoice(NumberState.CONFIRMED,manual,NumberSource.MANUAL,
            mapOf(manual to 1.0),emptyList(),"MANUAL")
        if (!enabled) return null
        val clear = evidence.filter {
            it.glyph?.number != null && it.glyph.reason == "READ" && it.association >= .58 &&
                it.glyph.score >= .858 && it.glyph.margin >= .032 && it.glyph.heightPx >= 11.5
        }
        val numbers = clear.groupBy { it.glyph!!.number!! }
        if (numbers.isEmpty()) return null
        val n = numbers.keys.first()
        val compatible = when (kind) {
            BallKind.CUE -> false
            BallKind.EIGHT -> n == 8
            BallKind.STRIPE -> n >= 9
            BallKind.SOLID -> n <= 7
            BallKind.UNKNOWN -> true
        }
        val alternatives = numbers.mapValues { (_,items) -> items.maxOf { it.glyph!!.score } }
        val times = clear.map { it.stamp }
        if (numbers.size > 1 || !compatible) return NumberChoice(NumberState.CONFLICT,null,
            NumberSource.DIGIT,alternatives,times,"INCONSISTENT_DIGIT")
        val verified = clear.any { a -> clear.any { b -> a.distinct(b) } }
        return NumberChoice(if (verified) NumberState.CONFIRMED else NumberState.TENTATIVE,n,
            NumberSource.DIGIT,alternatives,times,if (verified) "TWO_READINGS" else "ONE_READING")
    }
}

/** 只保留有限的数值观测。图像、自动建议和上一版预测都不能作为新的训练标签。 */
class NumberBook(private val options: NumberOptions) {
    private val rows = linkedMapOf<Long,NumberRow>()
    private var last = -1L
    private var condition: Int? = null
    private var generation = 0L
    private var palette = LocalPalette.EMPTY
    private var visible = emptySet<Long>()
    val version get() = generation

    fun reset() {
        rows.clear()
        last = -1L
        palette = LocalPalette.EMPTY
        condition = null
        visible = emptySet()
        generation++
    }

    fun update(
        timeNs: Long, kinds: Map<Long,BallKind>, observations: List<NumberEvidence>,
        light: Int? = null, requestVersion: Long = generation,
    ): NumberSnapshot? {
        if (timeNs <= last || kinds.size > 16 || kinds.keys.any { it <= 0L }) return null
        if (light != null && condition != null && light != condition) {
            // 白平衡或灯区突变后撤回所有依赖旧颜色的建议。已独立读到的字形仍须同轨。
            rows.replaceAll { _,row -> row.copy(evidence=row.evidence.map { it.copy(paint=null) }) }
            palette = LocalPalette.EMPTY
            generation++
        }
        if (light != null) condition = light
        last = timeNs
        rows.entries.removeAll { timeNs-it.value.lastSeen > 4_000_000_000L }
        val readings = if (generation == requestVersion) observations.groupBy { it.key } else emptyMap()
        for ((key,kind) in kinds) {
            var row = rows[key]?.copy(kind=kind,lastSeen=timeNs) ?: NumberRow(key,kind,emptyList(),lastSeen=timeNs)
            val item = readings[key]?.singleOrNull()
            if (item != null && item.stamp <= timeNs && timeNs-item.stamp <= 500_000_000L &&
                (item.stamp == timeNs || key in visible) && item.association >= .43 &&
                item.stamp > (row.evidence.maxOfOrNull { it.stamp } ?: -1L)) {
                val evidence = row.evidence.toMutableList()
                val incoming = item.copy(paint=item.paint.takeIf { options.colors },
                    glyph=item.glyph.takeIf { options.digits })
                val same = evidence.indexOfFirst { !it.distinct(incoming) && it.glyph?.number == incoming.glyph?.number }
                if (same < 0) evidence += incoming
                else {
                    val old = evidence[same]
                    if (incoming.quality > old.quality+.015 ||
                        (incoming.glyph?.score ?: .0) > (old.glyph?.score ?: .0)+.01 ||
                        old.paint == null && incoming.paint != null) evidence[same] = incoming
                }
                if (evidence.size > 10) {
                    val weakest = evidence.minBy { it.quality+if (it.glyph?.number != null) 2 else 0 }
                    evidence.remove(weakest)
                }
                row = row.copy(evidence=evidence)
            }
            rows[key] = row
        }
        visible = kinds.keys.toSet()
        if (rows.size > 48) {
            val oldest = rows.values.filterNot { it.key in visible }.sortedBy { it.lastSeen }
            oldest.take(rows.size-48).forEach { rows.remove(it.key) }
        }
        val subjects = rows.values.toList()
        val next = LocalPalette.build(subjects,options)
        // 撤回立即生效。新样本下一帧起可帮助其他球，不能在加入的同一次推断里自证。
        val active = palette.retain(next)
        if (next != palette) generation++
        palette = next
        val snapshot = NumberSnapshot.create(timeNs,generation,subjects,visible,active,options)
        for ((key,choice) in snapshot.choices) {
            val number = choice.number.takeIf { choice.state == NumberState.INFERRED }
            rows[key] = rows.getValue(key).copy(lastInferred=number)
        }
        return snapshot
    }
}
