package com.pcpower.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/** Paleta del botón disponible en toda la UI. */
val LocalNeuPalette = staticCompositionLocalOf { NeuRenderer.Light }

@Composable
fun PcPowerTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val pal = if (dark) NeuRenderer.Dark else NeuRenderer.Light
    val base = Color(pal.base)
    val scheme = if (dark) {
        darkColorScheme(
            primary = Color(pal.green), onPrimary = Color(0xFF00210E),
            background = base, surface = base, surfaceContainer = Color(0xFF2C3038),
            surfaceContainerHigh = Color(0xFF30353E), surfaceContainerHighest = Color(0xFF353A44),
            surfaceContainerLow = Color(0xFF292D34),
            onBackground = Color(0xFFE6E8EC), onSurface = Color(0xFFE6E8EC),
            onSurfaceVariant = Color(0xFF9AA0AB), error = Color(pal.red),
            secondaryContainer = Color(0xFF2F4A3A), onSecondaryContainer = Color(0xFFCDEFD9),
        )
    } else {
        lightColorScheme(
            primary = Color(0xFF13914C), onPrimary = Color.White,
            background = base, surface = base, surfaceContainer = Color(0xFFEDF0F4),
            surfaceContainerHigh = Color(0xFFF1F3F6), surfaceContainerHighest = Color(0xFFF5F6F8),
            surfaceContainerLow = Color(0xFFE9ECF1),
            onBackground = Color(0xFF2B3038), onSurface = Color(0xFF2B3038),
            onSurfaceVariant = Color(0xFF6B7380), error = Color(pal.red),
            secondaryContainer = Color(0xFFD3EEDD), onSecondaryContainer = Color(0xFF0E3B21),
        )
    }
    androidx.compose.runtime.CompositionLocalProvider(LocalNeuPalette provides pal) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
