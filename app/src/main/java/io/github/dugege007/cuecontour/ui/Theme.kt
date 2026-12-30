package io.github.dugege007.cuecontour.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.colorResource
import io.github.dugege007.cuecontour.R

@Composable
internal fun CueContourTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color(0xFF81F1C5),
            onPrimary = Color(0xFF003827),
            primaryContainer = Color(0xFF115946),
            onPrimaryContainer = Color(0xFFF3FFF9),
            background = colorResource(R.color.ink),
            surface = Color(0xFF162624),
            onSurface = Color(0xFFF1F8F4),
            onSurfaceVariant = Color(0xFFB6CBC2),
            outlineVariant = Color(0xFF324541),
        ),
        content = content,
    )
}
