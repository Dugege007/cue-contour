package io.github.dugege007.cuecontour.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 都是练习生成器的输入。预设不内置答案，也不会改动球路评分。 */
internal enum class Drill(val seed: Int, val title: String, val hint: String) {
    STRAIGHT(102, "近直球", "看两球几乎完全重叠时，切角和厚度各是多少。"),
    HALF(123, "半球切", "先看全色，点「瞄准示意」观察约一半的重叠。"),
    THIN(114, "薄球", "目标球只和假想母球边缘重叠，注意薄球容错。"),
    OBSTACLE(103, "看障碍", "比较全色里能直进、只能碰到和完全被挡的球。"),
    CONTACT(178, "无直进", "全色能先碰到。切到花色，对照直进路线。"),
    BLOCKED(228, "全被挡", "全色都被挡住。点一颗花色球换组试试。"),
    BANK(1506, "白球碰库", "看全色，沿白球走位线观察碰库后的反射方向。"),
    SCRATCH(12359, "防自落", "看全色，比较定杆和自然滚动时右中袋的风险。"),
}

@Composable
internal fun DrillPicker(value: String, count: Int, select: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val active = Drill.entries.firstOrNull { it.seed == value.toIntOrNull() && count == 3 }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("练习示例", style = MaterialTheme.typography.titleSmall, color = colors.onSurface)
        for (examples in Drill.entries.chunked(3)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (example in examples) {
                    val chosen = example == active
                    Surface(
                        selected = chosen, onClick = { select(example.seed) },
                        shape = RoundedCornerShape(12.dp),
                        color = if (chosen) colors.primary else colors.surface,
                        border = if (chosen) null else BorderStroke(1.dp, colors.outline),
                        contentColor = if (chosen) colors.onPrimary else colors.onSurface,
                        modifier = Modifier.weight(1f),
                    ) {
                        Box(Modifier.heightIn(min = 46.dp).padding(horizontal = 2.dp), contentAlignment = Alignment.Center) {
                            Text(example.title, fontSize = 13.sp)
                        }
                    }
                }
            }
        }
        Text(active?.hint ?: "每个示例默认每组 3 颗。选好后点「生成球局」。",
            color = colors.onSurfaceVariant, fontSize = 13.sp, lineHeight = 18.sp)
    }
}
