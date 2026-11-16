package com.nulldnx.explorer

import com.nulldnx.explorer.model.StorageItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StorageItemTest {

    @Test
    fun testExtensionAndHidden() {
        val hiddenFolder = StorageItem(".data", "/storage/.data", 0, 0, isDirectory = true)
        assertTrue(hiddenFolder.isHidden)
        assertEquals("", hiddenFolder.extension)

        val hiddenFile = StorageItem(".nomedia", "/storage/.nomedia", 10, 0, isDirectory = false)
        assertTrue(hiddenFile.isHidden)
        assertEquals("nomedia", hiddenFile.extension)

        val normalFile = StorageItem("document.PDF", "/storage/document.PDF", 1024, 0, isDirectory = false)
        assertFalse(normalFile.isHidden)
        assertEquals("pdf", normalFile.extension)
    }

    @Test
    fun testFormattedSize() {
        val bItem = StorageItem("a.bin", "/a.bin", 512, 0, false)
        assertEquals("512 B", bItem.formattedSize())

        val kbItem = StorageItem("b.bin", "/b.bin", 1536, 0, false)
        assertEquals("1.5 KB", kbItem.formattedSize())

        val mbItem = StorageItem("c.bin", "/c.bin", 5 * 1024 * 1024, 0, false)
        assertEquals("5.0 MB", mbItem.formattedSize())
    }
}
