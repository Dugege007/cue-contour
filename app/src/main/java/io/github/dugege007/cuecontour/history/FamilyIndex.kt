package io.github.dugege007.cuecontour.history

import io.github.dugege007.cuecontour.core.*
import org.json.JSONObject

/** 每次切换都轮换授权号。关闭后再开启，先前各桌的选择不复活。 */
internal data class FamilyConsent(
    val token: String? = null, val enabled: Boolean = false, val unreadable: Boolean = false,
) {
    init { require((token?.validId() ?: !enabled) && (!unreadable || !enabled)) }
}

internal fun TableFamily.encodeFamily() = JSONObject().put("v",1).put("mount",mount.name)
    .put("datum",datum.name).put("width",widthMm).put("corner",cornerMm).put("side",middleMm)
    .put("radius",radiusMm).put("height",noseMm)

internal fun JSONObject.familyKey(): TableFamily {
    require(get("v") == 1)
    return TableFamily(RailMount.valueOf(getString("mount")),NoseDatum.valueOf(getString("datum")),
        get("width") as Int,get("corner") as Int,get("side") as Int,get("radius") as Int,get("height") as Int)
}

internal fun ArchivedTable.reviewedDesk(consent: FamilyConsent, granting: Boolean = false): FamilyDesk? {
    if (!consent.enabled || !granting && head.familyToken != consent.token || head.condition != TableChange.NONE)
        return null
    return FamilyDesk.reviewed(true,current.family,TableMemory(head.id,head.version,current.shape,current.landmarks),
        current.evidence.parts.values)
}

internal data class FamilyCounts(val enrolled: Int, val separate: Int, val isolated: Int, val ready: Int)

/** 只在本次已核准的目录中持有聚合。目录失效后不能预览、复用或补发先前审核结果。 */
internal class FamilyIndex(
    val consent: FamilyConsent, entries: List<ArchivedTable>, complete: Boolean,
    private val current: () -> Boolean,
) {
    private val enrolled = entries.filter { consent.enabled && it.head.familyToken == consent.token }
    private val desks = if (complete) enrolled.mapNotNull { it.reviewedDesk(consent) } else emptyList()
    private val pool = if (consent.enabled && complete && desks.size == enrolled.size)
        FamilyPool.build(newId(),desks) else null
    private var approved: CheckedFamily? = null

    fun participating(entry: ArchivedTable): Boolean =
        current() && consent.enabled && entry.head.familyToken == consent.token

    fun counts(): FamilyCounts? {
        if (!current() || pool == null) return null
        return FamilyCounts(enrolled.size,pool.count,pool.isolated,
            if (pool.issues.isEmpty()) pool.groups.size else 0)
    }

    /** 受控离线对照以当前已选桌号映射试验分区。任何写入都会作废此处的切换权。 */
    fun compare(split: FamilySplit): FamilyDecision? {
        if (!current() || pool == null) return null
        val result = FamilyComparison.evaluate(pool,split,approved)
        if (!current()) return null
        approved = result.selected
        return result.decision
    }

    fun verified(group: TableFamily): FamilyPrior? =
        if (current() && consent.enabled) approved?.reference(group) else null
}
