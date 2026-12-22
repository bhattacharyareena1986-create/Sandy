package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.unit.dp

private val SuperMixedLightColorScheme = lightColorScheme(
    primary = GoogleBluePrimary,
    onPrimary = GoogleBlueOnPrimary,
    primaryContainer = GoogleBlueContainer,
    onPrimaryContainer = GoogleBlueOnContainer,
    secondary = PureWhiteSecondary,
    onSecondary = PureWhiteOnSecondary,
    secondaryContainer = PureWhiteSecondaryContainer,
    onSecondaryContainer = PureWhiteOnSecondaryContainer,
    tertiary = PureWhiteTertiary,
    tertiaryContainer = PureWhiteTertiaryContainer,
    onTertiaryContainer = PureWhiteOnTertiaryContainer,
    background = PureWhiteBackground,
    onBackground = PureWhiteTextPrimary,
    surface = PureWhiteSurface,
    onSurface = PureWhiteTextPrimary,
    surfaceVariant = PureWhiteSurfaceVariant,
    onSurfaceVariant = PureWhiteTextSecondary,
    outline = PureWhiteOutline,
    outlineVariant = PureWhiteDivider,
    error = PureWhiteError,
    errorContainer = PureWhiteErrorContainer,
    onErrorContainer = PureWhiteError
)

private val SuperMixedDarkColorScheme = darkColorScheme(
    primary = CyanPrimary,
    onPrimary = CyanOnPrimary,
    primaryContainer = CyanContainer,
    onPrimaryContainer = CyanOnContainer,
    secondary = EmeraldSecondary,
    onSecondary = EmeraldOnSecondary,
    secondaryContainer = EmeraldContainer,
    onSecondaryContainer = EmeraldOnContainer,
    tertiary = IndigoTertiary,
    tertiaryContainer = IndigoContainer,
    onTertiaryContainer = IndigoOnContainer,
    background = ObsidianBackground,
    onBackground = DarkTextPrimary,
    surface = ObsidianSurface,
    onSurface = DarkTextPrimary,
    surfaceVariant = ObsidianSurfaceVariant,
    onSurfaceVariant = DarkTextSecondary,
    outline = ObsidianOutline,
    outlineVariant = ObsidianDivider,
    error = RoseError,
    errorContainer = RoseErrorContainer
)

private val SuperMixedShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp)
)

object SuperMixedDesign {
    val tokens: SuperMixedDesignSystem
        @Composable
        @ReadOnlyComposable
        get() = LocalSuperMixedDesignSystem.current
}

@Composable
fun SuperMixedTheme(
    darkTheme: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) SuperMixedDarkColorScheme else SuperMixedLightColorScheme
    val designSystem = SuperMixedDesignSystem(
        colors = if (darkTheme) DarkDesignTokens else LightDesignTokens
    )

    CompositionLocalProvider(LocalSuperMixedDesignSystem provides designSystem) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = SuperMixedTypography,
            shapes = SuperMixedShapes,
            content = content
        )
    }
}
