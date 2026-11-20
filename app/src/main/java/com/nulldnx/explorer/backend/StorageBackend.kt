package com.nulldnx.explorer.backend

import com.nulldnx.explorer.model.StorageBackendType
import com.nulldnx.explorer.model.StorageItem
import java.io.InputStream
import java.io.OutputStream

interface StorageBackend {
    val type: StorageBackendType
    val rootPath: String
    val rootDisplayName: String

    suspend fun listFiles(path: String, showHidden: Boolean = false): List<StorageItem>
    suspend fun createFolder(parentPath: String, folderName: String): Boolean
    suspend fun createFile(parentPath: String, fileName: String): Boolean {
        val targetPath = if (parentPath.endsWith("/")) "$parentPath$fileName" else "$parentPath/$fileName"
        return try {
            val os = openOutputStream(targetPath, 0L)
            if (os != null) {
                os.close()
                true
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }
    }
    suspend fun delete(item: StorageItem): Boolean
    suspend fun rename(item: StorageItem, newName: String): Boolean
    suspend fun openInputStream(path: String): InputStream?
    suspend fun openOutputStream(path: String, size: Long = -1L): OutputStream?
    suspend fun exists(path: String): Boolean
    suspend fun disconnect() {}

    fun getParentPath(currentPath: String): String? {
        val trimmed = currentPath.trimEnd('/')
        if (trimmed.isEmpty() || trimmed == rootPath.trimEnd('/')) return null
        val parent = trimmed.substringBeforeLast('/', "")
        return if (parent.isEmpty()) {
            if (type == StorageBackendType.LOCAL) rootPath else "/"
        } else parent
    }

    fun getDisplayName(path: String): String {
        val trimmed = path.trimEnd('/')
        val root = rootPath.trimEnd('/')
        return if (trimmed.isEmpty() || trimmed == root) {
            rootDisplayName
        } else {
            trimmed.substringAfterLast('/')
        }
    }

    fun getBreadcrumb(path: String): String {
        if (type == StorageBackendType.LOCAL) {
            val root = rootPath.trimEnd('/')
            val current = path.trimEnd('/')
            if (current == root || current.isEmpty()) return rootDisplayName
            val rel = current.removePrefix(root).trim('/')
            return if (rel.isEmpty()) rootDisplayName else "$rootDisplayName > " + rel.replace("/", " > ")
        }
        return path
    }
}
