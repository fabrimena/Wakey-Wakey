package com.fabrimena.wakeywakey

import android.app.Application

class WakeyApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
