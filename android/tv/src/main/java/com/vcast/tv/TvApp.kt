package com.vcast.tv

import android.app.Application

class TvApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CastHub.init(this)
    }
}
