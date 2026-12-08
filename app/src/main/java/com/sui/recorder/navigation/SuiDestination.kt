package com.sui.recorder.navigation

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.ui.graphics.vector.ImageVector
import com.sui.recorder.R

/** The three top-level screens, shown in the bottom navigation bar. */
enum class SuiDestination(
    val route: String,
    @param:StringRes val labelRes: Int,
    val icon: ImageVector,
) {
    Recorder("recorder", R.string.nav_recorder, Icons.Rounded.Mic),
    Library("library", R.string.nav_library, Icons.Rounded.GraphicEq),
    Settings("settings", R.string.nav_settings, Icons.Rounded.Tune),
}
