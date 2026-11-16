package com.nulldnx.explorer.backend

import com.nulldnx.explorer.model.StorageBackendType
import com.nulldnx.explorer.model.StorageItem
import java.io.InputStream
import java.io.OutputStream

interface StorageBackend {
    val type: StorageBackendType
    val rootPath: String
    val rootDisplayName: String

    suspend fun listFiles(path: String, showHidden: Boolean): List<StorageItem>
    suspend fun createFolder(parentPath: String, folderName: String): Boolean
    suspend fun delete(item: StorageItem): Boolean
    suspend fun rename(item: StorageItem, newName: String): Boolean
    suspend fun openInputStream(path: String): InputStream?
    suspend fun openOutputStream(path: String): OutputStream?
    suspend fun exists(path: String): Boolean
    suspend fun disconnect() {}
}
