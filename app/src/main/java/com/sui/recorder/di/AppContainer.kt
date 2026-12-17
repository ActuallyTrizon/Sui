package com.sui.recorder.di

import android.content.Context
import com.sui.recorder.core.data.LegacyMetadataStore
import com.sui.recorder.core.data.SettingsRepository
import com.sui.recorder.core.data.db.SuiDatabase
import com.sui.recorder.core.data.suiRecordingMetadataStore
import com.sui.recorder.core.data.suiSettingsDataStore
import com.sui.recorder.core.library.RecordingExporter
import com.sui.recorder.core.library.RecordingRepository
import com.sui.recorder.core.mode.ModeManager
import com.sui.recorder.core.mode.ShizukuModeManager
import com.sui.recorder.core.playback.PlaybackController
import com.sui.recorder.core.session.RecordingController

/** Manual dependency container. */
class AppContainer(context: Context) {

    private val appContext = context.applicationContext

    val settingsRepository: SettingsRepository by lazy {
        SettingsRepository(appContext.suiSettingsDataStore)
    }

    val modeManager: ModeManager by lazy {
        ShizukuModeManager(appContext, settingsRepository)
    }

    val recordingController: RecordingController by lazy {
        RecordingController(appContext)
    }

    private val database: SuiDatabase by lazy {
        SuiDatabase.build(appContext)
    }

    val recordingRepository: RecordingRepository by lazy {
        RecordingRepository(
            context = appContext,
            dao = database.recordings(),
            legacy = LegacyMetadataStore(appContext.suiRecordingMetadataStore),
        )
    }

    val playbackController: PlaybackController by lazy {
        PlaybackController()
    }

    val recordingExporter: RecordingExporter by lazy {
        RecordingExporter(appContext)
    }
}
