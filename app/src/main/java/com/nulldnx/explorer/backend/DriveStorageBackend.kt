package com.nulldnx.explorer.backend

import android.accounts.Account
import android.content.Context
import android.os.Build
import android.webkit.MimeTypeMap
import com.google.android.gms.auth.GoogleAuthUtil
import com.nulldnx.explorer.model.DriveConnectionConfig
import com.nulldnx.explorer.model.StorageBackendType
import com.nulldnx.explorer.model.StorageItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

class DriveStorageBackend(
    val config: DriveConnectionConfig,
    private val context: Context? = null
) : StorageBackend {

    override val type: StorageBackendType = StorageBackendType.DRIVE
    override val rootPath: String = "root"
    private val username: String = config.accountEmail.substringBefore('@').lowercase().ifBlank { "drive" }
    override val rootDisplayName: String = username

    private val folderMime = "application/vnd.google-apps.folder"

    private val parentMap = ConcurrentHashMap<String, String>()
    private val nameMap = ConcurrentHashMap<String, String>()
    private val pathToIdMap = ConcurrentHashMap<String, String>()

    init {
        nameMap["root"] = username
        pathToIdMap["root"] = "root"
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
                throw IOException("Google Drive HTTP error: ${conn.responseCode}")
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
            throw e
        }
    }

    private suspend fun resolveFolderId(path: String): String = withContext(Dispatchers.IO) {
        val clean = path.trim().removePrefix("/").removeSuffix("/")
        if (clean.isBlank() || clean == "root") return@withContext "root"

        pathToIdMap[clean]?.let { return@withContext it }

        if (!clean.contains('/')) {
            return@withContext clean
        }

        val segments = clean.split('/')
        var currentId = if (segments[0] == "root" || segments[0].isBlank()) "root" else segments[0]

        for (i in 1 until segments.size) {
            val segment = segments[i]
            if (segment.isBlank()) continue
            val pathKey = segments.subList(0, i + 1).joinToString("/")
            val cached = pathToIdMap[pathKey] ?: pathToIdMap["$currentId/$segment"]
            if (cached != null) {
                currentId = cached
            } else {
                val foundId = findFolderIdByName(currentId, segment)
                if (foundId != null) {
                    pathToIdMap[pathKey] = foundId
                    pathToIdMap["$currentId/$segment"] = foundId
                    parentMap[foundId] = currentId
                    nameMap[foundId] = segment
                    currentId = foundId
                } else {
                    val createdId = createFolderAndGetId(currentId, segment)
                    if (createdId != null) {
                        pathToIdMap[pathKey] = createdId
                        pathToIdMap["$currentId/$segment"] = createdId
                        currentId = createdId
                    }
                }
            }
        }
        currentId
    }

    private suspend fun findFolderIdByName(parentId: String, folderName: String): String? = withContext(Dispatchers.IO) {
        try {
            val escapedName = folderName.replace("\\", "\\\\").replace("'", "\\'")
            val query = "'$parentId' in parents and name = '$escapedName' and mimeType = '$folderMime' and trashed = false"
            val encodedQuery = URLEncoder.encode(query, "UTF-8")
            val url = URL("https://www.googleapis.com/drive/v3/files?q=$encodedQuery&fields=files(id,name)&pageSize=1")
            var conn = openConnection(url, "GET")
            if (conn.responseCode == 401) {
                refreshToken()
                conn = openConnection(url, "GET")
            }
            if (conn.responseCode == 200) {
                val response = conn.inputStream.bufferedReader().use { it.readText() }
                val files = JSONObject(response).optJSONArray("files")
                if (files != null && files.length() > 0) {
                    return@withContext files.getJSONObject(0).optString("id")
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun createFolderAndGetId(parentId: String, folderName: String): String? = withContext(Dispatchers.IO) {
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
                val respJson = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                val newId = respJson.optString("id")
                if (newId.isNotBlank()) {
                    parentMap[newId] = parentId
                    nameMap[newId] = folderName
                    return@withContext newId
                }
            }
            null
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    override suspend fun createFolder(parentPath: String, folderName: String): Boolean = withContext(Dispatchers.IO) {
        val parentId = resolveFolderId(parentPath)
        val newId = createFolderAndGetId(parentId, folderName)
        if (newId != null) {
            val pTrim = parentPath.trimEnd('/')
            pathToIdMap["$pTrim/$folderName".removePrefix("/")] = newId
            pathToIdMap["$parentId/$folderName"] = newId
            true
        } else {
            false
        }
    }

    override suspend fun createFile(parentPath: String, fileName: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val parentId = resolveFolderId(parentPath)
            val ext = fileName.substringAfterLast('.', "")
            val mimeType = if (ext.isNotEmpty()) {
                android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.lowercase())
                    ?: "application/octet-stream"
            } else {
                "application/octet-stream"
            }
            val os = createZeroByteFile(parentId, fileName, mimeType)
            if (os != null) {
                os.close()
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
                pathToIdMap.values.removeAll(listOf(item.path))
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

    private suspend fun findExistingFileId(parentId: String, fileName: String): String? = withContext(Dispatchers.IO) {
        try {
            val escapedName = fileName.replace("\\", "\\\\").replace("'", "\\'")
            val query = "'$parentId' in parents and name = '$escapedName' and mimeType != '$folderMime' and trashed = false"
            val encodedQuery = URLEncoder.encode(query, "UTF-8")
            val url = URL("https://www.googleapis.com/drive/v3/files?q=$encodedQuery&fields=files(id)&pageSize=1")
            var conn = openConnection(url, "GET")
            if (conn.responseCode == 401) {
                refreshToken()
                conn = openConnection(url, "GET")
            }
            if (conn.responseCode == 200) {
                val response = conn.inputStream.bufferedReader().use { it.readText() }
                val files = JSONObject(response).optJSONArray("files")
                if (files != null && files.length() > 0) {
                    return@withContext files.getJSONObject(0).optString("id")
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun createZeroByteFile(parentId: String, fileName: String, mimeType: String): OutputStream? = withContext(Dispatchers.IO) {
        try {
            val url = URL("https://www.googleapis.com/drive/v3/files")
            val body = JSONObject().apply {
                put("name", fileName)
                put("mimeType", mimeType)
                put("parents", org.json.JSONArray().put(parentId))
            }

            var conn = openConnection(url, "POST", "application/json; charset=UTF-8", doOutput = true)
            conn.outputStream.bufferedWriter().use { it.write(body.toString()) }

            if (conn.responseCode == 401) {
                refreshToken()
                conn = openConnection(url, "POST", "application/json; charset=UTF-8", doOutput = true)
                conn.outputStream.bufferedWriter().use { it.write(body.toString()) }
            }

            val ok = conn.responseCode in 200..299
            conn.disconnect()
            if (ok) {
                object : OutputStream() {
                    override fun write(b: Int) {}
                    override fun write(b: ByteArray, off: Int, len: Int) {}
                }
            } else {
                null
            }
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    private suspend fun openDirectResumableStream(
        parentId: String,
        fileName: String,
        mimeType: String,
        size: Long
    ): OutputStream? = withContext(Dispatchers.IO) {
        try {
            val initUrl = URL("https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable")
            val metadata = JSONObject().apply {
                put("name", fileName)
                put("parents", org.json.JSONArray().put(parentId))
            }

            var initConn = openConnection(initUrl, "POST", "application/json; charset=UTF-8", doOutput = true).apply {
                setRequestProperty("X-Upload-Content-Type", mimeType)
                setRequestProperty("X-Upload-Content-Length", size.toString())
            }
            initConn.outputStream.bufferedWriter().use { it.write(metadata.toString()) }

            if (initConn.responseCode == 401) {
                refreshToken()
                initConn = openConnection(initUrl, "POST", "application/json; charset=UTF-8", doOutput = true).apply {
                    setRequestProperty("X-Upload-Content-Type", mimeType)
                    setRequestProperty("X-Upload-Content-Length", size.toString())
                }
                initConn.outputStream.bufferedWriter().use { it.write(metadata.toString()) }
            }

            if (initConn.responseCode !in 200..299) {
                initConn.disconnect()
                return@withContext null
            }

            val sessionUrl = initConn.getHeaderField("Location")
            initConn.disconnect()
            if (sessionUrl.isNullOrBlank()) {
                return@withContext null
            }

            val putUrl = URL(sessionUrl)
            val putConn = (putUrl.openConnection() as HttpURLConnection).apply {
                requestMethod = "PUT"
                doOutput = true
                setRequestProperty("Content-Type", mimeType)
                setRequestProperty("Content-Range", "bytes 0-${size - 1}/$size")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
                    setFixedLengthStreamingMode(size)
                } else {
                    setFixedLengthStreamingMode(size.toInt())
                }
                connectTimeout = 30000
                readTimeout = 60000
            }

            val rawOut = putConn.outputStream

            object : OutputStream() {
                private var isClosed = false

                override fun write(b: Int) {
                    rawOut.write(b)
                }

                override fun write(b: ByteArray, off: Int, len: Int) {
                    rawOut.write(b, off, len)
                }

                override fun flush() {
                    rawOut.flush()
                }

                override fun close() {
                    if (isClosed) return
                    isClosed = true
                    try {
                        rawOut.close()
                        val code = putConn.responseCode
                        if (code !in 200..299) {
                            val err = try {
                                putConn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                            } catch (_: Exception) { "" }
                            throw IOException("Google Drive upload failed with HTTP $code: $err")
                        }
                    } finally {
                        putConn.disconnect()
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    private suspend fun uploadTempFileToDrive(
        parentId: String,
        fileName: String,
        mimeType: String,
        file: File,
        size: Long
    ) = withContext(Dispatchers.IO) {
        val stream = openDirectResumableStream(parentId, fileName, mimeType, size)
            ?: throw IOException("Failed to open Drive upload stream for temp file")
        stream.use { out ->
            FileInputStream(file).use { input ->
                val buf = ByteArray(64 * 1024)
                var read: Int
                while (input.read(buf).also { read = it } > 0) {
                    out.write(buf, 0, read)
                }
            }
        }
    }

    private suspend fun openBufferedTempStream(
        parentId: String,
        fileName: String,
        mimeType: String
    ): OutputStream? = withContext(Dispatchers.IO) {
        try {
            val cacheDir = context?.cacheDir ?: File(System.getProperty("java.io.tmpdir") ?: "/tmp")
            val tempFile = File.createTempFile("drive_up_", ".tmp", cacheDir)
            val fileOut = FileOutputStream(tempFile)

            object : OutputStream() {
                private var isClosed = false

                override fun write(b: Int) = fileOut.write(b)
                override fun write(b: ByteArray, off: Int, len: Int) = fileOut.write(b, off, len)
                override fun flush() = fileOut.flush()

                override fun close() {
                    if (isClosed) return
                    isClosed = true
                    fileOut.close()
                    try {
                        val fileSize = tempFile.length()
                        if (fileSize == 0L) {
                            kotlinx.coroutines.runBlocking(Dispatchers.IO) {
                                createZeroByteFile(parentId, fileName, mimeType)
                            }
                        } else {
                            kotlinx.coroutines.runBlocking(Dispatchers.IO) {
                                uploadTempFileToDrive(parentId, fileName, mimeType, tempFile, fileSize)
                            }
                        }
                    } finally {
                        tempFile.delete()
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    override suspend fun openOutputStream(path: String, size: Long): OutputStream? = withContext(Dispatchers.IO) {
        val cleanPath = path.trim().removePrefix("/")
        val (parentPart, fileName) = if (cleanPath.contains('/')) {
            cleanPath.substringBeforeLast('/') to cleanPath.substringAfterLast('/')
        } else {
            "root" to cleanPath
        }

        val parentId = resolveFolderId(parentPart)

        // Delete existing non-folder file with the same name if present to overwrite cleanly
        findExistingFileId(parentId, fileName)?.let { existingId ->
            try {
                val delUrl = URL("https://www.googleapis.com/drive/v3/files/$existingId")
                var delConn = openConnection(delUrl, "DELETE")
                if (delConn.responseCode == 401) {
                    refreshToken()
                    delConn = openConnection(delUrl, "DELETE")
                }
                delConn.responseCode
                delConn.disconnect()
            } catch (_: Exception) {}
        }

        val ext = fileName.substringAfterLast('.', "")
        val mimeType = if (ext.isNotEmpty()) {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.lowercase())
                ?: "application/octet-stream"
        } else {
            "application/octet-stream"
        }

        if (size == 0L) {
            return@withContext createZeroByteFile(parentId, fileName, mimeType)
        }

        if (size > 0L) {
            return@withContext openDirectResumableStream(parentId, fileName, mimeType, size)
        }

        return@withContext openBufferedTempStream(parentId, fileName, mimeType)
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
