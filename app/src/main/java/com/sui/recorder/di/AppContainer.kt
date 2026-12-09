package com.sui.recorder.di

import android.content.Context
import com.sui.recorder.core.data.SettingsRepository
import com.sui.recorder.core.data.suiSettingsDataStore
import com.sui.recorder.core.mode.ModeManager
import com.sui.recorder.core.mode.ShizukuModeManager
import com.sui.recorder.core.session.RecordingController

/**
 * Manual dependency container.
 *
 * Sui keeps this explicit instead of pulling in an annotation processor: the
 * graph is small, and an unprocessed build keeps the native build reproducible
 * without an extra compiler plugin in the loop.
 */
class AppContainer(context: Context) {

    private val appContext = context.applicationContext

    val settingsRepository: SettingsRepository by lazy {
        SettingsRepository(appContext.suiSettingsDataStore)
    }

    val modeManager: ModeManager by lazy {
        ShizukuModeManager(appContext)
    }

    /**
     * Shared recording state. The foreground service and the UI both resolve
     * this same instance, which is why a take survives activity recreation
     * without a binder.
     */
    val recordingController: RecordingController by lazy {
        RecordingController(appContext)
    }
}
