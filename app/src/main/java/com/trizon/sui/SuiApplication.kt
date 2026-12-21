package com.trizon.sui

import android.app.Application
import com.trizon.sui.di.AppContainer

class SuiApplication : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
