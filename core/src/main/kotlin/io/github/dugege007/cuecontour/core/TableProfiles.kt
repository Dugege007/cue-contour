package io.github.dugege007.cuecontour.core

/** 标称尺寸与碰撞曲线是不同证据，两套配置都没有实桌反弹标定。 */
enum class TableProfiles(
    val title: String,
    val table: TableSpec,
    val source: String,
) {
    STUDY(
        "九尺 · 1260",
        nominal("study-1260-v1", 1260.0, 86.0),
        "九尺研究样本，袋宽为合成假设",
    ),
    HUACAI(
        "华彩 · 1270",
        nominal("huacai-1270-v1", 1270.0, 87.0),
        "中台协试行尺寸，袋肩为合成假设",
    );

    val geometry by lazy { TableGeometry(table, source) }

    companion object {
        fun find(revision: String?) = entries.firstOrNull { it.table.revision == revision }

        /** 相同名字不能替代配置指纹。未登记的台面只允许编辑。 */
        fun forTable(table: TableSpec) = find(table.revision)?.takeIf {
            val other = it.table
            table.widthMm == other.widthMm && table.heightMm == other.heightMm &&
                table.ballDiameterMm == other.ballDiameterMm && table.pockets == other.pockets
        }
    }
}

private fun nominal(revision: String, width: Double, middle: Double): TableSpec =
    TableSpec(
        width, 2540.0, 57.15,
        mapOf(
            PocketId.TOP_LEFT to Pocket(TablePoint(0.0, 0.0), 84.0),
            PocketId.TOP_RIGHT to Pocket(TablePoint(width, 0.0), 84.0),
            PocketId.MIDDLE_LEFT to Pocket(TablePoint(0.0, 1270.0), middle),
            PocketId.MIDDLE_RIGHT to Pocket(TablePoint(width, 1270.0), middle),
            PocketId.BOTTOM_LEFT to Pocket(TablePoint(0.0, 2540.0), 84.0),
            PocketId.BOTTOM_RIGHT to Pocket(TablePoint(width, 2540.0), 84.0),
        ),
        revision,
    )
