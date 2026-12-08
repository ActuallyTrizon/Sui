package com.sui.recorder

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sui.recorder.core.model.AppSettings
import com.sui.recorder.navigation.SuiApp
import com.sui.recorder.ui.theme.SuiTheme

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
