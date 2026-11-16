package com.nulldnx.explorer.backend

import com.nulldnx.explorer.model.DriveConnectionConfig
import com.nulldnx.explorer.model.StorageBackendType
import com.nulldnx.explorer.model.StorageItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale

class DriveStorageBackend(
    val config: DriveConnectionConfig
) : StorageBackend {

    override val type: StorageBackendType = StorageBackendType.DRIVE
    override val rootPath: String = "root"
    override val rootDisplayName: String = "Google Drive (${config.accountEmail.ifBlank { "Mi Unidad" }})"

    private val folderMime = "application/vnd.google-apps.folder"

    override suspend fun listFiles(path: String, showHidden: Boolean): List<StorageItem> = withContext(Dispatchers.IO) {
        val folderId = if (path.isBlank() || path == "/") "root" else path
        try {
            val query = "'$folderId' in parents and trashed = false"
            val encodedQuery = URLEncoder.encode(query, "UTF-8")
            val url = URL("https://www.googleapis.com/drive/v3/files?q=$encodedQuery&fields=files(id,name,mimeType,size,modifiedTime)&pageSize=1000")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("Authorization", "Bearer ${config.accessToken}")
                connectTimeout = 10000
                readTimeout = 15000
            }

            if (conn.responseCode != 200) {
                return@withContext emptyList()
            }

            val response = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(response)
            val filesArray = json.optJSONArray("files") ?: return@withContext emptyList()

            val items = mutableListOf<StorageItem>()
            val dateFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)

            for (i in 0 until filesArray.length()) {
                val obj = filesArray.getJSONObject(i)
                val name = obj.optString("name")
                if (!showHidden && name.startsWith(".")) continue

                val id = obj.optString("id")
                val mime = obj.optString("mimeType")
                val isDir = mime == folderMime
                val size = obj.optLong("size", 0L)
                val modTimeStr = obj.optString("modifiedTime")
                val modTime = try { dateFormat.parse(modTimeStr)?.time ?: 0L } catch (e: Exception) { 0L }

                items.add(
                    StorageItem(
                        name = name,
                        path = id,
                        size = if (isDir) 0L else size,
                        lastModified = modTime,
                        isDirectory = isDir,
                        mimeType = mime,
                        backendType = StorageBackendType.DRIVE
                    )
                )
            }
            items
        } catch (e: Exception) {
            e.printStackTrace()
            emptyList()
        }
    }

    override suspend fun createFolder(parentPath: String, folderName: String): Boolean = withContext(Dispatchers.IO) {
        val parentId = if (parentPath.isBlank() || parentPath == "/") "root" else parentPath
        try {
            val url = URL("https://www.googleapis.com/drive/v3/files")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Authorization", "Bearer ${config.accessToken}")
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                doOutput = true
                connectTimeout = 10000
                readTimeout = 10000
            }

            val body = JSONObject().apply {
                put("name", folderName)
                put("mimeType", folderMime)
                put("parents", org.json.JSONArray().put(parentId))
            }

            conn.outputStream.bufferedWriter().use { it.write(body.toString()) }
            conn.responseCode in 200..299
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    override suspend fun delete(item: StorageItem): Boolean = withContext(Dispatchers.IO) {
        try {
            val url = URL("https://www.googleapis.com/drive/v3/files/${item.path}")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "DELETE"
                setRequestProperty("Authorization", "Bearer ${config.accessToken}")
                connectTimeout = 10000
                readTimeout = 10000
            }
            conn.responseCode in 200..299
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    override suspend fun rename(item: StorageItem, newName: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val url = URL("https://www.googleapis.com/drive/v3/files/${item.path}")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "PATCH"
                setRequestProperty("Authorization", "Bearer ${config.accessToken}")
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                doOutput = true
                connectTimeout = 10000
                readTimeout = 10000
            }

            val body = JSONObject().apply {
                put("name", newName)
            }

            conn.outputStream.bufferedWriter().use { it.write(body.toString()) }
            conn.responseCode in 200..299
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    override suspend fun openInputStream(path: String): InputStream? = withContext(Dispatchers.IO) {
        try {
            val url = URL("https://www.googleapis.com/drive/v3/files/$path?alt=media")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("Authorization", "Bearer ${config.accessToken}")
                connectTimeout = 10000
                readTimeout = 30000
            }
            if (conn.responseCode == 200) conn.inputStream else null
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    override suspend fun openOutputStream(path: String): OutputStream? = withContext(Dispatchers.IO) {
        // Upload to Drive file endpoint
        try {
            val url = URL("https://www.googleapis.com/upload/drive/v3/files?uploadType=media")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Authorization", "Bearer ${config.accessToken}")
                setRequestProperty("Content-Type", "application/octet-stream")
                doOutput = true
                connectTimeout = 10000
            }
            conn.outputStream
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    override suspend fun exists(path: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val url = URL("https://www.googleapis.com/drive/v3/files/$path?fields=id")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("Authorization", "Bearer ${config.accessToken}")
                connectTimeout = 5000
            }
            conn.responseCode == 200
        } catch (e: Exception) {
            false
        }
    }
}
