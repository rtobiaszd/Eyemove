package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val LightColorScheme = lightColorScheme(
    primary = SkyPrimary,
    onPrimary = Color.White,
    primaryContainer = SkySoftContainer,
    onPrimaryContainer = SkyOnContainer,
    secondary = MintSecondary,
    onSecondary = Color.White,
    secondaryContainer = MintSoftContainer,
    onSecondaryContainer = MintOnContainer,
    tertiary = AmberTertiary,
    onTertiary = Color.White,
    tertiaryContainer = AmberSoftContainer,
    onTertiaryContainer = AmberOnContainer,
    background = PorcelainBg,
    onBackground = InkPrimary,
    surface = PureWhiteSurface,
    onSurface = InkPrimary,
    surfaceVariant = SoftMistSurface,
    onSurfaceVariant = SlateSecondary,
    outline = HairlineBorder,
    error = SoftRoseError,
    onError = Color.White
)

private val DarkColorScheme = darkColorScheme(
    primary = CyanPulseDark,
    onPrimary = ObsidianNavy,
    primaryContainer = Color(0xFF0C4A6E),
    onPrimaryContainer = TextPrimaryDark,
    secondary = MintSignalDark,
    onSecondary = ObsidianNavy,
    secondaryContainer = Color(0xFF065F46),
    onSecondaryContainer = TextPrimaryDark,
    tertiary = AmberPulseDark,
    onTertiary = ObsidianNavy,
    background = ObsidianNavy,
    onBackground = TextPrimaryDark,
    surface = DeepSlate,
    onSurface = TextPrimaryDark,
    surfaceVariant = ElevatedSlate,
    onSurfaceVariant = TextSecondaryDark,
    outline = SlateBorderDark,
    error = Color(0xFFFB7185),
    onError = ObsidianNavy
)

private val GazeScrollShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(26.dp)
)

@Composable
fun GazeScrollTheme(
    darkTheme: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        typography = GazeScrollTypography,
        shapes = GazeScrollShapes,
        content = content
    )
}
