package com.nulldnx.explorer

import com.nulldnx.explorer.data.AppManager
import com.nulldnx.explorer.model.AppItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppManagerTest {

    @Test
    fun testFormatSize() {
        assertEquals("0 B", AppManager.formatSize(0))
        assertEquals("0 B", AppManager.formatSize(-10))
        assertEquals("1.0 KB", AppManager.formatSize(1024))
        assertEquals("1.5 MB", AppManager.formatSize((1.5 * 1024 * 1024).toLong()))
        assertEquals("2.0 GB", AppManager.formatSize((2.0 * 1024 * 1024 * 1024).toLong()))
    }

    @Test
    fun testAppItemPropertiesAndFiltering() {
        val userApp = AppItem(
            packageName = "com.nulldnx.launcher",
            label = "Launcher",
            versionName = "1.0.0",
            versionCode = 1L,
            apkSize = 1_500_000L,
            apkSizeFormatted = "1.4 MB",
            sourceDir = "/data/app/com.nulldnx.launcher/base.apk",
            isSystemApp = false,
            isLaunchable = true
        )

        val systemApp = AppItem(
            packageName = "com.android.settings",
            label = "Settings",
            versionName = "14.0",
            versionCode = 34L,
            apkSize = 12_000_000L,
            apkSizeFormatted = "11.4 MB",
            sourceDir = "/system/priv-app/Settings/Settings.apk",
            isSystemApp = true,
            isLaunchable = true
        )

        val list = listOf(userApp, systemApp)

        // Filter user apps
        val userOnly = list.filter { !it.isSystemApp }
        assertEquals(1, userOnly.size)
        assertEquals("com.nulldnx.launcher", userOnly[0].packageName)
        assertFalse(userOnly[0].isSystemApp)

        // Filter system apps
        val systemOnly = list.filter { it.isSystemApp }
        assertEquals(1, systemOnly.size)
        assertEquals("com.android.settings", systemOnly[0].packageName)
        assertTrue(systemOnly[0].isSystemApp)
    }

    @Test
    fun testSearchFiltering() {
        val app1 = AppItem(
            packageName = "org.telegram.messenger",
            label = "Telegram",
            versionName = "10.0",
            versionCode = 100L,
            apkSize = 60_000_000L,
            apkSizeFormatted = "57.2 MB",
            sourceDir = "/data/app/org.telegram.messenger/base.apk",
            isSystemApp = false,
            isLaunchable = true
        )

        val app2 = AppItem(
            packageName = "com.whatsapp",
            label = "WhatsApp",
            versionName = "2.24.1",
            versionCode = 200L,
            apkSize = 80_000_000L,
            apkSizeFormatted = "76.3 MB",
            sourceDir = "/data/app/com.whatsapp/base.apk",
            isSystemApp = false,
            isLaunchable = true
        )

        val list = listOf(app1, app2)

        // Search by label
        val searchLabel = list.filter {
            it.label.contains("tele", ignoreCase = true) || it.packageName.contains("tele", ignoreCase = true)
        }
        assertEquals(1, searchLabel.size)
        assertEquals("Telegram", searchLabel[0].label)

        // Search by package
        val searchPkg = list.filter {
            it.label.contains("whatsapp", ignoreCase = true) || it.packageName.contains("whatsapp", ignoreCase = true)
        }
        assertEquals(1, searchPkg.size)
        assertEquals("WhatsApp", searchPkg[0].label)
    }

    @Test
    fun testSortingByNameAndSize() {
        val small = AppItem(
            packageName = "a.pkg",
            label = "Zebra",
            versionName = "1.0",
            versionCode = 1L,
            apkSize = 100L,
            apkSizeFormatted = "100 B",
            sourceDir = "/data/app/a.pkg/base.apk",
            isSystemApp = false,
            isLaunchable = true
        )

        val big = AppItem(
            packageName = "b.pkg",
            label = "Apple",
            versionName = "1.0",
            versionCode = 1L,
            apkSize = 100_000L,
            apkSizeFormatted = "97.6 KB",
            sourceDir = "/data/app/b.pkg/base.apk",
            isSystemApp = false,
            isLaunchable = true
        )

        val list = listOf(small, big)

        // Sort by name A-Z
        val sortedByName = list.sortedBy { it.label.lowercase() }
        assertEquals("Apple", sortedByName[0].label)
        assertEquals("Zebra", sortedByName[1].label)

        // Sort by size descending (largest first)
        val sortedBySize = list.sortedByDescending { it.apkSize }
        assertEquals("Apple", sortedBySize[0].label)
        assertEquals("Zebra", sortedBySize[1].label)
    }
}
