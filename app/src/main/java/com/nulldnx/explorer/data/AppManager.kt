package com.nulldnx.explorer.data

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.widget.Toast
import androidx.core.content.FileProvider
import com.nulldnx.explorer.model.AppItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.DecimalFormat

object AppManager {

    suspend fun getInstalledApps(context: Context): List<AppItem> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val installedApps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
        val result = mutableListOf<AppItem>()

        for (appInfo in installedApps) {
            try {
                val label = pm.getApplicationLabel(appInfo).toString()
                val pkgInfo = try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        pm.getPackageInfo(appInfo.packageName, PackageManager.PackageInfoFlags.of(0))
                    } else {
                        @Suppress("DEPRECATION")
                        pm.getPackageInfo(appInfo.packageName, 0)
                    }
                } catch (_: Exception) {
                    null
                }

                val versionName = pkgInfo?.versionName ?: "1.0"
                val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    pkgInfo?.longVersionCode ?: 1L
                } else {
                    @Suppress("DEPRECATION")
                    pkgInfo?.versionCode?.toLong() ?: 1L
                }

                val sourceFile = File(appInfo.sourceDir)
                val apkSize = if (sourceFile.exists()) sourceFile.length() else 0L
                val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                val isLaunchable = pm.getLaunchIntentForPackage(appInfo.packageName) != null
                val icon = try {
                    pm.getApplicationIcon(appInfo)
                } catch (_: Exception) {
                    null
                }

                result.add(
                    AppItem(
                        packageName = appInfo.packageName,
                        label = label,
                        versionName = versionName,
                        versionCode = versionCode,
                        apkSize = apkSize,
                        apkSizeFormatted = formatSize(apkSize),
                        sourceDir = appInfo.sourceDir,
                        isSystemApp = isSystem,
                        isLaunchable = isLaunchable,
                        icon = icon
                    )
                )
            } catch (_: Exception) {
                // Ignore inaccessible or uninstalled packages
            }
        }

        result.sortedWith(compareBy({ it.label.lowercase() }, { it.packageName }))
    }

    fun formatSize(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        val digitGroups = (Math.log10(bytes.toDouble()) / Math.log10(1024.0)).toInt()
        val index = digitGroups.coerceIn(0, units.size - 1)
        val value = bytes / Math.pow(1024.0, index.toDouble())
        return String.format(java.util.Locale.US, if (index == 0) "%.0f %s" else "%.1f %s", value, units[index])
    }

    fun openApp(context: Context, packageName: String): Boolean {
        return try {
            val intent = context.packageManager.getLaunchIntentForPackage(packageName)
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                true
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    fun openAppDetails(context: Context, packageName: String) {
        try {
            val intent = Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$packageName")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: Exception) {}
    }

    fun uninstallApp(context: Context, packageName: String) {
        val packageUri = Uri.parse("package:$packageName")
        val intent = Intent(Intent.ACTION_DELETE, packageUri).apply {
            putExtra(Intent.EXTRA_RETURN_RESULT, true)
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            try {
                @Suppress("DEPRECATION")
                val fallbackIntent = Intent(Intent.ACTION_UNINSTALL_PACKAGE, packageUri).apply {
                    putExtra(Intent.EXTRA_RETURN_RESULT, true)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(fallbackIntent)
            } catch (e2: Exception) {
                Toast.makeText(context, "Cannot uninstall: ${e2.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    suspend fun extractApk(app: AppItem): File? = withContext(Dispatchers.IO) {
        try {
            val srcFile = File(app.sourceDir)
            if (!srcFile.exists()) return@withContext null

            val targetDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "null-explorer/backups"
            )
            if (!targetDir.exists()) {
                targetDir.mkdirs()
            }

            val safeName = app.label.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val targetFile = File(targetDir, "${safeName}_v${app.versionName}.apk")

            FileInputStream(srcFile).use { input ->
                FileOutputStream(targetFile).use { output ->
                    input.copyTo(output)
                }
            }
            targetFile
        } catch (_: Exception) {
            null
        }
    }

    fun shareApk(context: Context, app: AppItem): Boolean {
        return try {
            val srcFile = File(app.sourceDir)
            if (!srcFile.exists()) return false

            val uri = FileProvider.getUriForFile(
                context,
                "com.nulldnx.explorer.fileprovider",
                srcFile
            )

            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/vnd.android.package-archive"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "${app.label} v${app.versionName}")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(Intent.createChooser(intent, "Share ${app.label}"))
            true
        } catch (_: Exception) {
            false
        }
    }
}
