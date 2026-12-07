package com.johnan.orbit.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val DarkColorScheme =
    darkColorScheme(
        primary = BrandPrimary,
        onPrimary = Color.White,
        primaryContainer = SurfaceVariantDark,
        onPrimaryContainer = TextPrimaryDark,
        secondary = AccentCyan,
        onSecondary = BackgroundDark,
        tertiary = AccentPink,
        onTertiary = Color.White,
        background = BackgroundDark,
        onBackground = TextPrimaryDark,
        surface = SurfaceDark,
        onSurface = TextPrimaryDark,
        surfaceVariant = SurfaceVariantDark,
        onSurfaceVariant = TextSecondaryDark,
        outline = BorderDark,
        error = StatusRed,
        onError = Color.White,
    )

@Composable
fun AgyTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkColorScheme,
        content = content,
    )
}
