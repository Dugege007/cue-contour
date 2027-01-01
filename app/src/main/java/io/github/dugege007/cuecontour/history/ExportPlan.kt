package io.github.dugege007.cuecontour.history

/** 每包都能独立解包。组号只用于对照同一次选择，重试时不能更换片段或选项。 */
internal data class ExportPart(val group: String, val index: Int, val count: Int, val clips: Int) {
    init { require(group.validId() && count in 2..clips && index in 1..count) }
    val suffix get() = group.take(12)+"_"+index.toString().padStart(3,'0')+"of"+count.toString().padStart(3,'0')
}

/** 使用未压缩源文件和成片估值。超过目标的单段独立保存，不切开时间轴或丢弃侧录文件。 */
internal class ExportPlan(
    val source: ExportSelection, exporter: ClipExport, targetBytes: Long = 1_800L*1024*1024,
) {
    val parts: List<ExportSelection>
    val estimated: Long
    val largeSingle: Boolean

    init {
        require(targetBytes > 0 && source.part == null)
        val sizes = source.clips.map { exporter.estimate(source.copy(clips=listOf(it))) }
        estimated = sizes.sum()
        largeSingle = sizes.any { it > targetBytes }
        val groups = buildList<List<Clip>> {
            var first = 0
            var bytes = 0L
            for ((i,length) in sizes.withIndex()) {
                if (i > first && (length > targetBytes-bytes || i-first == 4096)) {
                    add(source.clips.subList(first,i).toList())
                    first = i
                    bytes = 0L
                }
                bytes += length
            }
            add(source.clips.drop(first))
        }
        parts = if (groups.size == 1) listOf(source) else groups.mapIndexed { n,clips ->
            source.copy(clips=clips,part=ExportPart(source.exportId,n+1,groups.size,source.clips.size))
        }
    }
}
