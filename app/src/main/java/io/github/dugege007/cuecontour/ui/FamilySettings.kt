package io.github.dugege007.cuecontour.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.dugege007.cuecontour.history.*

@Composable
private fun LocalChoice(
    title: String, label: String, tag: String, checked: Boolean,
    busy: Boolean, changed: (Boolean) -> Unit,
) {
    Surface(shape=MaterialTheme.shapes.large,color=MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                Text(title,Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
                Switch(checked,changed,Modifier.testTag(tag),enabled=!busy)
            }
            Text(label,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun FamilySettings(index: FamilyIndex, busy: Boolean, changed: (Boolean) -> Unit) {
    val consent = index.consent
    val hint = when {
        consent.unreadable -> "无法读取授权，已停用同型参考并保留原文件。"
        consent.enabled -> "在球桌详情逐张授权。关闭后停止统计，重新开启需逐张重选。"
        else -> "只在本机汇总已授权、独立复核的尺寸。可辅助新桌初扫。不会上传或修改已存球桌。"
    }
    LocalChoice("使用本机同型经验",hint,"familyOptIn",consent.enabled,busy || consent.unreadable,changed)
    if (!consent.enabled) return
    val counts = index.counts()
    val state = when {
        counts == null -> "档案不完整或已变化，暂停统计。"
        counts.enrolled == 0 -> "尚未选择球桌。手动档案和模板不参与。"
        else -> "已选 ${counts.enrolled} 张 · 独立 ${counts.separate} 张 · 隔离 ${counts.isolated} 张\n" +
            "可做独立对照的结构组 ${counts.ready} 个。"
    }
    Text(state,modifier=Modifier.testTag("familyCounts"),style=MaterialTheme.typography.bodyMedium)
    Text("同型初扫仍在验证，手机取景继续用通用初值。",style=MaterialTheme.typography.bodySmall)
}

@Composable
internal fun ContributionSetting(
    entry: ArchivedTable, index: FamilyIndex, busy: Boolean, changed: (Boolean) -> Unit,
) {
    val active = index.participating(entry)
    val eligible = entry.current.family != null && entry.current.evidence.parts.isNotEmpty()
    if (!eligible && !active) {
        Text("这张桌缺少装配依据或独立复核，不参与同型统计。",style=MaterialTheme.typography.bodySmall)
        return
    }
    LocalChoice("允许当前版参与统计",
        "仅使用已复核的袋肩尺寸。定位细节只用于本机去重。修改、撤回版本或忘记后停止贡献。",
        "contributeDesk",active,busy,changed)
}
