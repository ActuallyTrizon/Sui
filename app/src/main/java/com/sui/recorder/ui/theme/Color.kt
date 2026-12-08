package com.sui.recorder.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import com.sui.recorder.core.model.AccentPreset

/**
 * Hand-tuned tonal pair for a single accent.
 *
 * Only the roles that carry Sui's identity are overridden; everything else stays
 * on the Material 3 baseline so the app still reads as a system app. Each pair
 * is the tonal-40/90 (light) and tonal-80/30 (dark) approximation used by
 * Material color utilities.
 */
internal data class AccentPalette(
    val lightPrimary: Color,
    val lightOnPrimary: Color,
    val lightContainer: Color,
    val lightOnContainer: Color,
    val darkPrimary: Color,
    val darkOnPrimary: Color,
    val darkContainer: Color,
    val darkOnContainer: Color,
)

internal fun AccentPreset.palette(): AccentPalette = when (this) {
    AccentPreset.Sui -> AccentPalette(
        lightPrimary = Color(0xFF4C5BD4),
        lightOnPrimary = Color(0xFFFFFFFF),
        lightContainer = Color(0xFFDEE0FF),
        lightOnContainer = Color(0xFF00105C),
        darkPrimary = Color(0xFFBAC3FF),
        darkOnPrimary = Color(0xFF17237E),
        darkContainer = Color(0xFF333F9F),
        darkOnContainer = Color(0xFFDEE0FF),
    )
    AccentPreset.Violet -> AccentPalette(
        lightPrimary = Color(0xFF7B4FC9),
        lightOnPrimary = Color(0xFFFFFFFF),
        lightContainer = Color(0xFFECDCFF),
        lightOnContainer = Color(0xFF280056),
        darkPrimary = Color(0xFFD3BBFF),
        darkOnPrimary = Color(0xFF441686),
        darkContainer = Color(0xFF5C34A6),
        darkOnContainer = Color(0xFFECDCFF),
    )
    AccentPreset.Coral -> AccentPalette(
        lightPrimary = Color(0xFFC34A5A),
        lightOnPrimary = Color(0xFFFFFFFF),
        lightContainer = Color(0xFFFFDADA),
        lightOnContainer = Color(0xFF40000B),
        darkPrimary = Color(0xFFFFB3B7),
        darkOnPrimary = Color(0xFF68001B),
        darkContainer = Color(0xFF9C2637),
        darkOnContainer = Color(0xFFFFDADA),
    )
    AccentPreset.Emerald -> AccentPalette(
        lightPrimary = Color(0xFF00696B),
        lightOnPrimary = Color(0xFFFFFFFF),
        lightContainer = Color(0xFF9CF1F2),
        lightOnContainer = Color(0xFF002020),
        darkPrimary = Color(0xFF80D4D5),
        darkOnPrimary = Color(0xFF003737),
        darkContainer = Color(0xFF004F50),
        darkOnContainer = Color(0xFF9CF1F2),
    )
    AccentPreset.Amber -> AccentPalette(
        lightPrimary = Color(0xFF8A5100),
        lightOnPrimary = Color(0xFFFFFFFF),
        lightContainer = Color(0xFFFFDCBE),
        lightOnContainer = Color(0xFF2C1600),
        darkPrimary = Color(0xFFFFB870),
        darkOnPrimary = Color(0xFF4A2800),
        darkContainer = Color(0xFF6B3C00),
        darkOnContainer = Color(0xFFFFDCBE),
    )
    AccentPreset.Neutral -> AccentPalette(
        lightPrimary = Color(0xFF5D5D63),
        lightOnPrimary = Color(0xFFFFFFFF),
        lightContainer = Color(0xFFE2E1E9),
        lightOnContainer = Color(0xFF1A1B21),
        darkPrimary = Color(0xFFC6C5CE),
        darkOnPrimary = Color(0xFF2F3036),
        darkContainer = Color(0xFF44464D),
        darkOnContainer = Color(0xFFE2E1E9),
    )
}

internal fun AccentPreset.lightScheme(): ColorScheme {
    val p = palette()
    return lightColorScheme(
        primary = p.lightPrimary,
        onPrimary = p.lightOnPrimary,
        primaryContainer = p.lightContainer,
        onPrimaryContainer = p.lightOnContainer,
        secondaryContainer = p.lightContainer,
        onSecondaryContainer = p.lightOnContainer,
    )
}

internal fun AccentPreset.darkScheme(): ColorScheme {
    val p = palette()
    return darkColorScheme(
        primary = p.darkPrimary,
        onPrimary = p.darkOnPrimary,
        primaryContainer = p.darkContainer,
        onPrimaryContainer = p.darkOnContainer,
        secondaryContainer = p.darkContainer,
        onSecondaryContainer = p.darkOnContainer,
    )
}

/** Swatch color used in the accent picker. */
fun AccentPreset.swatchColor(): Color = palette().lightPrimary

/**
 * True black surfaces for OLED panels.
 *
 * `surface` and `background` go fully black while the container roles keep a
 * near-black ramp so elevation still reads without lifting the panel pixels.
 */
internal fun ColorScheme.toAmoled(): ColorScheme = copy(
    background = Color.Black,
    surface = Color.Black,
    surfaceDim = Color(0xFF050506),
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color(0xFF070708),
    surfaceContainer = Color(0xFF0A0A0C),
    surfaceContainerHigh = Color(0xFF121215),
    surfaceContainerHighest = Color(0xFF17171A),
    surfaceVariant = Color(0xFF1C1C20),
)
