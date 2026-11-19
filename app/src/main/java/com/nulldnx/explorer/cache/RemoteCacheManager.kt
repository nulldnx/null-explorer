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
        return File(dir, "${hash}_${item.size}_${item.lastModified}_${safeName}")
    }

    fun isCached(context: Context, item: StorageItem): Boolean {
        return getCachedFile(context, item) != null
    }

    fun getCachedFile(context: Context, item: StorageItem): File? {
        val dir = getCacheDir(context, item.backendType)
        val hash = hashPath(item.path)
        val safeName = sanitizeName(item.name)

        // 1. Check exact match: hash + size + lastModified + name
        val exactFile = File(dir, "${hash}_${item.size}_${item.lastModified}_${safeName}")
        if (exactFile.exists() && exactFile.length() > 0L) {
            if (item.size <= 0L || exactFile.length() == item.size) {
                return exactFile
            }
        }

        // 2. Fallback check: any existing non-tmp cache file for this item's hash with valid size
        val candidates = dir.listFiles { _, name ->
            name.startsWith("${hash}_") && !name.contains(".tmp")
        } ?: return null

        for (candidate in candidates) {
            if (candidate.exists() && candidate.length() > 0L) {
                if (item.size <= 0L || candidate.length() == item.size) {
                    return candidate
                }
            }
        }

        return null
    }

    suspend fun downloadToCache(
        context: Context,
        backend: StorageBackend,
        item: StorageItem
    ): File? = withContext(Dispatchers.IO) {
        val dir = getCacheDir(context, item.backendType)
        val hash = hashPath(item.path)
        val safeName = sanitizeName(item.name)
        val targetFile = File(dir, "${hash}_${item.size}_${item.lastModified}_${safeName}")
        val tempFile = File(dir, "download_${hash}_${System.currentTimeMillis()}.tmp")

        try {
            val inStream = backend.openInputStream(item.path) ?: return@withContext null
            inStream.use { input ->
                FileOutputStream(tempFile).use { output ->
                    input.copyTo(output)
                }
            }

            if (tempFile.length() == 0L) {
                tempFile.delete()
                return@withContext null
            }

            // Remove any older cached version of this item
            dir.listFiles { _, name ->
                name.startsWith("${hash}_") && !name.contains(".tmp")
            }?.forEach { it.delete() }

            if (tempFile.renameTo(targetFile)) {
                trimCacheIfNeeded(context)
                targetFile
            } else {
                // Fallback copy if renameTo fails across mounts
                tempFile.inputStream().use { input ->
                    targetFile.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
                tempFile.delete()
                trimCacheIfNeeded(context)
                targetFile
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
                .filter { it.isFile && !it.name.contains(".tmp") }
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
