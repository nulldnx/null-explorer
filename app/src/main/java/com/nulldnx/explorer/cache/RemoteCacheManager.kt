package com.nulldnx.explorer.cache

import android.content.Context
import com.nulldnx.explorer.backend.StorageBackend
import com.nulldnx.explorer.model.StorageBackendType
import com.nulldnx.explorer.model.StorageItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

object RemoteCacheManager {

    private const val MAX_CACHE_BYTES = 300L * 1024L * 1024L // 300 MB limit

    fun getCacheDir(context: Context, backendType: StorageBackendType): File {
        val dir = File(context.cacheDir, "remote_cache/${backendType.name.lowercase()}")
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    fun hashPath(path: String): String {
        val md = MessageDigest.getInstance("MD5")
        val digest = md.digest(path.toByteArray(Charsets.UTF_8))
        return digest.take(6).joinToString("") { "%02x".format(it) }
    }

    fun sanitizeName(name: String): String {
        return name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
    }

    fun getCacheFileTarget(context: Context, item: StorageItem): File {
        val dir = getCacheDir(context, item.backendType)
        val hash = hashPath(item.path)
        val safeName = sanitizeName(item.name)
        return File(dir, "${hash}_${safeName}")
    }

    fun getCachedFile(context: Context, item: StorageItem): File? {
        val file = getCacheFileTarget(context, item)
        if (!file.exists() || file.length() == 0L) {
            return null
        }

        // If server reported a valid size, compare it
        if (item.size > 0L && file.length() != item.size) {
            return null
        }

        // If server reported a newer lastModified, cache is stale
        if (item.lastModified > 0L && file.lastModified() < item.lastModified) {
            return null
        }

        return file
    }

    suspend fun downloadToCache(
        context: Context,
        backend: StorageBackend,
        item: StorageItem
    ): File? = withContext(Dispatchers.IO) {
        val targetFile = getCacheFileTarget(context, item)
        val tempFile = File(targetFile.parentFile, "${targetFile.name}.tmp_${System.currentTimeMillis()}")

        try {
            val inStream = backend.openInputStream(item.path) ?: return@withContext null
            inStream.use { input ->
                FileOutputStream(tempFile).use { output ->
                    input.copyTo(output)
                }
            }

            if (item.lastModified > 0L) {
                tempFile.setLastModified(item.lastModified)
            }

            if (targetFile.exists()) {
                targetFile.delete()
            }

            if (tempFile.renameTo(targetFile)) {
                trimCacheIfNeeded(context)
                targetFile
            } else {
                tempFile.delete()
                null
            }
        } catch (_: Exception) {
            if (tempFile.exists()) {
                tempFile.delete()
            }
            null
        }
    }

    fun trimCacheIfNeeded(context: Context, maxBytes: Long = MAX_CACHE_BYTES) {
        try {
            val baseDir = File(context.cacheDir, "remote_cache")
            if (!baseDir.exists()) return

            val allFiles = baseDir.walkTopDown()
                .filter { it.isFile && !it.name.contains(".tmp_") }
                .toList()

            var totalBytes = allFiles.sumOf { it.length() }
            if (totalBytes > maxBytes) {
                val sorted = allFiles.sortedBy { it.lastModified() }
                for (f in sorted) {
                    val len = f.length()
                    if (f.delete()) {
                        totalBytes -= len
                        if (totalBytes <= (maxBytes * 0.8).toLong()) {
                            break
                        }
                    }
                }
            }
        } catch (_: Exception) {}
    }

    fun clearRemoteCache(context: Context): Boolean {
        return try {
            val baseDir = File(context.cacheDir, "remote_cache")
            baseDir.deleteRecursively()
        } catch (_: Exception) {
            false
        }
    }
}
