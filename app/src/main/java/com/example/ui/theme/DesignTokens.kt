package com.example.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Immutable
data class SuperMixedColorTokens(
    val isDark: Boolean,
    val primaryBackground: Color,
    val secondaryBackground: Color,
    val elevatedBackground: Color,
    val surfaceBackground: Color,
    val primaryText: Color,
    val secondaryText: Color,
    val mutedText: Color,
    val primaryAccent: Color,
    val secondaryAccent: Color,
    val highlightAccent: Color,
    val success: Color,
    val warning: Color,
    val warningContainer: Color,
    val error: Color,
    val info: Color,
    val disabled: Color,
    val focusIndicator: Color,
    val border: Color,
    val divider: Color,
    val glowPrimary: Color,
    val glowSecondary: Color,
    val overlayScrim: Color
) {
    val brandGradient: Brush
        get() = Brush.linearGradient(
            colors = listOf(primaryAccent, highlightAccent, secondaryAccent)
        )

    val subtleHeaderGradient: Brush
        get() = Brush.verticalGradient(
            colors = listOf(surfaceBackground, primaryBackground)
        )

    val surfaceAccentBorderGradient: Brush
        get() = Brush.horizontalGradient(
            colors = listOf(
                primaryAccent.copy(alpha = if (isDark) 0.45f else 0.35f),
                secondaryAccent.copy(alpha = if (isDark) 0.40f else 0.30f)
            )
        )

    val rainbowTestGradient: Brush
        get() = Brush.horizontalGradient(
            colors = listOf(
                SpectrumRose,
                SpectrumAmber,
                SpectrumGold,
                SpectrumMint,
                SpectrumAzure,
                SpectrumViolet,
                SpectrumMagenta
            )
        )

    val rainbowContentColor: Color
        get() = SpectrumOnFill
}

@Immutable
data class SuperMixedSpacingTokens(
    val xxs: Dp = 2.dp,
    val xs: Dp = 4.dp,
    val sm: Dp = 8.dp,
    val md: Dp = 12.dp,
    val lg: Dp = 16.dp,
    val xl: Dp = 24.dp,
    val xxl: Dp = 32.dp
)

@Immutable
data class SuperMixedRadiiTokens(
    val xs: Dp = 6.dp,
    val sm: Dp = 10.dp,
    val md: Dp = 14.dp,
    val lg: Dp = 18.dp,
    val xl: Dp = 24.dp,
    val pill: Dp = 999.dp
)

@Immutable
data class SuperMixedElevationTokens(
    val none: Dp = 0.dp,
    val subtle: Dp = 2.dp,
    val card: Dp = 4.dp,
    val raised: Dp = 8.dp,
    val modal: Dp = 12.dp,
    val glowAlpha: Float = 0.22f,
    val surfaceBlurRadius: Dp = 0.dp // Preserves crisp edge performance on low/mid Android hardware
)

@Immutable
data class SuperMixedIconTokens(
    val xs: Dp = 14.dp,
    val sm: Dp = 16.dp,
    val md: Dp = 20.dp,
    val lg: Dp = 24.dp,
    val hero: Dp = 64.dp,
    val splashLogo: Dp = 120.dp
)

@Immutable
data class SuperMixedMotionTokens(
    val microDurationMs: Int = 140,
    val standardDurationMs: Int = 260,
    val expressiveDurationMs: Int = 380,
    val splashEntryMs: Int = 360,
    val splashRotationMs: Int = 1150,
    val splashSettleMs: Int = 420,
    val splashRevealMs: Int = 360,
    val standardEasing: Easing = CubicBezierEasing(0.22f, 1.0f, 0.36f, 1.0f),
    val decelerateEasing: Easing = CubicBezierEasing(0.0f, 0.0f, 0.2f, 1.0f),
    val emphasizedEasing: Easing = FastOutSlowInEasing
)

@Immutable
data class SuperMixedDesignSystem(
    val colors: SuperMixedColorTokens,
    val spacing: SuperMixedSpacingTokens = SuperMixedSpacingTokens(),
    val radii: SuperMixedRadiiTokens = SuperMixedRadiiTokens(),
    val elevation: SuperMixedElevationTokens = SuperMixedElevationTokens(),
    val icons: SuperMixedIconTokens = SuperMixedIconTokens(),
    val motion: SuperMixedMotionTokens = SuperMixedMotionTokens()
)

val DarkDesignTokens = SuperMixedColorTokens(
    isDark = true,
    primaryBackground = ObsidianBackground,
    secondaryBackground = ObsidianBackgroundSecondary,
    elevatedBackground = ObsidianSurfaceElevated,
    surfaceBackground = ObsidianSurface,
    primaryText = DarkTextPrimary,
    secondaryText = DarkTextSecondary,
    mutedText = DarkTextMuted,
    primaryAccent = CyanPrimary,
    secondaryAccent = EmeraldSecondary,
    highlightAccent = CyanAquaHighlight,
    success = EmeraldSecondary,
    warning = AmberWarning,
    warningContainer = AmberWarningContainer,
    error = RoseError,
    info = CyanPrimary,
    disabled = DarkDisabled,
    focusIndicator = CyanPrimary,
    border = ObsidianOutline,
    divider = ObsidianDivider,
    glowPrimary = CyanPrimary.copy(alpha = 0.24f),
    glowSecondary = EmeraldSecondary.copy(alpha = 0.20f),
    overlayScrim = Color(0xCC040812)
)

val LightDesignTokens = SuperMixedColorTokens(
    isDark = false,
    primaryBackground = PureWhiteBackground,
    secondaryBackground = PureWhiteSurface,
    elevatedBackground = PureWhiteSurfaceElevated,
    surfaceBackground = PureWhiteSurface,
    primaryText = PureWhiteTextPrimary,
    secondaryText = PureWhiteTextSecondary,
    mutedText = PureWhiteTextMuted,
    primaryAccent = GoogleBluePrimary,
    secondaryAccent = PureWhiteSecondary,
    highlightAccent = GoogleBluePrimary,
    success = PureWhiteSecondary,
    warning = PureWhiteWarning,
    warningContainer = PureWhiteWarningContainer,
    error = PureWhiteError,
    info = GoogleBluePrimary,
    disabled = PureWhiteDisabled,
    focusIndicator = GoogleBluePrimary,
    border = PureWhiteOutline,
    divider = PureWhiteDivider,
    glowPrimary = Color.Transparent,
    glowSecondary = Color.Transparent,
    overlayScrim = Color(0x661F1F1F)
)

val LocalSuperMixedDesignSystem = staticCompositionLocalOf {
    SuperMixedDesignSystem(colors = LightDesignTokens)
}
