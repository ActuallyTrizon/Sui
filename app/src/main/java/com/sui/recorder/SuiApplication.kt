package com.sui.recorder

import android.app.Application
import com.sui.recorder.di.AppContainer

class SuiApplication : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // Start observing Shizuku before any screen exists so the recorder's mode
        // pill is never showing stale state on first frame.
        container.modeManager.start()
    }
}
