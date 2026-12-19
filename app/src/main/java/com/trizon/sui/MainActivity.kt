package com.trizon.sui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.trizon.sui.core.model.AppSettings
import com.trizon.sui.navigation.SuiApp
import com.trizon.sui.ui.theme.SuiTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val container = (application as SuiApplication).container

        setContent {
            val settings by container.settingsRepository.settings
                .collectAsStateWithLifecycle(initialValue = AppSettings())

            SuiTheme(
                theme = settings.theme,
                darkTheme = isSystemInDarkTheme(),
            ) {
                SuiApp(container = container)
            }
        }
    }
}
