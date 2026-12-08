package com.sui.recorder.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.sui.recorder.core.model.ThemeSettings

/**
 * Resolves the active color scheme.
 *
 * Precedence: Material You (when available and enabled) > accent preset >
 * AMOLED override on top of whichever dark scheme won.
 */
@Composable
fun SuiTheme(
    theme: ThemeSettings = ThemeSettings(),
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val supportsDynamic = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    val base = when {
        theme.dynamicColor && supportsDynamic ->
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        darkTheme -> theme.accent.darkScheme()
        else -> theme.accent.lightScheme()
    }
    val colorScheme = if (darkTheme && theme.amoled) base.toAmoled() else base

    MaterialTheme(
        colorScheme = colorScheme,
        typography = SuiTypography,
        shapes = SuiShapes,
        content = content,
    )
}
