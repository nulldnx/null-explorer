package com.nulldnx.explorer.backend

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2CreateOptions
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

    private suspend fun getConnectedShare(forceReconnect: Boolean = false): DiskShare = withContext(Dispatchers.IO) {
        if (!forceReconnect) {
            val existing = diskShare
            if (existing != null && existing.isConnected) {
                return@withContext existing
            }
        }

        disconnect()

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

    private fun isConnectionResetOrClosed(e: Throwable): Boolean {
        var curr: Throwable? = e
        while (curr != null) {
            val msg = curr.message?.lowercase() ?: ""
            val cls = curr.javaClass.name.lowercase()
            if (cls.contains("transportexception") ||
                cls.contains("socketexception") ||
                cls.contains("econnreset") ||
                cls.contains("brokenpipe") ||
                msg.contains("connection reset") ||
                msg.contains("broken pipe") ||
                msg.contains("socket closed") ||
                msg.contains("connection closed") ||
                msg.contains("transport error")
            ) {
                return true
            }
            curr = curr.cause
        }
        return false
    }

    private fun toSmbPath(path: String): String = path.replace('/', '\\').trim('\\')

    override suspend fun listFiles(path: String, showHidden: Boolean): List<StorageItem> = withContext(Dispatchers.IO) {
        val smbPath = toSmbPath(path)
        val list = try {
            val share = getConnectedShare()
            share.list(smbPath)
        } catch (e: Exception) {
            if (isConnectionResetOrClosed(e)) {
                disconnect()
                val retryShare = getConnectedShare(forceReconnect = true)
                retryShare.list(smbPath)
            } else {
                throw e
            }
        }

        list.mapNotNull { info ->
            val name = info.fileName
            if (name == "." || name == "..") return@mapNotNull null
            if (!showHidden && name.startsWith(".")) return@mapNotNull null

            val isDir = (info.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value) != 0L
            val normalizedParent = path.trim('/')
            val itemPath = if (normalizedParent.isEmpty()) name else "$normalizedParent/$name"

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
            val p = toSmbPath(parentPath)
            val target = if (p.isEmpty()) folderName else "$p\\$folderName"
            share.mkdir(target)
            true
        } catch (e: Exception) {
            if (isConnectionResetOrClosed(e)) disconnect()
            false
        }
    }

    override suspend fun createFile(parentPath: String, fileName: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val share = getConnectedShare()
            val p = toSmbPath(parentPath)
            val target = if (p.isEmpty()) fileName else "$p\\$fileName"
            val file = share.openFile(
                target,
                EnumSet.of(AccessMask.GENERIC_WRITE),
                null,
                SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_CREATE,
                null
            )
            file.close()
            true
        } catch (e: Exception) {
            if (isConnectionResetOrClosed(e)) disconnect()
            false
        }
    }

    override suspend fun delete(item: StorageItem): Boolean = withContext(Dispatchers.IO) {
        try {
            val share = getConnectedShare()
            val p = toSmbPath(item.path)
            if (item.isDirectory) {
                try {
                    share.rmdir(p, true)
                } catch (e: Exception) {
                    val dir = share.openDirectory(
                        p,
                        EnumSet.of(AccessMask.DELETE),
                        null,
                        SMB2ShareAccess.ALL,
                        SMB2CreateDisposition.FILE_OPEN,
                        EnumSet.of(SMB2CreateOptions.FILE_DIRECTORY_FILE, SMB2CreateOptions.FILE_DELETE_ON_CLOSE)
                    )
                    dir.close()
                }
            } else {
                try {
                    share.rm(p)
                } catch (e: Exception) {
                    try {
                        val file = share.openFile(
                            p,
                            EnumSet.of(AccessMask.DELETE),
                            null,
                            SMB2ShareAccess.ALL,
                            SMB2CreateDisposition.FILE_OPEN,
                            EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE)
                        )
                        file.use {
                            it.deleteOnClose()
                        }
                    } catch (e2: Exception) {
                        val file = share.openFile(
                            p,
                            EnumSet.of(AccessMask.DELETE),
                            null,
                            SMB2ShareAccess.ALL,
                            SMB2CreateDisposition.FILE_OPEN,
                            EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE, SMB2CreateOptions.FILE_DELETE_ON_CLOSE)
                        )
                        file.close()
                    }
                }
            }
            true
        } catch (e: Exception) {
            if (isConnectionResetOrClosed(e)) disconnect()
            false
        }
    }

    override suspend fun rename(item: StorageItem, newName: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val share = getConnectedShare()
            val p = toSmbPath(item.path)
            val parent = p.substringBeforeLast('\\', "")
            val target = if (parent.isEmpty()) newName else "$parent\\$newName"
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
            if (isConnectionResetOrClosed(e)) disconnect()
            false
        }
    }

    override suspend fun openInputStream(path: String): InputStream? = withContext(Dispatchers.IO) {
        try {
            val share = getConnectedShare()
            val p = toSmbPath(path)
            val file = try {
                share.openFile(
                    p,
                    EnumSet.of(AccessMask.GENERIC_READ),
                    null,
                    SMB2ShareAccess.ALL,
                    SMB2CreateDisposition.FILE_OPEN,
                    null
                )
            } catch (e: Exception) {
                share.openFile(
                    p,
                    EnumSet.of(AccessMask.FILE_READ_DATA),
                    null,
                    SMB2ShareAccess.ALL,
                    SMB2CreateDisposition.FILE_OPEN,
                    null
                )
            }
            val stream = file.inputStream
            object : java.io.FilterInputStream(stream) {
                override fun close() {
                    try {
                        super.close()
                    } finally {
                        try { file.close() } catch (ignored: Exception) {}
                    }
                }
            }
        } catch (e: Exception) {
            if (isConnectionResetOrClosed(e)) disconnect()
            null
        }
    }

    override suspend fun openOutputStream(path: String, size: Long): OutputStream? = withContext(Dispatchers.IO) {
        try {
            val share = getConnectedShare()
            val p = toSmbPath(path)
            val file = share.openFile(
                p,
                EnumSet.of(AccessMask.GENERIC_WRITE),
                null,
                SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OVERWRITE_IF,
                null
            )
            val stream = file.outputStream
            object : java.io.FilterOutputStream(stream) {
                override fun close() {
                    try {
                        super.close()
                    } finally {
                        try { file.close() } catch (ignored: Exception) {}
                    }
                }
            }
        } catch (e: Exception) {
            if (isConnectionResetOrClosed(e)) disconnect()
            null
        }
    }

    override suspend fun exists(path: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val share = getConnectedShare()
            val p = toSmbPath(path)
            share.fileExists(p) || share.folderExists(p)
        } catch (e: Exception) {
            if (isConnectionResetOrClosed(e)) disconnect()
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
