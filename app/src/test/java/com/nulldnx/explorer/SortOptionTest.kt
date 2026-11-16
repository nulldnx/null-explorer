package com.nulldnx.explorer

import com.nulldnx.explorer.model.SortOption
import com.nulldnx.explorer.model.StorageItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SortOptionTest {

    private val folderB = StorageItem("BetaFolder", "/BetaFolder", 0, 1000, isDirectory = true)
    private val folderA = StorageItem("AlphaFolder", "/AlphaFolder", 0, 2000, isDirectory = true)
    private val fileZ = StorageItem("zebra.txt", "/zebra.txt", 500, 3000, isDirectory = false)
    private val fileA = StorageItem("apple.pdf", "/apple.pdf", 1500, 1500, isDirectory = false)

    private val testList = listOf(fileZ, folderB, fileA, folderA)

    @Test
    fun testNameAscSort_FoldersFirst() {
        val sorted = SortOption.NAME_ASC.sort(testList)
        assertTrue(sorted[0].isDirectory)
        assertTrue(sorted[1].isDirectory)
        assertEquals("AlphaFolder", sorted[0].name)
        assertEquals("BetaFolder", sorted[1].name)
        assertEquals("apple.pdf", sorted[2].name)
        assertEquals("zebra.txt", sorted[3].name)
    }

    @Test
    fun testSizeSort() {
        val sorted = SortOption.SIZE_DESC.sort(testList)
        assertEquals("apple.pdf", sorted[2].name)
        assertEquals(1500L, sorted[2].size)
        assertEquals("zebra.txt", sorted[3].name)
        assertEquals(500L, sorted[3].size)
    }

    @Test
    fun testDateSort() {
        val sorted = SortOption.DATE_DESC.sort(testList)
        assertEquals("AlphaFolder", sorted[0].name) // 2000
        assertEquals("BetaFolder", sorted[1].name)  // 1000
        assertEquals("zebra.txt", sorted[2].name)   // 3000
        assertEquals("apple.pdf", sorted[3].name)   // 1500
    }
}
