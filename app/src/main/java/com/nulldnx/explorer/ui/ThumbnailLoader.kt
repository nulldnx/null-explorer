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
import com.nulldnx.explorer.model.StorageItem
import kotlinx.coroutines.*
import java.io.File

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
        return isImage(ext) || isVideo(ext) || isPdf(ext) || isApk(ext)
    }

    fun isImage(ext: String): Boolean = ext in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")
    fun isVideo(ext: String): Boolean = ext in setOf("mp4", "mkv", "avi", "mov", "webm", "flv", "3gp", "wmv", "m4v")
    fun isPdf(ext: String): Boolean = ext == "pdf"
    fun isApk(ext: String): Boolean = ext == "apk"

    private fun cacheKey(item: StorageItem): String = "${item.path}_${item.lastModified}"

    fun getCachedThumbnail(item: StorageItem): Bitmap? {
        return memoryCache.get(cacheKey(item))
    }

    fun loadThumbnailAsync(
        context: Context,
        item: StorageItem,
        onLoaded: (Bitmap?) -> Unit
    ): Job {
        val key = cacheKey(item)
        val cached = memoryCache.get(key)
        if (cached != null) {
            onLoaded(cached)
            return Job().apply { complete() }
        }

        return scope.launch {
            val file = File(item.path)
            if (!file.exists() || !file.canRead()) {
                withContext(Dispatchers.Main) { onLoaded(null) }
                return@launch
            }

            val ext = item.extension.lowercase()
            val bitmap = try {
                when {
                    isImage(ext) -> loadImageThumbnail(file, THUMBNAIL_SIZE)
                    isVideo(ext) -> loadVideoThumbnail(file, THUMBNAIL_SIZE)
                    isPdf(ext) -> loadPdfThumbnail(file, THUMBNAIL_SIZE)
                    isApk(ext) -> loadApkIcon(context, file, THUMBNAIL_SIZE)
                    else -> null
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
            // Extract frame at 1s or first available keyframe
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
            val bitmap = Bitmap.createBitmap(targetSize, targetSize, Bitmap.Config.RGB_565)
            val canvas = Canvas(bitmap)
            canvas.drawColor(android.graphics.Color.WHITE)
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            bitmap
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
