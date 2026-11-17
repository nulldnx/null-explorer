package com.nulldnx.explorer

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate

class ExplorerApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // Permanent Pure Light mode
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
    }
}
