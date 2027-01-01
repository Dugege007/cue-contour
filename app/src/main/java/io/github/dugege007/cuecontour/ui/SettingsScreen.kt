package io.github.dugege007.cuecontour.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.dugege007.cuecontour.R
import io.github.dugege007.cuecontour.core.PocketId
import io.github.dugege007.cuecontour.core.TableProfiles

@Composable
internal fun SettingsScreen(
    skin: Skin, select: (Skin) -> Unit,
    profile: TableProfiles, selectTable: (TableProfiles) -> Unit,
    back: () -> Unit,
    tools: () -> Unit,
    tables: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        TextButton(onClick = back) { Text(stringResource(R.string.back_home)) }
        Text(
            stringResource(R.string.settings),
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineMedium,
            color = colors.onSurface,
        )
        Text(
            stringResource(R.string.appearance),
            Modifier.padding(top = 12.dp),
            style = MaterialTheme.typography.titleMedium,
            color = colors.onSurface,
        )
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Skin.entries.forEach { option ->
                val selected = option == skin
                val palette = option.colors
                Surface(
                    color = palette.primaryContainer,
                    contentColor = palette.onPrimaryContainer,
                    shape = MaterialTheme.shapes.large,
                    border = if (selected) BorderStroke(1.dp, palette.primary) else null,
                ) {
                    Row(
                        Modifier.fillMaxWidth().selectable(
                            selected = selected,
                            role = Role.RadioButton,
                            onClick = { select(option) },
                        ).padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        EightBall(option, Modifier.size(56.dp))
                        Text(
                            stringResource(option.label),
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        RadioButton(
                            selected = selected,
                            onClick = null,
                            colors = RadioButtonDefaults.colors(
                                selectedColor = palette.primary,
                                unselectedColor = palette.onPrimaryContainer.copy(alpha = 0.65f),
                            ),
                        )
                    }
                }
            }
        }
        Text(
            stringResource(R.string.appearance_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
        )
        Text(
            stringResource(R.string.table_settings),
            Modifier.padding(top = 16.dp),
            style = MaterialTheme.typography.titleMedium,
            color = colors.onSurface,
        )
        TableSelector(profile, selectTable)
        TextButton(tables) { Text("我的球桌") }
        Text(
            stringResource(R.string.settings_description),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
        )
        RecordingSettings()
        OutlinedButton(tools,Modifier.fillMaxWidth()) { Text("开发者选项") }
        StripeSettings()
    }
}

@Composable
internal fun TableSelector(current: TableProfiles?, select: (TableProfiles) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (profile in TableProfiles.entries) {
            val selected = current == profile
            val spec = profile.table
            val corner = spec.pockets.getValue(PocketId.TOP_LEFT).openingMm.toInt()
            val middle = spec.pockets.getValue(PocketId.MIDDLE_LEFT).openingMm.toInt()
            Surface(
                color = colors.surface, shape = MaterialTheme.shapes.large,
                border = if (selected) BorderStroke(1.dp, colors.primary) else null,
            ) {
                Row(
                    Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = { select(profile) })
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(profile.title, style = MaterialTheme.typography.titleMedium)
                        Text(
                            "${spec.heightMm.toInt()} × ${spec.widthMm.toInt()} mm，角袋 $corner / 中袋 $middle",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(profile.source, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                    RadioButton(selected, null)
                }
            }
        }
    }
}
