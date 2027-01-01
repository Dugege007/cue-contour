package io.github.dugege007.cuecontour.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.dugege007.cuecontour.R
import io.github.dugege007.cuecontour.core.TableProfiles
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController

private const val SETTINGS = "settings"
private const val PRACTICE = "practice"
private const val SCAN = "scan"
private const val HISTORY = "history"
private const val TABLES = "tables"

@Composable
internal fun CueContourApp(
    skin: Skin,
    profile: TableProfiles,
    onSkinChange: (Skin) -> Unit,
    onProfileChange: (TableProfiles) -> Unit,
) {
    val controller = rememberNavController()
    val currentSkin by rememberUpdatedState(skin)
    val changeSkin by rememberUpdatedState(onSkinChange)
    val currentProfile by rememberUpdatedState(profile)
    val changeProfile by rememberUpdatedState(onProfileChange)
    val home = { controller.popBackStack("home", inclusive = false); Unit }
    Box(
        Modifier.fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.TopCenter,
    ) {
        NavHost(controller, startDestination = "home", modifier = Modifier.fillMaxSize()) {
            composable("home") {
                Home(currentSkin) { route -> controller.navigate(route) { launchSingleTop = true } }
            }
            composable(SETTINGS) {
                SettingsScreen(currentSkin, changeSkin, currentProfile, changeProfile, home,
                    tools={ controller.navigate("capture-tools") }) {
                    controller.navigate(TABLES) { launchSingleTop = true }
                }
            }
            composable("capture-tools") {
                CaptureTools({ controller.popBackStack() },{ controller.navigate("capture-scan") },
                    { controller.navigate("capture-records") })
            }
            composable("capture-records") { ExportScreen({ controller.popBackStack() },developer=true) }
            composable("capture-scan") {
                ScanScreen(currentProfile,{ controller.popBackStack() },fullData=true)
            }
            composable(TABLES) { TableShelf(currentProfile, back = { controller.popBackStack() }) }
            composable(PRACTICE) { PracticeScreen(currentProfile, home) }
            composable(SCAN) { ScanScreen(currentProfile, home) }
            composable(HISTORY) { HistoryScreen(home) }
        }
    }
}

@Composable
private fun Home(skin: Skin, open: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val wide = maxWidth >= 440.dp && maxWidth > maxHeight
        val compact = if (wide) maxHeight < 370.dp || maxWidth < 660.dp else maxHeight < 670.dp || maxWidth < 360.dp
        val bannerHeight = if (compact) {
            if (wide) 178.dp else (maxHeight * .28f).coerceIn(124.dp, 190.dp)
        } else (maxHeight * 0.39f).coerceIn(210.dp, 390.dp)
        Column(
            Modifier.widthIn(max = if (wide) 980.dp else 560.dp)
                .fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = if (compact) 14.dp else 22.dp, vertical = if (compact) 4.dp else 12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.app_name),
                    Modifier.weight(1f),
                    fontSize = 24.sp, letterSpacing = (-0.8).sp, fontWeight = FontWeight.Bold,
                )
                IconButton(onClick = { open(SETTINGS) }) {
                    Icon(painterResource(R.drawable.ic_settings), stringResource(R.string.settings))
                }
            }
            Spacer(Modifier.height(if (compact) 8.dp else 16.dp))
            if (wide) {
                Row(horizontalArrangement = Arrangement.spacedBy(if (compact) 12.dp else 24.dp), verticalAlignment = Alignment.CenterVertically) {
                    TrainingBanner(skin, Modifier.weight(1f).height(if (compact) bannerHeight else 248.dp), compact)
                    HomeActions(open, Modifier.weight(1f), compact)
                }
            } else {
                TrainingBanner(skin, Modifier.fillMaxWidth().height(bannerHeight), compact)
                Spacer(Modifier.height(if (compact) 14.dp else 24.dp))
                HomeActions(open, Modifier.fillMaxWidth(), compact)
            }
            Text(
                "仅供训练使用，请遵守比赛规则",
                Modifier.align(Alignment.CenterHorizontally).padding(vertical = if (compact) 10.dp else 24.dp),
                color = colors.onSurfaceVariant, fontSize = 12.sp,
            )
        }
    }
}

@Composable
private fun HomeActions(open: (String) -> Unit, modifier: Modifier, compact: Boolean) {
    val colors = MaterialTheme.colorScheme
    Column(modifier, verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp)) {
        @Composable
        fun action(title: Int, caption: String, icon: Int, route: String) {
            val primary = route == SCAN
            Surface(
                onClick = { open(route) },
                shape = RoundedCornerShape(20.dp),
                color = if (primary) colors.primary else colors.surface,
            ) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(
                        horizontal = if (compact) 12.dp else 20.dp, vertical = if (compact) 9.dp else 16.dp,
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (compact) 12.dp else 18.dp),
                ) {
                    Icon(painterResource(icon), null, Modifier.size(26.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(title), fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                        if (!compact) Text(caption, fontSize = 12.sp, color = LocalContentColor.current.copy(alpha = 0.71f))
                    }
                    Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(18.dp))
                }
            }
        }
        action(R.string.scan, "自动对齐与照片核球", R.drawable.ic_scan, SCAN)
        action(R.string.practice, "生成一局，随时练习", R.drawable.ic_manual, PRACTICE)
        action(R.string.history, "回看球局和录像", R.drawable.ic_history, HISTORY)
    }
}

@Composable
private fun TrainingBanner(skin: Skin, modifier: Modifier, compact: Boolean) {
    val colors = MaterialTheme.colorScheme
    val felt = skin == Skin.Felt
    Box(
        modifier.clip(RoundedCornerShape(26.dp)).background(
            Brush.linearGradient(
                listOf(colors.primaryContainer, if (felt) Color(0xFF0C3227) else Color(0xFF0C0D0F)),
            ),
        ),
    ) {
        Canvas(Modifier.matchParentSize()) {
            val focal = Offset(size.width * 0.83f, size.height * 0.46f)
            val radius = minOf(size.minDimension * 0.4f, size.width * if (compact) .235f else .4f)
            val ink = colors.primary.copy(alpha = 0.18f)
            drawCircle(Brush.radialGradient(listOf(ink, Color.Transparent), focal, radius * 1.6f), radius * 1.6f, focal)
            for (i in 1..3) drawCircle(ink, radius * (1f + 0.175f * i), focal, style = Stroke(1.dp.toPx()))
            drawLine(ink, focal - Offset(size.width, -size.height * 0.75f), focal, 1.dp.toPx())
            for (i in -5..5) {
                val x = size.width * 0.38f + i * size.width * 0.026f
                drawLine(ink, Offset(x, 0f), Offset(x, if (i == 0) 15.dp.toPx() else 6.dp.toPx()), 1.dp.toPx())
            }
            drawCircle(Color.Black.copy(alpha = .45f), radius, focal + Offset(0f, radius * .08f))
            drawCircle(
                Brush.radialGradient(
                    0f to Color(0xFF82888F), .3f to Color(0xFF303339), .7f to Color(0xFF030405),
                    .91f to Color(0xFF0E0F11), 1f to Color(0xFF45484F),
                    center = focal - Offset(radius * .35f, radius * .53f), radius = radius * 1.64f,
                ),
                radius, focal,
            )
            drawCircle(ink, radius, focal, style = Stroke(1.dp.toPx()))
            val label = focal - Offset(radius * .2f, radius * .12f)
            drawCircle(Color(0xFFE6E7E8), radius * .43f, label)
            rotate(24f, label) {
                for (i in listOf(-1, 1)) {
                    drawCircle(
                        Color(0xFF161619), radius * if (i < 0) .109f else .126f,
                        label + Offset(0f, radius * .114f * i), style = Stroke(radius * .07f),
                    )
                }
            }
            drawArc(
                Color.White.copy(.35f), 213f, 56f, false, focal - Offset(radius, radius) * .86f,
                Size(radius * 1.72f, radius * 1.72f), style = Stroke(radius * .037f, cap = StrokeCap.Round),
            )
        }
        Column(Modifier.align(Alignment.CenterStart).padding(horizontal = if (compact) 12.dp else 20.dp)) {
            Text(if (compact) "TRAINING" else "TRAINING   /   08", letterSpacing = 1.2.sp, fontSize = if (compact) 10.sp else 11.sp, color = colors.primary)
            Spacer(Modifier.height(9.dp))
            Text(
                stringResource(R.string.home_title),
                Modifier.semantics { heading() },
                fontWeight = FontWeight.Bold, fontSize = if (compact) 21.sp else 29.sp,
            )
            Text(if (compact) "辅助训练" else "九尺台  ·  辅助训练", fontSize = if (compact) 12.sp else 13.sp, color = colors.onPrimaryContainer.copy(.76f))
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
