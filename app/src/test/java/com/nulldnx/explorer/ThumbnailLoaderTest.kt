package com.nulldnx.explorer

import com.nulldnx.explorer.model.StorageBackendType
import com.nulldnx.explorer.model.StorageItem
import com.nulldnx.explorer.ui.ThumbnailLoader
import org.junit.Assert.*
import org.junit.Test

class ThumbnailLoaderTest {

    @Test
    fun testIsThumbnailSupported() {
        val imageItem = StorageItem("photo.jpg", "/sdcard/photo.jpg", 1024, 0, isDirectory = false, backendType = StorageBackendType.LOCAL)
        val videoItem = StorageItem("movie.mp4", "/sdcard/movie.mp4", 1024, 0, isDirectory = false, backendType = StorageBackendType.LOCAL)
        val pdfItem = StorageItem("document.pdf", "/sdcard/document.pdf", 1024, 0, isDirectory = false, backendType = StorageBackendType.LOCAL)
        val apkItem = StorageItem("app.apk", "/sdcard/app.apk", 1024, 0, isDirectory = false, backendType = StorageBackendType.LOCAL)
        val textItem = StorageItem("notes.txt", "/sdcard/notes.txt", 1024, 0, isDirectory = false, backendType = StorageBackendType.LOCAL)
        val excelItem = StorageItem("sheet.xlsx", "/sdcard/sheet.xlsx", 1024, 0, isDirectory = false, backendType = StorageBackendType.LOCAL)
        val folderItem = StorageItem("MyFolder", "/sdcard/MyFolder", 0, 0, isDirectory = true, backendType = StorageBackendType.LOCAL)

        assertTrue("Image should support thumbnail", ThumbnailLoader.isThumbnailSupported(imageItem))
        assertTrue("Video should support thumbnail", ThumbnailLoader.isThumbnailSupported(videoItem))
        assertTrue("PDF should support thumbnail", ThumbnailLoader.isThumbnailSupported(pdfItem))
        assertTrue("APK should support thumbnail", ThumbnailLoader.isThumbnailSupported(apkItem))

        assertFalse("Text should NOT support thumbnail", ThumbnailLoader.isThumbnailSupported(textItem))
        assertFalse("Excel should NOT support thumbnail", ThumbnailLoader.isThumbnailSupported(excelItem))
        assertFalse("Folder should NOT support thumbnail", ThumbnailLoader.isThumbnailSupported(folderItem))
    }

    @Test
    fun testFileTypeClassifications() {
        assertTrue(ThumbnailLoader.isImage("jpg"))
        assertTrue(ThumbnailLoader.isImage("png"))
        assertTrue(ThumbnailLoader.isImage("webp"))
        assertTrue(ThumbnailLoader.isImage("gif"))

        assertTrue(ThumbnailLoader.isVideo("mp4"))
        assertTrue(ThumbnailLoader.isVideo("mkv"))
        assertTrue(ThumbnailLoader.isVideo("avi"))
        assertTrue(ThumbnailLoader.isVideo("webm"))

        assertTrue(ThumbnailLoader.isPdf("pdf"))
        assertTrue(ThumbnailLoader.isApk("apk"))

        assertFalse(ThumbnailLoader.isImage("txt"))
        assertFalse(ThumbnailLoader.isVideo("mp3"))
        assertFalse(ThumbnailLoader.isPdf("docx"))
    }
}
