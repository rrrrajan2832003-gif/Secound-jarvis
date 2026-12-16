package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val JarvisLightColorScheme = lightColorScheme(
    primary = CyanPrimaryLight,
    onPrimary = Color.White,
    primaryContainer = CyanContainerLight,
    onPrimaryContainer = OnCyanContainerLight,
    secondary = TealSecondaryLight,
    onSecondary = Color.White,
    secondaryContainer = TealContainerLight,
    onSecondaryContainer = OnTealContainerLight,
    tertiary = AmberTertiaryLight,
    onTertiary = Color.White,
    tertiaryContainer = AmberContainerLight,
    onTertiaryContainer = OnAmberContainerLight,
    background = LightBg,
    onBackground = LightInk,
    surface = LightBg,
    onSurface = LightInk,
    surfaceVariant = LightSurface,
    onSurfaceVariant = LightSlate,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = LightSurface,
    surfaceContainer = LightSurface,
    surfaceContainerHigh = LightSurfaceHigh,
    outline = LightOutline,
    error = ErrorLight,
    errorContainer = ErrorContainerLight,
)

private val JarvisDarkColorScheme = darkColorScheme(
    primary = HudCyan,
    onPrimary = Color(0xFF031824),
    primaryContainer = HudCyanDim,
    onPrimaryContainer = HudCyanBright,
    secondary = HudMintTeal,
    onSecondary = Color(0xFF03231D),
    secondaryContainer = HudMintContainer,
    onSecondaryContainer = Color(0xFFA7FFEB),
    tertiary = HudAmber,
    onTertiary = Color(0xFF291A00),
    tertiaryContainer = HudAmberContainer,
    onTertiaryContainer = HudAmberText,
    background = HudVoidBlack,
    onBackground = HudInk,
    surface = HudVoidBlack,
    onSurface = HudInk,
    surfaceVariant = HudDeepNavy,
    onSurfaceVariant = HudMutedInk,
    surfaceContainerLowest = HudVoidBlack,
    surfaceContainerLow = HudDeepNavy,
    surfaceContainer = HudPanelNavy,
    surfaceContainerHigh = HudPanelElevated,
    outline = HudOutline,
    error = HudError,
    errorContainer = HudErrorContainer,
)

private val JarvisShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(30.dp)
)

@Composable
fun JarvisTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) JarvisDarkColorScheme else JarvisLightColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        typography = CadenceTypography,
        shapes = JarvisShapes,
        content = content
    )
}
