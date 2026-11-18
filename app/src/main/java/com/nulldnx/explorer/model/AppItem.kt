package com.nulldnx.explorer.model

import android.graphics.drawable.Drawable

data class AppItem(
    val packageName: String,
    val label: String,
    val versionName: String,
    val versionCode: Long,
    val apkSize: Long,
    val apkSizeFormatted: String,
    val sourceDir: String,
    val isSystemApp: Boolean,
    val isLaunchable: Boolean,
    val icon: Drawable? = null
)
