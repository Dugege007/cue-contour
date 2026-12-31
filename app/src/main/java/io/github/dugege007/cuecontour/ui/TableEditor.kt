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

internal fun Double.mmText() = if (this == toInt().toDouble()) toInt().toString() else toString()

/** 只有明确改过的参数标为人工指定，并锁定该值。其它部件的来源和缺测状态保持不变。 */
internal fun TableShape.manualSize(widthMm: Double, lengthMm: Double, diameterMm: Double?): TableShape {
    fun set(old: Dimension?, mm: Double) = if (old != null && old.mm == mm) old else Dimension(
        mm, Evidence.MANUAL, "manual", locked = true, revision = (old?.revision ?: 0) + 1,
    )
    return TableShape(set(width, widthMm), set(length, lengthMm), diameterMm?.let { set(ball, it) }, rails,
        slate.takeIf { width.mm == widthMm && length.mm == lengthMm })
}

@Composable
internal fun TableEditor(
    original: TableShape, originalName: String?, busy: Boolean, error: String?,
    dismiss: () -> Unit, save: (String, TableShape) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(originalName.orEmpty()) }
    var width by rememberSaveable { mutableStateOf(original.width.mm.mmText()) }
    var length by rememberSaveable { mutableStateOf(original.length.mm.mmText()) }
    var diameter by rememberSaveable { mutableStateOf(original.ball?.mm?.mmText().orEmpty()) }
    fun String.number() = replace(',', '.').toDoubleOrNull()
    val values = remember(original, width, length, diameter) {
        runCatching {
            val ball = if (diameter.isBlank() && original.ball == null) null else requireNotNull(diameter.number())
            original.manualSize(requireNotNull(width.number()), requireNotNull(length.number()), ball)
        }.getOrNull()
    }
    val changed = name.trim() != originalName || values?.width != original.width ||
        values.length != original.length || values.ball != original.ball
    val live = name.isNotBlank() && values != null && changed && !busy
    @Composable
    fun field(title: String, text: String, tag: String, update: (String) -> Unit) {
        OutlinedTextField(
            value = text, onValueChange = { if (it.length <= 12 && it.all { ch -> ch.isDigit() || ch in ".," }) update(it) },
            singleLine = true, label = { Text(title) }, modifier = Modifier.fillMaxWidth().testTag(tag),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), enabled = !busy,
        )
    }
    AlertDialog(
        onDismissRequest = { if (!busy) dismiss() },
        title = { Text(if (originalName == null) "记住这张桌" else "修改球桌") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("只在本机保存名称和尺寸，供下次手动选择。不保存照片、球位或定位特征。")
                OutlinedTextField(
                    name, { if (it.length <= 32 && it.none { ch -> ch.isISOControl() }) name = it },
                    label = { Text("球桌名称") }, placeholder = { Text("例如 3 号桌") },
                    modifier = Modifier.fillMaxWidth().testTag("tableName"), singleLine = true, enabled = !busy,
                )
                field("内沿宽 · mm", width, "tableWidth") { width = it }
                field("内沿长 · mm", length, "tableLength") { length = it }
                field("球径 · mm", diameter, "ballDiameter") { diameter = it }
                if (values == null) {
                    Text("请核对宽 900–2000、长 1800–4000、长宽比 1.7–2.3 和球径 40–70 mm。",
                        color = MaterialTheme.colorScheme.error)
                } else {
                    if (changed) DimensionChanges(original,values)
                    Text("修改过的尺寸将手动锁定。袋肩沿用原依据，未实测的桌型不提供实拍球路。",
                        style = MaterialTheme.typography.bodySmall)
                }
                if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton({ save(name.trim(), requireNotNull(values)) }, enabled = live) {
                Text(if (originalName == null) "保存到本机" else "保存新版本")
            }
        },
        dismissButton = { TextButton(dismiss, enabled = !busy) { Text("取消") } },
    )
}
