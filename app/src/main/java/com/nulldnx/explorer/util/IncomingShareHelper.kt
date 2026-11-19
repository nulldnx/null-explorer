package com.nulldnx.explorer.util

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.nulldnx.explorer.backend.StorageBackend
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class IncomingSharedItem(
    val name: String,
    val size: Long,
    val uri: Uri? = null,
    val rawBytes: ByteArray? = null
)

object IncomingShareHelper {

    fun parseIncomingIntent(context: Context, intent: Intent?): List<IncomingSharedItem> {
        if (intent == null) return emptyList()
        val action = intent.action ?: return emptyList()

        return when (action) {
            Intent.ACTION_SEND -> {
                val uri = getUriFromSendIntent(intent)
                if (uri != null) {
                    val name = getDisplayName(context, uri)
                    val size = getFileSize(context, uri)
                    listOf(IncomingSharedItem(name = name, size = size, uri = uri))
                } else {
                    val text = intent.getStringExtra(Intent.EXTRA_TEXT)
                    if (!text.isNullOrBlank()) {
                        val bytes = text.toByteArray(Charsets.UTF_8)
                        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim()?.ifBlank { null }
                        val safeSubject = if (subject != null) sanitizeFileName(subject) else null
                        val name = if (!safeSubject.isNullOrBlank()) "$safeSubject.txt" else "shared_note_$timestamp.txt"
                        listOf(IncomingSharedItem(name = name, size = bytes.size.toLong(), rawBytes = bytes))
                    } else {
                        emptyList()
                    }
                }
            }

            Intent.ACTION_SEND_MULTIPLE -> {
                val uris = getUrisFromSendMultipleIntent(intent)
                uris.mapNotNull { uri ->
                    val name = getDisplayName(context, uri)
                    val size = getFileSize(context, uri)
                    IncomingSharedItem(name = name, size = size, uri = uri)
                }
            }

            else -> emptyList()
        }
    }

    private fun getUriFromSendIntent(intent: Intent): Uri? {
        val stream = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
        if (stream != null) return stream

        val clipData = intent.clipData
        if (clipData != null && clipData.itemCount > 0) {
            return clipData.getItemAt(0).uri
        }
        return intent.data
    }

    private fun getUrisFromSendMultipleIntent(intent: Intent): List<Uri> {
        val list = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
        }
        if (!list.isNullOrEmpty()) return list.filterNotNull()

        val clipData = intent.clipData
        if (clipData != null && clipData.itemCount > 0) {
            val result = mutableListOf<Uri>()
            for (i in 0 until clipData.itemCount) {
                clipData.getItemAt(i).uri?.let { result.add(it) }
            }
            if (result.isNotEmpty()) return result
        }
        return emptyList()
    }

    fun getDisplayName(context: Context, uri: Uri): String {
        var result: String? = null
        if (uri.scheme == ContentResolver.SCHEME_CONTENT) {
            try {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (index != -1) {
                            result = cursor.getString(index)
                        }
                    }
                }
            } catch (_: Exception) {}
        }

        if (result.isNullOrBlank()) {
            val path = uri.path
            if (!path.isNullOrBlank()) {
                val cut = path.lastIndexOf('/')
                if (cut != -1) {
                    result = path.substring(cut + 1)
                }
            }
        }

        val mime = try {
            context.contentResolver.getType(uri)
        } catch (_: Exception) {
            null
        }

        if (result.isNullOrBlank()) {
            val ext = if (!mime.isNullOrBlank()) {
                MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "bin"
            } else {
                "bin"
            }
            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            result = "shared_$timestamp.$ext"
        }

        if (!result!!.contains('.') && !mime.isNullOrBlank()) {
            val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
            if (!ext.isNullOrBlank()) {
                result = "$result.$ext"
            }
        }

        return sanitizeFileName(result!!)
    }

    fun getFileSize(context: Context, uri: Uri): Long {
        if (uri.scheme == ContentResolver.SCHEME_CONTENT) {
            try {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (index != -1) {
                            return cursor.getLong(index)
                        }
                    }
                }
            } catch (_: Exception) {}
        }
        return -1L
    }

    fun sanitizeFileName(name: String): String {
        return name.replace(Regex("[/\\\\:*?\"<>|]"), "_").trim()
    }

    suspend fun resolveUniqueTargetPath(backend: StorageBackend, dirPath: String, fileName: String): String = withContext(Dispatchers.IO) {
        val trimmed = dirPath.trimEnd('/')
        val basePath = if (trimmed.isEmpty()) "/$fileName" else "$trimmed/$fileName"

        try {
            if (!backend.exists(basePath)) {
                return@withContext basePath
            }
        } catch (_: Exception) {
            return@withContext basePath
        }

        val dotIndex = fileName.lastIndexOf('.')
        val nameWithoutExt = if (dotIndex > 0) fileName.substring(0, dotIndex) else fileName
        val ext = if (dotIndex > 0) fileName.substring(dotIndex) else ""

        var counter = 1
        while (counter < 100) {
            val candidateName = "$nameWithoutExt ($counter)$ext"
            val candidatePath = if (trimmed.isEmpty()) "/$candidateName" else "$trimmed/$candidateName"
            try {
                if (!backend.exists(candidatePath)) {
                    return@withContext candidatePath
                }
            } catch (_: Exception) {
                return@withContext candidatePath
            }
            counter++
        }
        basePath
    }

    suspend fun saveItemToBackend(
        context: Context,
        item: IncomingSharedItem,
        backend: StorageBackend,
        targetPath: String
    ): Boolean = withContext(Dispatchers.IO) {
        val inStream: InputStream = try {
            when {
                item.uri != null -> context.contentResolver.openInputStream(item.uri)
                item.rawBytes != null -> ByteArrayInputStream(item.rawBytes)
                else -> null
            }
        } catch (e: Exception) {
            e.printStackTrace()
            null
        } ?: return@withContext false

        val outStream = try {
            backend.openOutputStream(targetPath, item.size)
        } catch (e: Exception) {
            e.printStackTrace()
            null
        } ?: run {
            try { inStream.close() } catch (_: Exception) {}
            return@withContext false
        }

        try {
            inStream.use { input ->
                outStream.use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var bytesRead: Int
                    while (input.read(buffer).also { bytesRead = it } != -1) {
                        output.write(buffer, 0, bytesRead)
                    }
                    output.flush()
                }
            }
            true
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }
}
