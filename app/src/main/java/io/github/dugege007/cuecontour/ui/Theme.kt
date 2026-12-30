package io.github.dugege007.cuecontour.ui

import androidx.annotation.StringRes
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import io.github.dugege007.cuecontour.R

internal enum class Skin(val id: String, @StringRes val label: Int, val colors: ColorScheme) {
    Graphite(
        "graphite",
        R.string.skin_graphite,
        darkColorScheme(
            primary = Color(0xFFF4F5F7),
            onPrimary = Color.Black,
            primaryContainer = Color(0xFF18191C),
            onPrimaryContainer = Color(0xFFF6F6F7),
            background = Color(0xFF070708),
            surface = Color(0xFF111113),
            onSurface = Color(0xFFF3F3F4),
            onSurfaceVariant = Color(0xFFAAABB1),
            outlineVariant = Color(0xFF2B2C30),
        ),
    ),
    Felt(
        "felt",
        R.string.skin_felt,
        darkColorScheme(
            primary = Color(0xFF81F1C5),
            onPrimary = Color(0xFF003827),
            primaryContainer = Color(0xFF115946),
            onPrimaryContainer = Color(0xFFF3FFF9),
            background = Color(0xFF0C1716),
            surface = Color(0xFF162624),
            onSurface = Color(0xFFF1F8F4),
            onSurfaceVariant = Color(0xFFB6CBC2),
            outlineVariant = Color(0xFF324541),
        ),
    );

    companion object {
        fun fromId(id: String?): Skin = entries.firstOrNull { it.id == id } ?: Graphite
    }
}

@Composable
internal fun CueContourTheme(skin: Skin, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = skin.colors, content = content)
}
