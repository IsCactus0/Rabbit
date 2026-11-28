package com.this_way_up.rabbit.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

/**
 * Black and white with the design's greys, no dynamic colour. Every Material colour slot is set from
 * [RabbitColors], so standard components (buttons, text fields, dialogs) stay inside the palette.
 */
private val RabbitColorScheme = with(RabbitColors) {
    darkColorScheme(
        primary = ForegroundPrimary, onPrimary = ForegroundSecondary,
        primaryContainer = BackgroundSecondary, onPrimaryContainer = ForegroundSecondary,
        inversePrimary = ForegroundSecondary,
        secondary = ForegroundPrimary, onSecondary = ForegroundSecondary,
        secondaryContainer = BackgroundSecondary, onSecondaryContainer = ForegroundSecondary,
        tertiary = AccentPrimary, onTertiary = ForegroundSecondary,
        tertiaryContainer = BackgroundSecondary, onTertiaryContainer = ForegroundSecondary,
        background = BackgroundPrimary, onBackground = ForegroundPrimary,
        surface = BackgroundPrimary, onSurface = ForegroundPrimary,
        surfaceVariant = BackgroundPrimary, onSurfaceVariant = ForegroundMiddleGrey,
        surfaceTint = BackgroundPrimary,
        inverseSurface = BackgroundSecondary, inverseOnSurface = ForegroundSecondary,
        error = ForegroundPrimary, onError = ForegroundSecondary,
        errorContainer = BackgroundSecondary, onErrorContainer = ForegroundSecondary,
        outline = ForegroundDarkGrey, outlineVariant = ForegroundDarkGrey,
        scrim = BackgroundScrim,
        surfaceBright = BackgroundPrimary, surfaceDim = BackgroundPrimary,
        surfaceContainer = BackgroundPrimary, surfaceContainerHigh = BackgroundPrimary, surfaceContainerHighest = BackgroundPrimary,
        surfaceContainerLow = BackgroundPrimary, surfaceContainerLowest = BackgroundPrimary,
    )
}

@Composable
fun RabbitTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = RabbitColorScheme,
        typography = Typography,
        shapes = RabbitMaterialShapes,
        content = content,
    )
}
