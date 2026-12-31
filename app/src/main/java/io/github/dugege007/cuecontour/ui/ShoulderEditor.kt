package io.github.dugege007.cuecontour.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.dugege007.cuecontour.core.*

private fun ShoulderSite.manual(shape: TableShape, tangent: String, radius: String): TableShape? = runCatching {
    val old = jaw(shape)
    fun field(input: String, d: Dimension?): Dimension {
        if (d != null && input == d.mm.measureLabel()) return d
        val n = input.replace(',','.').toDouble()
        return if (d != null && d.mm == n) d
            else Dimension(n,Evidence.MANUAL,"manual",locked=true,revision=(d?.revision ?: 0)+1)
    }
    val next = Shoulder(field(tangent,old?.tangent),field(radius,old?.radius))
    val result = withJaw(shape,next)
    val other = neighbour.jaw(shape)
    if (other != null) {
        val r = next.radius.mm+other.radius.mm
        val total = next.tangent.mm+other.tangent.mm
        val middle = pocket == PocketId.MIDDLE_LEFT || pocket == PocketId.MIDDLE_RIGHT
        val width = if (middle) total-r else (total+r)/kotlin.math.sqrt(2.0)-r
        require(width > (shape.ball?.mm ?: 0.0) && width <= 150)
    }
    result
}.getOrNull()

@Composable
internal fun ShoulderEditor(
    original: TableShape, busy: Boolean, error: String?, close: () -> Unit, save: (TableShape) -> Unit,
) {
    var pocket by rememberSaveable { mutableStateOf(PocketId.MIDDLE_RIGHT) }
    var start by rememberSaveable { mutableStateOf(false) }
    val site = ShoulderSite(RailId.entries.single { (if (start) it.from else it.to) == pocket },start)
    val origin = site.jaw(original)
    var tangent by rememberSaveable(site) { mutableStateOf(origin?.tangent?.mm?.measureLabel().orEmpty()) }
    var radius by rememberSaveable(site) { mutableStateOf(origin?.radius?.mm?.measureLabel().orEmpty()) }
    var review by rememberSaveable(site) { mutableStateOf(false) }
    val candidate = remember(original,site,tangent,radius) { site.manual(original,tangent,radius) }
    val changed = candidate != null && site.jaw(candidate) != origin
    if (review && candidate != null && changed) {
        RevisionPanel(original,candidate,null,busy,error,{ review=false },{ save(candidate) })
        return
    }
    @Composable
    fun input(label: String, tag: String, text: String, update: (String) -> Unit) {
        OutlinedTextField(text,{ if (it.length <= 8 && it.all { c -> c.isDigit() || c in ".," }) update(it) },
            Modifier.fillMaxWidth().testTag(tag),label={ Text(label) },singleLine=true,
            keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal))
    }
    AlertDialog(
        onDismissRequest=close,
        title={ Text("校对一侧袋肩") },
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                Text("沿竖向球桌选择袋口，再选相邻的一段库。换部位会重置未保存的输入。",
                    style=MaterialTheme.typography.bodySmall)
                for (pair in PocketId.entries.chunked(2)) {
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                        for (p in pair) FilterChip(p == pocket,{ pocket=p },{ Text(p.label) },Modifier.weight(1f))
                    }
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    for (side in listOf(false,true)) {
                        val id = RailId.entries.single { (if (side) it.from else it.to) == pocket }
                        FilterChip(start == side,{ start=side },{ Text("${id.label}侧") },Modifier.weight(1f))
                    }
                }
                Text("圆弧从直库相切处开始。切点距从袋口内沿基准点沿这段库量至相切处。仅适用于四分之一圆肩。",
                    style=MaterialTheme.typography.bodySmall)
                input("切点距 · mm","jawTangent",tangent) { tangent=it }
                input("圆弧半径 · mm","jawRadius",radius) { radius=it }
                when {
                    site.rail !in original.rails -> Text("这段库缺少高度和基准，请先复测。")
                    candidate == null -> Text("请核对半径 5–70 mm、切点距减半径 12–95 mm，袋口应大于球径且不超过 150 mm。",
                        color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
                    changed -> DimensionChanges(original,candidate)
                    else -> Text("仅修改有独立依据的数值，另一侧保持原样。",style=MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton={ TextButton({ review=true },enabled=changed && !busy) { Text("复核变化") } },
        dismissButton={ TextButton(close,enabled=!busy) { Text("取消") } },
    )
}
