package com.nulldnx.explorer.transfer

import com.nulldnx.explorer.backend.StorageBackend
import com.nulldnx.explorer.model.StorageItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream

data class ClipboardState(
    val items: List<StorageItem>,
    val sourceBackend: StorageBackend,
    val isCut: Boolean
)

object TransferManager {

    var clipboard: ClipboardState? = null

    suspend fun executePaste(
        targetBackend: StorageBackend,
        targetDirPath: String,
        onProgress: ((currentFile: String, copiedBytes: Long, totalItems: Int, currentItemIndex: Int) -> Unit)? = null
    ): Boolean = withContext(Dispatchers.IO) {
        val state = clipboard ?: return@withContext false
        val buffer = ByteArray(64 * 1024)
        var successAll = true

        state.items.forEachIndexed { index, item ->
            val targetPath = buildTargetPath(targetDirPath, item.name, targetBackend)
            var copiedBytes = 0L

            try {
                if (item.isDirectory) {
                    targetBackend.createFolder(targetDirPath, item.name)
                    // Recursive directory copy
                    copyDirectoryRecursive(
                        sourceBackend = state.sourceBackend,
                        sourceDirPath = item.path,
                        targetBackend = targetBackend,
                        targetDirPath = targetPath,
                        buffer = buffer
                    )
                } else {
                    val actualSize = if (item.size > 0L) {
                        item.size
                    } else if (state.sourceBackend.type == com.nulldnx.explorer.model.StorageBackendType.LOCAL) {
                        java.io.File(item.path).let { if (it.exists()) it.length() else 0L }
                    } else {
                        item.size
                    }
                    val inStream = state.sourceBackend.openInputStream(item.path)
                    val outStream = targetBackend.openOutputStream(targetPath, actualSize)

                    if (inStream != null && outStream != null) {
                        inStream.use { input ->
                            outStream.use { output ->
                                var len: Int
                                while (input.read(buffer).also { len = it } > 0) {
                                    output.write(buffer, 0, len)
                                    copiedBytes += len
                                    onProgress?.invoke(item.name, copiedBytes, state.items.size, index + 1)
                                }
                            }
                        }
                    } else {
                        successAll = false
                    }
                }

                if (state.isCut && successAll) {
                    state.sourceBackend.delete(item)
                }
            } catch (e: Exception) {
                e.printStackTrace()
                successAll = false
            }
        }

        if (state.isCut && successAll) {
            clipboard = null
        }
        successAll
    }

    private suspend fun copyDirectoryRecursive(
        sourceBackend: StorageBackend,
        sourceDirPath: String,
        targetBackend: StorageBackend,
        targetDirPath: String,
        buffer: ByteArray
    ) {
        val children = sourceBackend.listFiles(sourceDirPath, showHidden = true)
        for (child in children) {
            val childTargetPath = buildTargetPath(targetDirPath, child.name, targetBackend)
            if (child.isDirectory) {
                targetBackend.createFolder(targetDirPath, child.name)
                copyDirectoryRecursive(sourceBackend, child.path, targetBackend, childTargetPath, buffer)
            } else {
                val actualSize = if (child.size > 0L) {
                    child.size
                } else if (sourceBackend.type == com.nulldnx.explorer.model.StorageBackendType.LOCAL) {
                    java.io.File(child.path).let { if (it.exists()) it.length() else 0L }
                } else {
                    child.size
                }
                val input = sourceBackend.openInputStream(child.path)
                val output = targetBackend.openOutputStream(childTargetPath, actualSize)
                if (input != null && output != null) {
                    input.use { inS ->
                        output.use { outS ->
                            var len: Int
                            while (inS.read(buffer).also { len = it } > 0) {
                                outS.write(buffer, 0, len)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun buildTargetPath(parent: String, name: String, _backend: StorageBackend): String {
        val trimmed = parent.trimEnd('/')
        return if (trimmed.isEmpty()) "/$name" else "$trimmed/$name"
    }
}
