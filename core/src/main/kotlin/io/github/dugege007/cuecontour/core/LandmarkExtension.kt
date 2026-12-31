package io.github.dugege007.cuecontour.core

import kotlin.math.PI

/** 只允许补缺的静态定位细节。原有位、尺度和几何都不重写。 */
class LandmarkProposal internal constructor(
    val key: ScanKey, val base: TableMemory, val next: LandmarkSet, val added: Set<RailSite>,
)

class LandmarkExtension private constructor(
    private val reader: LandmarkReader, private val memory: TableMemory, private val direction: TableDirection,
    private val possible: Map<RailSite,RailTexture>, private val sectors: Int,
    private val angles: List<Double>, private val latest: Long,
) {
    private var checked = false

    /** 第三个方向先以原有部位复核同桌，再独立检查新增部位。保留前两次的特征，不用留出图训练。 */
    fun verify(view: LandmarkReader.View, nowNs: Long): LandmarkProposal? {
        if (checked || !reader.current(view,nowNs) || view.fit.camera.info.timestampNs <= latest ||
            angles.any { it.similar(view.direction) }) return null
        val old = requireNotNull(memory.marks)
        val held = view.cells.mapKeys { direction.site(it.key) }
        val common = old.cells.keys.intersect(held.keys)
        if (!LandmarkSet.dispersed(common)) return null
        checked = true
        if (common.any { (old.cells.getValue(it).compare(held.getValue(it)) ?: .0) < .875 }) return null
        val extra = possible.filter { (site,bits) ->
            held[site]?.let { (bits.compare(it) ?: .0) >= .875 } == true
        }
        if (extra.isEmpty()) return null
        return LandmarkProposal(reader.key,memory,LandmarkSet(old.surface,old.sectors or sectors,old.cells+extra),
            extra.keys.toSet())
    }

    companion object {
        fun prepare(
            match: RevisitResult, first: LandmarkReader.View, second: LandmarkReader.View, nowNs: Long,
        ): LandmarkExtension? {
            val reader = first.reader
            val memory = match.distinct ?: return null
            val old = memory.marks ?: return null
            val direction = match.direction ?: return null
            if (match.status != RevisitStatus.DISTINCT || direction.mirrored || match.key != reader.key ||
                reader.surface != old.surface) return null
            val combined = reader.combine(first,second,nowNs) ?: return null
            val aligned = combined.cells.mapKeys { direction.site(it.key) }
            val common = old.cells.keys.intersect(aligned.keys)
            if (!LandmarkSet.dispersed(common) ||
                common.any { (old.cells.getValue(it).compare(aligned.getValue(it)) ?: .0) < .875 }) return null
            val possible = aligned-old.cells.keys
            if (possible.isEmpty()) return null
            val s = combined.sectors
            val sectors = if (direction == TableDirection.SAME) s else ((s shl 8) and 0xffff) or (s ushr 8)
            return LandmarkExtension(reader,memory,direction,possible,sectors,listOf(first.direction,second.direction),
                second.fit.camera.info.timestampNs)
        }
    }
}
