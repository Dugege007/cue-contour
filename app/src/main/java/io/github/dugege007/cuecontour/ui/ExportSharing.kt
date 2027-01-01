package io.github.dugege007.cuecontour.ui

import io.github.dugege007.cuecontour.history.SavedExport
import io.github.dugege007.cuecontour.sharing.ShareAttachment
import io.github.dugege007.cuecontour.sharing.ShareReview

/** 分包归属来自导出回执，和当前录像选择、剩余待导出队列无关。 */
internal class ExportSharing(completed: List<SavedExport>, single: SavedExport? = null) {
    private val results = completed.toList()
    private val total = results.first().part?.count ?: 1
    private val items = results.map {
        ShareAttachment(it.uri, it.name, it.mime, it.bytes)
    }
    val review = ShareReview(items, single?.let { setOf(it.uri) } ?: items.map { it.uri }.toSet())
    val labels = results.associate { saved ->
        val part = saved.part
        val label = when {
            part != null -> "第 ${part.index} / ${part.count} 包"
            saved.mime == "application/zip" -> "采集包"
            saved.includeAr -> "AR 成片"
            else -> "原画"
        }
        saved.uri to (label + if (saved.sound) " · 含声音" else " · 无声")
    }

    fun summary() = buildString {
        val chosen = results.filter { it.uri in review.selected }
        if (total > 1) {
            append("已导出 ${results.size} / $total 包。")
            val present = results.mapNotNull { it.part?.index }.toSet()
            val selected = chosen.mapNotNull { it.part?.index }.toSet()
            fun missing(indices: Collection<Int>, reason: String) {
                if (indices.isNotEmpty()) append("第 ${indices.joinToString("、")} 包$reason。")
            }
            missing(present - selected, "未选")
            missing((1..total).filterNot { it in present }, "未完成")
            if (selected.size != total) append("复算整组需要全部 $total 包。")
        }
        if (chosen.isEmpty()) append("请勾选要分享的文件。")
        else if (chosen.first().mime == "application/zip") {
            val rawOnly = chosen.sumOf { it.rawOnly }
            if (rawOnly > 0) append("其中 $rawOnly 段资料残缺，仅保留原画。")
            append("采集包可能含现场画面和传感器资料，请核对接收人。")
        } else append("仅分享导出的视频，不附加采集包。")
    }
}
