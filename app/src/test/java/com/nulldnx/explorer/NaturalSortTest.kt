package com.nulldnx.explorer

import com.nulldnx.explorer.model.StorageItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NaturalSortTest {

    private val folderB = StorageItem("BetaFolder", "/BetaFolder", 0, 1000, isDirectory = true)
    private val folderA = StorageItem("AlphaFolder", "/AlphaFolder", 0, 2000, isDirectory = true)
    private val fileZ = StorageItem("zebra.txt", "/zebra.txt", 500, 3000, isDirectory = false)
    private val fileA = StorageItem("apple.apk", "/apple.apk", 1500, 1500, isDirectory = false)

    private val testList = listOf(fileZ, folderB, fileA, folderA)

    private fun sortItems(items: List<StorageItem>): List<StorageItem> {
        val folders = items.filter { it.isDirectory }.sortedBy { it.name.lowercase() }
        val files = items.filter { !it.isDirectory }.sortedBy { it.name.lowercase() }
        return folders + files
    }

    @Test
    fun testNaturalSort_FoldersFirstThenFilesAlphabetical() {
        val sorted = sortItems(testList)
        assertTrue(sorted[0].isDirectory)
        assertTrue(sorted[1].isDirectory)
        assertEquals("AlphaFolder", sorted[0].name)
        assertEquals("BetaFolder", sorted[1].name)
        assertEquals("apple.apk", sorted[2].name)
        assertEquals("zebra.txt", sorted[3].name)
    }

    @Test
    fun testApkExtensionDetection() {
        assertEquals("apk", fileA.extension)
        assertTrue(fileA.name.endsWith(".apk", ignoreCase = true))
    }
}
