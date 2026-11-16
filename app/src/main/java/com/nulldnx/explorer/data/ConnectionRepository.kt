package com.nulldnx.explorer.data

import android.content.Context
import com.nulldnx.explorer.model.DriveConnectionConfig
import com.nulldnx.explorer.model.FtpConnectionConfig
import com.nulldnx.explorer.model.SmbConnectionConfig
import org.json.JSONArray

class ConnectionRepository(context: Context) {

    private val prefs = context.getSharedPreferences("explorer_connections", Context.MODE_PRIVATE)

    companion object {
        private const val KEY_FTP = "connections_ftp"
        private const val KEY_SMB = "connections_smb"
        private const val KEY_DRIVE = "connections_drive"
    }

    fun getFtpConnections(): List<FtpConnectionConfig> {
        val raw = prefs.getString(KEY_FTP, "[]") ?: "[]"
        val array = JSONArray(raw)
        val list = mutableListOf<FtpConnectionConfig>()
        for (i in 0 until array.length()) {
            list.add(FtpConnectionConfig.fromJson(array.getString(i)))
        }
        return list
    }

    fun saveFtpConnection(config: FtpConnectionConfig) {
        val list = getFtpConnections().filter { it.id != config.id }.toMutableList()
        list.add(config)
        val array = JSONArray()
        list.forEach { array.put(it.toJson()) }
        prefs.edit().putString(KEY_FTP, array.toString()).apply()
    }

    fun deleteFtpConnection(id: String) {
        val list = getFtpConnections().filter { it.id != id }
        val array = JSONArray()
        list.forEach { array.put(it.toJson()) }
        prefs.edit().putString(KEY_FTP, array.toString()).apply()
    }

    fun getSmbConnections(): List<SmbConnectionConfig> {
        val raw = prefs.getString(KEY_SMB, "[]") ?: "[]"
        val array = JSONArray(raw)
        val list = mutableListOf<SmbConnectionConfig>()
        for (i in 0 until array.length()) {
            list.add(SmbConnectionConfig.fromJson(array.getString(i)))
        }
        return list
    }

    fun saveSmbConnection(config: SmbConnectionConfig) {
        val list = getSmbConnections().filter { it.id != config.id }.toMutableList()
        list.add(config)
        val array = JSONArray()
        list.forEach { array.put(it.toJson()) }
        prefs.edit().putString(KEY_SMB, array.toString()).apply()
    }

    fun deleteSmbConnection(id: String) {
        val list = getSmbConnections().filter { it.id != id }
        val array = JSONArray()
        list.forEach { array.put(it.toJson()) }
        prefs.edit().putString(KEY_SMB, array.toString()).apply()
    }

    fun getDriveConnections(): List<DriveConnectionConfig> {
        val raw = prefs.getString(KEY_DRIVE, "[]") ?: "[]"
        val array = JSONArray(raw)
        val list = mutableListOf<DriveConnectionConfig>()
        for (i in 0 until array.length()) {
            list.add(DriveConnectionConfig.fromJson(array.getString(i)))
        }
        return list
    }

    fun saveDriveConnection(config: DriveConnectionConfig) {
        val list = getDriveConnections().filter { it.id != config.id }.toMutableList()
        list.add(config)
        val array = JSONArray()
        list.forEach { array.put(it.toJson()) }
        prefs.edit().putString(KEY_DRIVE, array.toString()).apply()
    }

    fun deleteDriveConnection(id: String) {
        val list = getDriveConnections().filter { it.id != id }
        val array = JSONArray()
        list.forEach { array.put(it.toJson()) }
        prefs.edit().putString(KEY_DRIVE, array.toString()).apply()
    }
}
