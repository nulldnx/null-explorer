package com.nulldnx.explorer

import android.app.Application
import android.content.Context
import androidx.appcompat.app.AppCompatDelegate

class ExplorerApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        val prefs = getSharedPreferences("explorer_prefs", Context.MODE_PRIVATE)
        val isDarkMode = prefs.getBoolean("dark_mode", false)
        AppCompatDelegate.setDefaultNightMode(
            if (isDarkMode) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
        )
    }
}
