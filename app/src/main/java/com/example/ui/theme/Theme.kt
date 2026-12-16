package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val StudioLightColorScheme = lightColorScheme(
    primary = TerracottaPrimary,
    onPrimary = Color.White,
    primaryContainer = TerracottaContainer,
    onPrimaryContainer = OnTerracottaContainer,
    secondary = SageSecondary,
    onSecondary = Color.White,
    secondaryContainer = SageContainer,
    onSecondaryContainer = OnSageContainer,
    tertiary = AmberTertiary,
    onTertiary = Color.White,
    tertiaryContainer = AmberContainer,
    onTertiaryContainer = OnAmberContainer,
    background = StudioIvory,
    onBackground = StudioInk,
    surface = StudioIvory,
    onSurface = StudioInk,
    surfaceVariant = StudioPaper,
    onSurfaceVariant = StudioSlate,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = StudioPaper,
    surfaceContainer = StudioPaper,
    surfaceContainerHigh = StudioSand,
    outline = StudioOutline,
    error = StudioError,
    errorContainer = StudioErrorContainer,
)

private val StudioDarkColorScheme = darkColorScheme(
    primary = CoralPrimaryDark,
    onPrimary = Color(0xFF2B0B03),
    primaryContainer = CoralContainerDark,
    onPrimaryContainer = OnCoralContainerDark,
    secondary = MintSecondaryDark,
    onSecondary = Color(0xFF042417),
    secondaryContainer = MintContainerDark,
    onSecondaryContainer = OnMintContainerDark,
    tertiary = GoldTertiaryDark,
    onTertiary = Color(0xFF2B1702),
    tertiaryContainer = GoldContainerDark,
    onTertiaryContainer = OnGoldContainerDark,
    background = DarkStudioBg,
    onBackground = DarkStudioInk,
    surface = DarkStudioBg,
    onSurface = DarkStudioInk,
    surfaceVariant = DarkStudioSurface,
    onSurfaceVariant = DarkStudioMuted,
    surfaceContainerLowest = DarkStudioBg,
    surfaceContainerLow = DarkStudioSurface,
    surfaceContainer = DarkStudioCard,
    surfaceContainerHigh = DarkStudioCard,
    outline = DarkStudioOutline,
)

private val CadenceShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp)
)

@Composable
fun CadenceTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) StudioDarkColorScheme else StudioLightColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        typography = CadenceTypography,
        shapes = CadenceShapes,
        content = content
    )
}
