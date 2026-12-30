package io.github.dugege007.cuecontour.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import io.github.dugege007.cuecontour.R

private enum class Feature(
    @StringRes val title: Int,
    @StringRes val description: Int,
    @DrawableRes val icon: Int,
) {
    Scan(R.string.scan, R.string.scan_description, R.drawable.ic_scan),
    Manual(R.string.manual, R.string.manual_description, R.drawable.ic_manual),
    Confirm(R.string.confirm, R.string.confirm_description, R.drawable.ic_confirm),
    Analysis(R.string.analysis, R.string.analysis_description, R.drawable.ic_analysis),
    History(R.string.history, R.string.history_description, R.drawable.ic_history),
}

private const val SETTINGS = "settings"

@Composable
internal fun CueContourApp(skin: Skin, onSkinChange: (Skin) -> Unit) {
    val controller = rememberNavController()
    val currentSkin by rememberUpdatedState(skin)
    val changeSkin by rememberUpdatedState(onSkinChange)
    Box(
        Modifier.fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.TopCenter,
    ) {
        NavHost(
            navController = controller,
            startDestination = "home",
            modifier = Modifier.widthIn(max = 560.dp).fillMaxSize(),
        ) {
            composable("home") {
                Home(currentSkin) { route -> controller.navigate(route) { launchSingleTop = true } }
            }
            composable(SETTINGS) {
                SettingsScreen(currentSkin, changeSkin) {
                    controller.popBackStack("home", inclusive = false)
                }
            }
            Feature.entries.forEach { feature ->
                composable(feature.name) {
                    FeatureInfo(feature) { controller.popBackStack("home", inclusive = false) }
                }
            }
        }
    }
}

@Composable
private fun Home(skin: Skin, open: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.app_name),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = colors.onSurface,
            )
            TextButton(onClick = { open(SETTINGS) }) {
                Icon(painterResource(R.drawable.ic_settings), contentDescription = null, Modifier.size(18.dp))
                Text(stringResource(R.string.settings), Modifier.padding(start = 8.dp))
            }
        }
        Spacer(Modifier.height(12.dp))
        TrainingBanner(skin)
        Text(
            stringResource(R.string.preview_hint),
            modifier = Modifier.padding(vertical = 20.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
        )
        Surface(shape = MaterialTheme.shapes.large) {
            Column {
                Feature.entries.forEachIndexed { index, feature ->
                    if (index > 0) HorizontalDivider(Modifier.padding(start = 56.dp))
                    ListItem(
                        modifier = Modifier.clickable(role = Role.Button) { open(feature.name) },
                        headlineContent = { Text(stringResource(feature.title)) },
                        leadingContent = {
                            Icon(painterResource(feature.icon), contentDescription = null, tint = colors.primary)
                        },
                        trailingContent = {
                            Icon(painterResource(R.drawable.ic_chevron), contentDescription = null)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun TrainingBanner(skin: Skin) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = colors.primaryContainer,
        contentColor = colors.onPrimaryContainer,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(vertical = 20.dp)) {
                Text(
                    stringResource(R.string.home_title),
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    stringResource(R.string.home_subtitle),
                    Modifier.padding(top = 4.dp),
                    color = if (skin == Skin.Graphite) colors.onSurfaceVariant else colors.onPrimaryContainer,
                )
                Text(
                    stringResource(R.string.preview),
                    modifier = Modifier.padding(top = 16.dp),
                    style = MaterialTheme.typography.labelLarge,
                    color = if (skin == Skin.Graphite) colors.onSurfaceVariant else colors.primary,
                )
            }
            Box(Modifier.size(120.dp), contentAlignment = Alignment.Center) {
                if (skin == Skin.Felt) {
                    Box(Modifier.align(Alignment.TopStart).size(44.dp).background(colors.onSurface, CircleShape))
                }
                EightBall(skin, Modifier.size(108.dp))
            }
        }
    }
}

@Composable
internal fun EightBall(skin: Skin, modifier: Modifier) {
    Icon(
        painterResource(R.drawable.ic_eight_mono),
        contentDescription = null,
        tint = skin.colors.primary,
        modifier = modifier.drawBehind {
            val finish = if (skin == Skin.Graphite) {
                Brush.radialGradient(
                    0f to Color(0xFF84858A),
                    0.24f to Color(0xFF3B3C41),
                    0.66f to Color(0xFF080809),
                    0.86f to Color.Black,
                    1f to Color(0xFF27282C),
                    center = Offset(size.width * 0.32f, size.height * 0.18f),
                    radius = size.width * 0.88f,
                )
            } else {
                Brush.verticalGradient(listOf(Color(0xFF263937), Color(0xFF040B0B)))
            }
            drawCircle(finish)
        },
    )
}

@Composable
private fun FeatureInfo(feature: Feature, back: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        TextButton(onClick = back) { Text(stringResource(R.string.back_home)) }
        Icon(painterResource(feature.icon), contentDescription = null, Modifier.size(36.dp), tint = colors.primary)
        Text(
            stringResource(feature.title),
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineMedium,
            color = colors.onSurface,
        )
        Text(stringResource(R.string.unavailable), color = colors.primary)
        Text(stringResource(feature.description), color = colors.onSurfaceVariant)
    }
}
