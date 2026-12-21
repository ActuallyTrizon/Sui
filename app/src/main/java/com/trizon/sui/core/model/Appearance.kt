package com.trizon.sui.core.model

/** Dynamic color wins over [accent] when the platform supports it. */
data class ThemeSettings(
    val dynamicColor: Boolean = true,
    val amoled: Boolean = false,
    val accent: AccentPreset = AccentPreset.Sui,
)

/** Accent seeds for when dynamic color is off. Color values live in the UI layer. */
enum class AccentPreset {
    Sui,
    Violet,
    Coral,
    Emerald,
    Amber,
    Neutral,
}

/** Visualizer treatments. */
enum class VisualizerStyle {
    Bars,
    Line,
    Mirror,
    Minimal,
}
