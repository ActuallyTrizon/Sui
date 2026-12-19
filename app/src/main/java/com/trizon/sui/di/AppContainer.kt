package com.trizon.sui.di

import android.content.Context
import com.trizon.sui.core.data.LegacyMetadataStore
import com.trizon.sui.core.data.SettingsRepository
import com.trizon.sui.core.data.db.SuiDatabase
import com.trizon.sui.core.data.suiRecordingMetadataStore
import com.trizon.sui.core.data.suiSettingsDataStore
import com.trizon.sui.core.library.RecordingExporter
import com.trizon.sui.core.library.RecordingRepository
import com.trizon.sui.core.mode.ModeManager
import com.trizon.sui.core.mode.ShizukuModeManager
import com.trizon.sui.core.playback.PlaybackController
import com.trizon.sui.core.session.RecordingController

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
