package com.nulldnx.explorer.model

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class StorageBackendType {
    LOCAL,
    FTP,
    SMB,
    DRIVE
}

data class StorageItem(
    val name: String,
    val path: String,
    val size: Long,
    val lastModified: Long,
    val isDirectory: Boolean,
    val mimeType: String = "",
    val backendType: StorageBackendType = StorageBackendType.LOCAL,
    val extra: String = ""
) {
    val isHidden: Boolean
        get() = name.startsWith(".")

    val extension: String
        get() = if (isDirectory) "" else name.substringAfterLast('.', "").lowercase()

    fun formattedSize(): String {
        if (isDirectory) return ""
        if (size <= 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        val digitGroups = (Math.log10(size.toDouble()) / Math.log10(1024.0)).toInt()
        val index = digitGroups.coerceIn(0, units.size - 1)
        val value = size / Math.pow(1024.0, index.toDouble())
        return String.format(Locale.US, if (index == 0) "%.0f %s" else "%.1f %s", value, units[index])
    }

    fun formattedDate(): String {
        if (lastModified <= 0) return ""
        val sdf = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())
        return sdf.format(Date(lastModified))
    }
}
