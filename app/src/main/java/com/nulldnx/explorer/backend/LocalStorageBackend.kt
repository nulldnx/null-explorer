package com.nulldnx.explorer.backend

import android.content.Context
import android.os.Environment
import com.nulldnx.explorer.model.StorageBackendType
import com.nulldnx.explorer.model.StorageItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream

class LocalStorageBackend(
    private val context: Context,
    override val rootPath: String = Environment.getExternalStorageDirectory().absolutePath,
    override val rootDisplayName: String = "Internal"
) : StorageBackend {

    override val type: StorageBackendType = StorageBackendType.LOCAL

    override suspend fun listFiles(path: String, showHidden: Boolean): List<StorageItem> = withContext(Dispatchers.IO) {
        val dir = File(path)
        if (!dir.exists() || !dir.isDirectory) return@withContext emptyList()

        val files = dir.listFiles() ?: return@withContext emptyList()
        files.mapNotNull { file ->
            if (!showHidden && file.name.startsWith(".")) {
                null
            } else {
                StorageItem(
                    name = file.name,
                    path = file.absolutePath,
                    size = if (file.isDirectory) 0L else file.length(),
                    lastModified = file.lastModified(),
                    isDirectory = file.isDirectory,
                    backendType = StorageBackendType.LOCAL
                )
            }
        }
    }

    override suspend fun createFolder(parentPath: String, folderName: String): Boolean = withContext(Dispatchers.IO) {
        val target = File(parentPath, folderName)
        if (target.exists()) false else target.mkdirs()
    }

    override suspend fun createFile(parentPath: String, fileName: String): Boolean = withContext(Dispatchers.IO) {
        val target = File(parentPath, fileName)
        if (target.exists()) false else target.createNewFile()
    }

    override suspend fun delete(item: StorageItem): Boolean = withContext(Dispatchers.IO) {
        val file = File(item.path)
        if (!file.exists()) return@withContext true
        if (file.isDirectory) {
            file.deleteRecursively()
        } else {
            file.delete()
        }
    }

    override suspend fun rename(item: StorageItem, newName: String): Boolean = withContext(Dispatchers.IO) {
        val file = File(item.path)
        val target = File(file.parentFile, newName)
        if (target.exists()) false else file.renameTo(target)
    }

    override suspend fun openInputStream(path: String): InputStream = withContext(Dispatchers.IO) {
        FileInputStream(File(path))
    }

    override suspend fun openOutputStream(path: String, size: Long): OutputStream = withContext(Dispatchers.IO) {
        val file = File(path)
        file.parentFile?.mkdirs()
        FileOutputStream(file)
    }

    override suspend fun exists(path: String): Boolean = withContext(Dispatchers.IO) {
        File(path).exists()
    }
}
