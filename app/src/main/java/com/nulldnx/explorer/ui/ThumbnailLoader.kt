package com.nulldnx.explorer.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.os.ParcelFileDescriptor
import android.util.LruCache
import com.nulldnx.explorer.backend.DriveStorageBackend
import com.nulldnx.explorer.backend.StorageBackend
import com.nulldnx.explorer.model.StorageBackendType
import com.nulldnx.explorer.model.StorageItem
import kotlinx.coroutines.*
import java.io.File
import java.io.InputStream

object ThumbnailLoader {

    // In-memory cache: 1/8 of available heap (typically ~16MB to 32MB)
    private val maxMemory = (Runtime.getRuntime().maxMemory() / 1024).toInt()
    private val cacheSize = maxMemory / 8

    private val memoryCache = object : LruCache<String, Bitmap>(cacheSize) {
        override fun sizeOf(key: String, bitmap: Bitmap): Int {
            return bitmap.byteCount / 1024
        }
    }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private const val THUMBNAIL_SIZE = 128

    fun isThumbnailSupported(item: StorageItem): Boolean {
        if (item.isDirectory) return false
        val ext = item.extension.lowercase()
        return isImage(ext) || isVideo(ext) || isPdf(ext) || (isApk(ext) && item.backendType == StorageBackendType.LOCAL)
    }

    fun isImage(ext: String): Boolean = ext in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")
    fun isVideo(ext: String): Boolean = ext in setOf("mp4", "mkv", "avi", "mov", "webm", "flv", "3gp", "wmv", "m4v")
    fun isPdf(ext: String): Boolean = ext == "pdf"
    fun isApk(ext: String): Boolean = ext == "apk"

    private fun cacheKey(item: StorageItem): String = "${item.backendType}_${item.path}_${item.lastModified}"

    fun getCachedThumbnail(item: StorageItem): Bitmap? {
        return memoryCache.get(cacheKey(item))
    }

    fun loadThumbnailAsync(
        context: Context,
        item: StorageItem,
        backend: StorageBackend? = null,
        onLoaded: (Bitmap?) -> Unit
    ): Job {
        val key = cacheKey(item)
        val cached = memoryCache.get(key)
        if (cached != null) {
            onLoaded(cached)
            return Job().apply { complete() }
        }

        return scope.launch {
            val ext = item.extension.lowercase()
            val bitmap = try {
                when (item.backendType) {
                    StorageBackendType.LOCAL -> {
                        val file = File(item.path)
                        if (file.exists() && file.canRead()) {
                            when {
                                isImage(ext) -> loadImageThumbnail(file, THUMBNAIL_SIZE)
                                isVideo(ext) -> loadVideoThumbnail(file, THUMBNAIL_SIZE)
                                isPdf(ext) -> loadPdfThumbnail(file, THUMBNAIL_SIZE)
                                isApk(ext) -> loadApkIcon(context, file, THUMBNAIL_SIZE)
                                else -> null
                            }
                        } else null
                    }
                    StorageBackendType.DRIVE -> {
                        if (backend is DriveStorageBackend && item.extra.isNotBlank()) {
                            loadDriveThumbnail(backend, item, THUMBNAIL_SIZE)
                        } else if (backend != null && isImage(ext)) {
                            loadRemoteImageThumbnail(backend, item, THUMBNAIL_SIZE)
                        } else null
                    }
                    StorageBackendType.SMB, StorageBackendType.FTP -> {
                        if (backend != null) {
                            when {
                                isImage(ext) -> loadRemoteImageThumbnail(backend, item, THUMBNAIL_SIZE)
                                isPdf(ext) -> loadRemotePdfThumbnail(context, backend, item, THUMBNAIL_SIZE)
                                isVideo(ext) -> loadRemoteVideoThumbnail(context, backend, item, THUMBNAIL_SIZE)
                                else -> null
                            }
                        } else null
                    }
                }
            } catch (e: Exception) {
                null
            }

            if (bitmap != null) {
                memoryCache.put(key, bitmap)
            }

            withContext(Dispatchers.Main) {
                onLoaded(bitmap)
            }
        }
    }

    private suspend fun loadDriveThumbnail(backend: DriveStorageBackend, item: StorageItem, targetSize: Int): Bitmap? {
        return try {
            val inStream = backend.openThumbnailStream(item.extra) ?: return null
            val raw = inStream.use { BitmapFactory.decodeStream(it) } ?: return null
            extractSquareThumbnail(raw, targetSize)
        } catch (e: Exception) {
            null
        }
    }

    private suspend fun loadRemoteImageThumbnail(backend: StorageBackend, item: StorageItem, targetSize: Int): Bitmap? {
        return try {
            val inStream = backend.openInputStream(item.path) ?: return null
            val bytes = inStream.use { stream ->
                val buffer = java.io.ByteArrayOutputStream()
                val temp = ByteArray(8192)
                var total = 0
                val maxBytes = 8 * 1024 * 1024
                var read = stream.read(temp)
                while (read != -1 && total < maxBytes) {
                    buffer.write(temp, 0, read)
                    total += read
                    read = stream.read(temp)
                }
                buffer.toByteArray()
            }
            if (bytes.isEmpty()) return null

            val boundsOptions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOptions)
            if (boundsOptions.outWidth <= 0 || boundsOptions.outHeight <= 0) return null

            var sampleSize = 1
            while (boundsOptions.outWidth / sampleSize > targetSize * 2 || boundsOptions.outHeight / sampleSize > targetSize * 2) {
                sampleSize *= 2
            }

            val decodeOptions = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val source = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOptions) ?: return null
            extractSquareThumbnail(source, targetSize)
        } catch (e: Exception) {
            null
        }
    }

    private suspend fun loadRemotePdfThumbnail(context: Context, backend: StorageBackend, item: StorageItem, targetSize: Int): Bitmap? {
        val tempFile = File(context.cacheDir, "tmp_pdf_${item.path.hashCode().toUInt()}.pdf")
        return try {
            val inStream = backend.openInputStream(item.path) ?: return null
            tempFile.outputStream().use { outStream ->
                inStream.use { it.copyTo(outStream) }
            }
            loadPdfThumbnail(tempFile, targetSize)
        } catch (e: Exception) {
            null
        } finally {
            try { tempFile.delete() } catch (ignored: Exception) {}
        }
    }

    private suspend fun loadRemoteVideoThumbnail(context: Context, backend: StorageBackend, item: StorageItem, targetSize: Int): Bitmap? {
        val tempFile = File(context.cacheDir, "tmp_vid_${item.path.hashCode().toUInt()}.mp4")
        return try {
            val inStream = backend.openInputStream(item.path) ?: return null
            tempFile.outputStream().use { outStream ->
                inStream.use { input ->
                    val buffer = ByteArray(8192)
                    var total = 0
                    val maxBytes = 3 * 1024 * 1024
                    var read = input.read(buffer)
                    while (read != -1 && total < maxBytes) {
                        outStream.write(buffer, 0, read)
                        total += read
                        read = input.read(buffer)
                    }
                }
            }
            loadVideoThumbnail(tempFile, targetSize)
        } catch (e: Exception) {
            null
        } finally {
            try { tempFile.delete() } catch (ignored: Exception) {}
        }
    }

    private fun loadImageThumbnail(file: File, targetSize: Int): Bitmap? {
        val boundsOptions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, boundsOptions)
        if (boundsOptions.outWidth <= 0 || boundsOptions.outHeight <= 0) return null

        var sampleSize = 1
        while (boundsOptions.outWidth / sampleSize > targetSize * 2 || boundsOptions.outHeight / sampleSize > targetSize * 2) {
            sampleSize *= 2
        }

        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val source = BitmapFactory.decodeFile(file.absolutePath, decodeOptions) ?: return null
        return extractSquareThumbnail(source, targetSize)
    }

    private fun loadVideoThumbnail(file: File, targetSize: Int): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val frame = retriever.getFrameAtTime(1000000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.frameAtTime
                ?: return null
            extractSquareThumbnail(frame, targetSize)
        } catch (e: Exception) {
            null
        } finally {
            try { retriever.release() } catch (ignored: Exception) {}
        }
    }

    private fun loadPdfThumbnail(file: File, targetSize: Int): Bitmap? {
        var pfd: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null
        var page: PdfRenderer.Page? = null
        return try {
            pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = PdfRenderer(pfd)
            if (renderer.pageCount <= 0) return null
            page = renderer.openPage(0)

            val pageWidth = page.width
            val pageHeight = page.height
            val scale = (targetSize * 2).toFloat() / maxOf(pageWidth, pageHeight)
            val renderWidth = maxOf(1, (pageWidth * scale).toInt())
            val renderHeight = maxOf(1, (pageHeight * scale).toInt())

            // Android PdfRenderer strictly requires ARGB_8888
            val bitmap = Bitmap.createBitmap(renderWidth, renderHeight, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(android.graphics.Color.WHITE)
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            extractSquareThumbnail(bitmap, targetSize)
        } catch (e: Exception) {
            null
        } finally {
            try { page?.close() } catch (ignored: Exception) {}
            try { renderer?.close() } catch (ignored: Exception) {}
            try { pfd?.close() } catch (ignored: Exception) {}
        }
    }

    private fun loadApkIcon(context: Context, file: File, targetSize: Int): Bitmap? {
        return try {
            val pm = context.packageManager
            val info = pm.getPackageArchiveInfo(file.absolutePath, 0) ?: return null
            info.applicationInfo.sourceDir = file.absolutePath
            info.applicationInfo.publicSourceDir = file.absolutePath
            val icon = info.applicationInfo.loadIcon(pm) ?: return null
            drawableToBitmap(icon, targetSize)
        } catch (e: Exception) {
            null
        }
    }

    private fun drawableToBitmap(drawable: Drawable, targetSize: Int): Bitmap {
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            return extractSquareThumbnail(drawable.bitmap, targetSize)
        }
        val bitmap = Bitmap.createBitmap(targetSize, targetSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bitmap
    }

    private fun extractSquareThumbnail(source: Bitmap, targetSize: Int): Bitmap {
        val width = source.width
        val height = source.height
        val minDim = minOf(width, height)
        val x = (width - minDim) / 2
        val y = (height - minDim) / 2

        val square = if (width == height && width == targetSize) {
            return source
        } else if (width == height) {
            source
        } else {
            Bitmap.createBitmap(source, x, y, minDim, minDim)
        }

        val scaled = Bitmap.createScaledBitmap(square, targetSize, targetSize, true)
        if (square !== source && square !== scaled) {
            square.recycle()
        }
        if (source !== scaled && source !== square) {
            source.recycle()
        }
        return scaled
    }

    fun clearCache() {
        memoryCache.evictAll()
    }
}
