package com.nulldnx.explorer.backend

import com.nulldnx.explorer.model.FtpConnectionConfig
import com.nulldnx.explorer.model.StorageBackendType
import com.nulldnx.explorer.model.StorageItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPReply
import java.io.InputStream
import java.io.OutputStream

class FtpStorageBackend(
    val config: FtpConnectionConfig
) : StorageBackend {

    override val type: StorageBackendType = StorageBackendType.FTP
    override val rootPath: String = "/"
    override val rootDisplayName: String = config.name.ifBlank { config.host }

    private var client: FTPClient? = null

    private suspend fun getConnectedClient(): FTPClient = withContext(Dispatchers.IO) {
        val existing = client
        if (existing != null && existing.isConnected && existing.isAvailable) {
            try {
                if (existing.sendNoOp()) {
                    return@withContext existing
                }
            } catch (_: Exception) {}
        }

        try {
            client?.disconnect()
        } catch (_: Exception) {}
        client = null

        val ftp = FTPClient().apply {
            setConnectTimeout(10000)
            setDefaultTimeout(10000)
            setDataTimeout(10000)
            controlEncoding = "UTF-8"
        }

        ftp.connect(config.host, config.port)
        val reply = ftp.replyCode
        if (!FTPReply.isPositiveCompletion(reply)) {
            ftp.disconnect()
            throw IllegalStateException("FTP connection refused: $reply")
        }

        val user = if (config.user.isBlank()) "anonymous" else config.user
        val pass = if (config.user.isBlank()) "" else config.password
        if (!ftp.login(user, pass)) {
            ftp.disconnect()
            throw IllegalStateException("FTP login failed for $user")
        }

        ftp.setFileType(FTP.BINARY_FILE_TYPE)
        if (config.isPassive) {
            ftp.enterLocalPassiveMode()
        }

        client = ftp
        ftp
    }

    override suspend fun listFiles(path: String, showHidden: Boolean): List<StorageItem> = withContext(Dispatchers.IO) {
        val ftp = getConnectedClient()
        val files = try {
            ftp.listFiles(path)
        } catch (e: Exception) {
            disconnect()
            val retryFtp = getConnectedClient()
            retryFtp.listFiles(path)
        } ?: return@withContext emptyList()

        val normalizedPath = if (path.endsWith("/")) path.dropLast(1) else path

        files.mapNotNull { f ->
            val name = f.name
            if (name == "." || name == "..") return@mapNotNull null
            if (!showHidden && name.startsWith(".")) return@mapNotNull null

            val itemPath = if (normalizedPath.isEmpty() || normalizedPath == "/") "/$name" else "$normalizedPath/$name"
            StorageItem(
                name = name,
                path = itemPath,
                size = if (f.isDirectory) 0L else f.size,
                lastModified = f.timestamp?.timeInMillis ?: 0L,
                isDirectory = f.isDirectory,
                backendType = StorageBackendType.FTP
            )
        }
    }

    override suspend fun createFolder(parentPath: String, folderName: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val ftp = getConnectedClient()
            val target = if (parentPath.endsWith("/")) "$parentPath$folderName" else "$parentPath/$folderName"
            ftp.makeDirectory(target)
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    override suspend fun createFile(parentPath: String, fileName: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val ftp = getConnectedClient()
            val target = if (parentPath.endsWith("/")) "$parentPath$fileName" else "$parentPath/$fileName"
            val os = ftp.storeFileStream(target)
            if (os != null) {
                os.close()
                ftp.completePendingCommand()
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
            val ftp = getConnectedClient()
            if (item.isDirectory) {
                deleteDirectoryRecursive(ftp, item.path)
            } else {
                ftp.deleteFile(item.path)
            }
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    private fun deleteDirectoryRecursive(ftp: FTPClient, path: String): Boolean {
        val files = ftp.listFiles(path) ?: return false
        for (f in files) {
            if (f.name == "." || f.name == "..") continue
            val subPath = "$path/${f.name}"
            if (f.isDirectory) {
                deleteDirectoryRecursive(ftp, subPath)
            } else {
                ftp.deleteFile(subPath)
            }
        }
        return ftp.removeDirectory(path)
    }

    override suspend fun rename(item: StorageItem, newName: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val ftp = getConnectedClient()
            val parent = item.path.substringBeforeLast('/', "")
            val newPath = if (parent.isEmpty()) "/$newName" else "$parent/$newName"
            ftp.rename(item.path, newPath)
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    override suspend fun openInputStream(path: String): InputStream? = withContext(Dispatchers.IO) {
        try {
            val ftp = getConnectedClient()
            ftp.retrieveFileStream(path)
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    override suspend fun openOutputStream(path: String, size: Long): OutputStream? = withContext(Dispatchers.IO) {
        try {
            val ftp = getConnectedClient()
            ftp.storeFileStream(path)
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    override suspend fun exists(path: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val ftp = getConnectedClient()
            val files = ftp.listFiles(path)
            files != null && files.isNotEmpty()
        } catch (e: Exception) {
            false
        }
    }

    override suspend fun disconnect(): Unit = withContext(Dispatchers.IO) {
        try {
            client?.let {
                if (it.isConnected) {
                    it.logout()
                    it.disconnect()
                }
            }
        } catch (e: Exception) {
            // Ignore disconnect errors
        } finally {
            client = null
        }
        Unit
    }
}
