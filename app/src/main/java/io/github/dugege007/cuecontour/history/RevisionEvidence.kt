package io.github.dugege007.cuecontour.history

import io.github.dugege007.cuecontour.core.*
import org.json.JSONArray
import org.json.JSONObject

/** 每个袋肩至多一份当前有效的测量摘要。撤回时随对应修订一起恢复。 */
internal class RevisionEvidence(
    parts: Map<ShoulderSite,ShoulderComparison> = emptyMap(),
    val latest: ShoulderSite? = null, val addedSites: Int = 0,
) {
    val parts = parts.toMap()
    init {
        require(parts.all { it.key == it.value.coverage.site })
        require(latest == null || latest in parts)
        require(addedSites in 0..12 && (addedSites == 0 || latest == null))
    }

    fun check(shape: TableShape, landmarks: LandmarkSet?) {
        if (addedSites > 0) require((landmarks?.cells?.size ?: 0) >= 6+addedSites)
        for ((site,summary) in parts) {
            val jaw = requireNotNull(site.jaw(shape))
            require(shape.identifiable())
            require(listOf(jaw.radius,jaw.tangent).any { d ->
                d.source == Evidence.FIT && d.reference == "shoulder-trace" &&
                    d.views == summary.views && d.errorMm?.let { it <= 1 } == true
            })
        }
    }

    fun encode(): JSONObject = JSONObject().put("v",1).put("added",addedSites).put("parts",JSONArray().also { list ->
        for ((site,p) in parts) list.put(JSONObject()
            .put("rail",site.rail.name).put("start",site.start).put("last",latest == site)
            .put("directions",p.coverage.sectors).put("views",p.views).put("noise",p.noiseMm)
            .put("before",p.before.toArray()).put("after",p.after.toArray()))
    })

    private fun ShapeErrors.toArray() = JSONArray().put(p95Mm).put(maxMm).put(neighbourMm)
        .put(registrationPx).put(ballMm)

    companion object {
        fun read(data: JSONObject): RevisionEvidence {
            require(data.get("v") == 1)
            val list = data.getJSONArray("parts")
            require(list.length() <= 12)
            val parts = mutableMapOf<ShoulderSite,ShoulderComparison>()
            var latest: ShoulderSite? = null
            fun score(values: JSONArray): ShapeErrors {
                require(values.length() == 5)
                return ShapeErrors(values.getDouble(0),values.getDouble(1),values.getDouble(2),
                    values.getDouble(3),values.getDouble(4))
            }
            for (i in 0 until list.length()) {
                val p = list.getJSONObject(i)
                val site = ShoulderSite(RailId.valueOf(p.getString("rail")),p.get("start") as Boolean)
                require(site !in parts)
                if (p.get("last") as Boolean) {
                    require(latest == null)
                    latest = site
                }
                parts[site] = ShoulderComparison(ShoulderCoverage(site,p.get("directions") as Int),
                    p.get("views") as Int,p.getDouble("noise"),score(p.getJSONArray("before")),
                    score(p.getJSONArray("after")))
            }
            return RevisionEvidence(parts,latest,data.get("added") as Int)
        }
    }
}

/** 待复核对象只在当前会话持有。身份、档案代次、取景有效期在入库前都要复验。 */
internal class TableUpdate private constructor(
    val base: ArchivedTable, val next: TableShape, val marks: LandmarkSet?,
    val evidence: RevisionEvidence, val active: () -> Boolean,
) {
    val critical get() = evidence.latest != null

    companion object {
        private fun same(entry: ArchivedTable, identity: TableMemory) = entry.head.id == identity.id &&
            entry.head.version == identity.revision && entry.current.shape === identity.shape

        fun measured(entry: ArchivedTable, proposal: ShoulderProposal, active: () -> Boolean): TableUpdate {
            require(same(entry,proposal.base))
            val part = proposal.summary
            val site = part.coverage.site
            val old = requireNotNull(site.jaw(entry.current.shape))
            require(!old.radius.locked && !old.tangent.locked)
            val records = entry.current.evidence.parts + (site to part)
            // 本次只改袋肩截面。扶手带的坐标与取样平面未改，定位仍须下一局独立复核。
            return TableUpdate(entry,proposal.next,entry.current.landmarks,RevisionEvidence(records,site),active)
        }

        fun details(entry: ArchivedTable, proposal: LandmarkProposal, active: () -> Boolean): TableUpdate {
            require(same(entry,proposal.base) && proposal.added.isNotEmpty())
            val old = requireNotNull(entry.current.landmarks)
            require(old.surface == proposal.next.surface &&
                old.cells.all { proposal.next.cells[it.key] == it.value } &&
                proposal.next.cells.keys-old.cells.keys == proposal.added)
            return TableUpdate(entry,entry.current.shape,proposal.next,
                RevisionEvidence(entry.current.evidence.parts,addedSites=proposal.added.size),active)
        }
    }
}
