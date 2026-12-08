package com.sui.recorder.core.model

/**
 * How Sui themed itself. Dynamic color wins over [accent] when the platform
 * supports it, which mirrors Material You's own precedence rules.
 */
data class ThemeSettings(
    val dynamicColor: Boolean = true,
    val amoled: Boolean = false,
    val accent: AccentPreset = AccentPreset.Sui,
)

/**
 * Accent seeds used when dynamic color is unavailable or disabled. The actual
 * color values live in the UI layer so the data model stays Compose-free.
 */
enum class AccentPreset {
    Sui,
    Violet,
    Coral,
    Emerald,
    Amber,
    Neutral,
}

/** Visual treatments offered for the reactive audio visualizer. */
enum class VisualizerStyle {
    Bars,
    Line,
    Mirror,
    Minimal,
}
