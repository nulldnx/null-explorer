package com.nulldnx.explorer.backend

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import com.nulldnx.explorer.model.SmbConnectionConfig
import com.nulldnx.explorer.model.StorageBackendType
import com.nulldnx.explorer.model.StorageItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import java.util.EnumSet

class SmbStorageBackend(
    val config: SmbConnectionConfig
) : StorageBackend {

    override val type: StorageBackendType = StorageBackendType.SMB
    override val rootPath: String = ""
    override val rootDisplayName: String = when {
        config.name.isNotBlank() && !config.name.contains('/') -> config.name
        config.user.isNotBlank() -> config.user.lowercase()
        else -> config.host
    }

    override fun getBreadcrumb(path: String): String {
        val trimmed = path.trim('/')
        return if (trimmed.isEmpty()) rootDisplayName else "$rootDisplayName > " + trimmed.replace("/", " > ")
    }

    private var smbClient: SMBClient? = null
    private var connection: Connection? = null
    private var session: Session? = null
    private var diskShare: DiskShare? = null

    private suspend fun getConnectedShare(): DiskShare = withContext(Dispatchers.IO) {
        val existing = diskShare
        if (existing != null && existing.isConnected) {
            return@withContext existing
        }

        val client = SMBClient()
        val conn = client.connect(config.host, config.port)
        val auth = if (config.isGuest || config.user.isBlank()) {
            AuthenticationContext.guest()
        } else {
            AuthenticationContext(config.user, config.password.toCharArray(), config.domain)
        }

        val sess = conn.authenticate(auth)
        val share = sess.connectShare(config.share) as DiskShare

        smbClient = client
        connection = conn
        session = sess
        diskShare = share
        share
    }

    override suspend fun listFiles(path: String, showHidden: Boolean): List<StorageItem> = withContext(Dispatchers.IO) {
        val share = getConnectedShare()
        val smbPath = path.trimStart('/')
        val list = share.list(smbPath)

        list.mapNotNull { info ->
            val name = info.fileName
            if (name == "." || name == "..") return@mapNotNull null
            if (!showHidden && name.startsWith(".")) return@mapNotNull null

            val isDir = (info.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value) != 0L
            val itemPath = if (smbPath.isEmpty()) name else "$smbPath/$name"

            StorageItem(
                name = name,
                path = itemPath,
                size = if (isDir) 0L else info.endOfFile,
                lastModified = info.lastWriteTime?.toEpochMillis() ?: 0L,
                isDirectory = isDir,
                backendType = StorageBackendType.SMB
            )
        }
    }

    override suspend fun createFolder(parentPath: String, folderName: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val share = getConnectedShare()
            val p = parentPath.trimStart('/')
            val target = if (p.isEmpty()) folderName else "$p/$folderName"
            share.mkdir(target)
            true
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    override suspend fun delete(item: StorageItem): Boolean = withContext(Dispatchers.IO) {
        try {
            val share = getConnectedShare()
            val p = item.path.trimStart('/')
            if (item.isDirectory) {
                share.rmdir(p, true)
            } else {
                share.rm(p)
            }
            true
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    override suspend fun rename(item: StorageItem, newName: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val share = getConnectedShare()
            val p = item.path.trimStart('/')
            val parent = p.substringBeforeLast('/', "")
            val target = if (parent.isEmpty()) newName else "$parent/$newName"
            val file = share.openFile(
                p,
                EnumSet.of(AccessMask.GENERIC_ALL),
                null,
                SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN,
                null
            )
            file.use {
                it.rename(target)
            }
            true
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    override suspend fun openInputStream(path: String): InputStream? = withContext(Dispatchers.IO) {
        try {
            val share = getConnectedShare()
            val p = path.trimStart('/')
            val file = share.openFile(
                p,
                EnumSet.of(AccessMask.GENERIC_READ),
                null,
                SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN,
                null
            )
            file.inputStream
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    override suspend fun openOutputStream(path: String): OutputStream? = withContext(Dispatchers.IO) {
        try {
            val share = getConnectedShare()
            val p = path.trimStart('/')
            val file = share.openFile(
                p,
                EnumSet.of(AccessMask.GENERIC_WRITE),
                null,
                SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OVERWRITE_IF,
                null
            )
            file.outputStream
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    override suspend fun exists(path: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val share = getConnectedShare()
            val p = path.trimStart('/')
            share.fileExists(p) || share.folderExists(p)
        } catch (e: Exception) {
            false
        }
    }

    override suspend fun disconnect(): Unit = withContext(Dispatchers.IO) {
        try {
            diskShare?.close()
            session?.close()
            connection?.close()
            smbClient?.close()
        } catch (e: Exception) {
            // Ignore
        } finally {
            diskShare = null
            session = null
            connection = null
            smbClient = null
        }
        Unit
    }
}
