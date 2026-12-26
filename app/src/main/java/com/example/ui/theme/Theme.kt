package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Immutable
data class ForgePalSemanticColors(
    val optimal: Color,
    val optimalContainer: Color,
    val tightFit: Color,
    val tightFitContainer: Color,
    val incompatible: Color,
    val incompatibleContainer: Color,
    val info: Color,
    val infoContainer: Color,
)

val LocalSemanticColors = staticCompositionLocalOf {
    ForgePalSemanticColors(
        optimal = StatusOptimalDark,
        optimalContainer = StatusOptimalContainerDark,
        tightFit = StatusTightDark,
        tightFitContainer = StatusTightContainerDark,
        incompatible = StatusIncompatibleDark,
        incompatibleContainer = StatusIncompatibleContainerDark,
        info = StatusInfoDark,
        infoContainer = StatusInfoContainerDark,
    )
}

private val DarkColorScheme = darkColorScheme(
    primary = ForgeAmber80,
    onPrimary = Color(0xFF281600),
    primaryContainer = ForgeAmber20,
    onPrimaryContainer = ForgeAmber90,
    secondary = TelemetryCyan80,
    onSecondary = Color(0xFF00253A),
    secondaryContainer = TelemetryCyan20,
    onSecondaryContainer = TelemetryCyan90,
    tertiary = GovernanceIndigo80,
    onTertiary = Color(0xFF141042),
    tertiaryContainer = GovernanceIndigo20,
    onTertiaryContainer = GovernanceIndigo90,
    background = ObsidianBg,
    onBackground = ObsidianOnSurface,
    surface = ObsidianSurface,
    onSurface = ObsidianOnSurface,
    onSurfaceVariant = ObsidianOnSurfaceVariant,
    surfaceContainerLowest = ObsidianSurfaceContainerLowest,
    surfaceContainerLow = ObsidianSurfaceContainerLow,
    surfaceContainer = ObsidianSurfaceContainer,
    surfaceContainerHigh = ObsidianSurfaceContainerHigh,
    surfaceContainerHighest = ObsidianSurfaceContainerHighest,
    outline = ObsidianOutline,
    outlineVariant = ObsidianOutlineVariant,
    error = StatusIncompatibleDark,
    onError = Color(0xFF3F0A0A),
    errorContainer = StatusIncompatibleContainerDark,
    onErrorContainer = Color(0xFFFECACA),
)

private val LightColorScheme = lightColorScheme(
    primary = ForgeAmber40,
    onPrimary = Color.White,
    primaryContainer = ForgeAmber90,
    onPrimaryContainer = ForgeAmber20,
    secondary = TelemetryCyan40,
    onSecondary = Color.White,
    secondaryContainer = TelemetryCyan90,
    onSecondaryContainer = TelemetryCyan20,
    tertiary = GovernanceIndigo40,
    onTertiary = Color.White,
    tertiaryContainer = GovernanceIndigo90,
    onTertiaryContainer = GovernanceIndigo20,
    background = TitaniumBg,
    onBackground = TitaniumOnSurface,
    surface = TitaniumSurface,
    onSurface = TitaniumOnSurface,
    onSurfaceVariant = TitaniumOnSurfaceVariant,
    surfaceContainerLowest = TitaniumSurfaceContainerLowest,
    surfaceContainerLow = TitaniumSurfaceContainerLow,
    surfaceContainer = TitaniumSurfaceContainer,
    surfaceContainerHigh = TitaniumSurfaceContainerHigh,
    surfaceContainerHighest = TitaniumSurfaceContainerHighest,
    outline = TitaniumOutline,
    outlineVariant = TitaniumOutlineVariant,
    error = StatusIncompatibleLight,
    onError = Color.White,
    errorContainer = StatusIncompatibleContainerLight,
    onErrorContainer = Color(0xFF7F1D1D),
)

private val DarkSemanticColors = ForgePalSemanticColors(
    optimal = StatusOptimalDark,
    optimalContainer = StatusOptimalContainerDark,
    tightFit = StatusTightDark,
    tightFitContainer = StatusTightContainerDark,
    incompatible = StatusIncompatibleDark,
    incompatibleContainer = StatusIncompatibleContainerDark,
    info = StatusInfoDark,
    infoContainer = StatusInfoContainerDark,
)

private val LightSemanticColors = ForgePalSemanticColors(
    optimal = StatusOptimalLight,
    optimalContainer = StatusOptimalContainerLight,
    tightFit = StatusTightLight,
    tightFitContainer = StatusTightContainerLight,
    incompatible = StatusIncompatibleLight,
    incompatibleContainer = StatusIncompatibleContainerLight,
    info = StatusInfoLight,
    infoContainer = StatusInfoContainerLight,
)

val ForgePalShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

object ForgePalTheme {
    val semanticColors: ForgePalSemanticColors
        @Composable get() = LocalSemanticColors.current
}

@Composable
fun ForgePalTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit,
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    val semanticColors = if (darkTheme) DarkSemanticColors else LightSemanticColors

    CompositionLocalProvider(LocalSemanticColors provides semanticColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = ForgePalTypography,
            shapes = ForgePalShapes,
            content = content,
        )
    }
}
