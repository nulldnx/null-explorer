package com.nulldnx.explorer.backend

import android.accounts.Account
import android.content.Context
import com.google.android.gms.auth.GoogleAuthUtil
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
    val config: DriveConnectionConfig,
    private val context: Context? = null
) : StorageBackend {

    override val type: StorageBackendType = StorageBackendType.DRIVE
    override val rootPath: String = "root"
    private val username: String = config.accountEmail.substringBefore('@').lowercase().ifBlank { "drive" }
    override val rootDisplayName: String = username

    private val folderMime = "application/vnd.google-apps.folder"

    private val parentMap = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val nameMap = java.util.concurrent.ConcurrentHashMap<String, String>()

    init {
        nameMap["root"] = username
    }

    override fun getParentPath(currentPath: String): String? {
        val trimmed = if (currentPath.isBlank() || currentPath == "/") "root" else currentPath
        if (trimmed == "root") return null
        return parentMap[trimmed] ?: "root"
    }

    override fun getDisplayName(path: String): String {
        val trimmed = if (path.isBlank() || path == "/") "root" else path
        if (trimmed == "root") return rootDisplayName
        return nameMap[trimmed] ?: rootDisplayName
    }

    override fun getBreadcrumb(path: String): String {
        val trimmed = if (path.isBlank() || path == "/") "root" else path
        if (trimmed == "root") return rootDisplayName
        val parts = mutableListOf<String>()
        var curr: String? = trimmed
        val visited = mutableSetOf<String>()
        while (curr != null && curr != "root" && curr !in visited) {
            visited.add(curr)
            parts.add(0, nameMap[curr] ?: curr)
            curr = parentMap[curr]
        }
        return "$rootDisplayName > " + parts.joinToString(" > ")
    }

    @Volatile
    private var currentToken: String = config.accessToken

    private fun refreshToken(): String {
        val ctx = context ?: return currentToken
        if (config.accountEmail.isBlank()) return currentToken
        return try {
            GoogleAuthUtil.clearToken(ctx, currentToken)
            val scope = "oauth2:https://www.googleapis.com/auth/drive"
            val newToken = GoogleAuthUtil.getToken(ctx, Account(config.accountEmail, "com.google"), scope)
            currentToken = newToken
            newToken
        } catch (e: Exception) {
            currentToken
        }
    }

    private fun openConnection(url: URL, method: String, contentType: String? = null, doOutput: Boolean = false): HttpURLConnection {
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = method
            setRequestProperty("Authorization", "Bearer $currentToken")
            if (contentType != null) {
                setRequestProperty("Content-Type", contentType)
            }
            this.doOutput = doOutput
            connectTimeout = 10000
            readTimeout = 15000
        }
        return conn
    }

    override suspend fun listFiles(path: String, showHidden: Boolean): List<StorageItem> = withContext(Dispatchers.IO) {
        val folderId = if (path.isBlank() || path == "/") "root" else path
        try {
            val query = "'$folderId' in parents and trashed = false"
            val encodedQuery = URLEncoder.encode(query, "UTF-8")
            val url = URL("https://www.googleapis.com/drive/v3/files?q=$encodedQuery&fields=files(id,name,mimeType,size,modifiedTime,thumbnailLink)&pageSize=1000")

            var conn = openConnection(url, "GET")
            if (conn.responseCode == 401) {
                refreshToken()
                conn = openConnection(url, "GET")
            }

            if (conn.responseCode != 200) {
                return@withContext emptyList()
            }

            val response = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(response)
            val filesArray = json.optJSONArray("files") ?: return@withContext emptyList()

            val items = mutableListOf<StorageItem>()
            val dateFormatMillis = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
            val dateFormatSec = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)

            for (i in 0 until filesArray.length()) {
                val obj = filesArray.getJSONObject(i)
                val name = obj.optString("name")
                if (!showHidden && name.startsWith(".")) continue

                val id = obj.optString("id")
                val mime = obj.optString("mimeType")
                val isDir = mime == folderMime
                val size = obj.optLong("size", 0L)
                val modTimeStr = obj.optString("modifiedTime")
                val modTime = try {
                    dateFormatMillis.parse(modTimeStr)?.time
                } catch (_: Exception) {
                    try {
                        dateFormatSec.parse(modTimeStr)?.time ?: 0L
                    } catch (_: Exception) {
                        0L
                    }
                } ?: 0L
                val thumbLink = obj.optString("thumbnailLink", "")

                if (isDir) {
                    parentMap[id] = folderId
                    nameMap[id] = name
                }

                items.add(
                    StorageItem(
                        name = name,
                        path = id,
                        size = if (isDir) 0L else size,
                        lastModified = modTime,
                        isDirectory = isDir,
                        mimeType = mime,
                        backendType = StorageBackendType.DRIVE,
                        extra = thumbLink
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
            val body = JSONObject().apply {
                put("name", folderName)
                put("mimeType", folderMime)
                put("parents", org.json.JSONArray().put(parentId))
            }

            var conn = openConnection(url, "POST", "application/json; charset=UTF-8", doOutput = true)
            conn.outputStream.bufferedWriter().use { it.write(body.toString()) }

            if (conn.responseCode == 401) {
                refreshToken()
                conn = openConnection(url, "POST", "application/json; charset=UTF-8", doOutput = true)
                conn.outputStream.bufferedWriter().use { it.write(body.toString()) }
            }

            if (conn.responseCode in 200..299) {
                try {
                    val respJson = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                    val newId = respJson.optString("id")
                    if (newId.isNotBlank()) {
                        parentMap[newId] = parentId
                        nameMap[newId] = folderName
                    }
                } catch (e: Exception) {
                    // Ignore parse error
                }
                true
            } else {
                false
            }
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    override suspend fun delete(item: StorageItem): Boolean = withContext(Dispatchers.IO) {
        try {
            val url = URL("https://www.googleapis.com/drive/v3/files/${item.path}")
            var conn = openConnection(url, "DELETE")
            if (conn.responseCode == 401) {
                refreshToken()
                conn = openConnection(url, "DELETE")
            }
            val ok = conn.responseCode in 200..299
            if (ok) {
                parentMap.remove(item.path)
                nameMap.remove(item.path)
            }
            ok
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    override suspend fun rename(item: StorageItem, newName: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val url = URL("https://www.googleapis.com/drive/v3/files/${item.path}")
            val body = JSONObject().apply {
                put("name", newName)
            }

            var conn = openConnection(url, "PATCH", "application/json; charset=UTF-8", doOutput = true)
            conn.outputStream.bufferedWriter().use { it.write(body.toString()) }

            if (conn.responseCode == 401) {
                refreshToken()
                conn = openConnection(url, "PATCH", "application/json; charset=UTF-8", doOutput = true)
                conn.outputStream.bufferedWriter().use { it.write(body.toString()) }
            }

            val ok = conn.responseCode in 200..299
            if (ok) {
                nameMap[item.path] = newName
            }
            ok
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    override suspend fun openInputStream(path: String): InputStream? = withContext(Dispatchers.IO) {
        try {
            val url = URL("https://www.googleapis.com/drive/v3/files/$path?alt=media")
            var conn = openConnection(url, "GET")
            if (conn.responseCode == 401) {
                refreshToken()
                conn = openConnection(url, "GET")
            }
            if (conn.responseCode == 200) conn.inputStream else null
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    suspend fun openThumbnailStream(thumbnailUrl: String): InputStream? = withContext(Dispatchers.IO) {
        try {
            val url = URL(thumbnailUrl)
            var conn = openConnection(url, "GET")
            if (conn.responseCode == 401) {
                refreshToken()
                conn = openConnection(url, "GET")
            }
            if (conn.responseCode == 200) conn.inputStream else null
        } catch (e: Exception) {
            null
        }
    }

    override suspend fun openOutputStream(path: String): OutputStream? = withContext(Dispatchers.IO) {
        try {
            val url = URL("https://www.googleapis.com/upload/drive/v3/files?uploadType=media")
            var conn = openConnection(url, "POST", "application/octet-stream", doOutput = true)
            if (conn.responseCode == 401) {
                refreshToken()
                conn = openConnection(url, "POST", "application/octet-stream", doOutput = true)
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
            var conn = openConnection(url, "GET")
            if (conn.responseCode == 401) {
                refreshToken()
                conn = openConnection(url, "GET")
            }
            conn.responseCode == 200
        } catch (e: Exception) {
            false
        }
    }
}
