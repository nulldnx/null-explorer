package com.nulldnx.explorer

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate

class ExplorerApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        val prefs = getSharedPreferences("explorer_prefs", MODE_PRIVATE)
        val isDark = prefs.getBoolean("pref_dark_theme", true)
        AppCompatDelegate.setDefaultNightMode(
            if (isDark) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
        )
    }
}
