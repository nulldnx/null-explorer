package com.nulldnx.explorer

import org.junit.Assert.assertEquals
import org.junit.Test

class DriveTransferTest {

    @Test
    fun testDriveTargetPathSplitting() {
        // Case 1: Root upload "root/myfile.pdf"
        val path1 = "root/myfile.pdf"
        val clean1 = path1.trim().removePrefix("/")
        val parent1 = clean1.substringBeforeLast('/')
        val file1 = clean1.substringAfterLast('/')
        assertEquals("root", parent1)
        assertEquals("myfile.pdf", file1)

        // Case 2: Subfolder upload "1AbC_xyz123/image.png"
        val path2 = "1AbC_xyz123/image.png"
        val clean2 = path2.trim().removePrefix("/")
        val parent2 = clean2.substringBeforeLast('/')
        val file2 = clean2.substringAfterLast('/')
        assertEquals("1AbC_xyz123", parent2)
        assertEquals("image.png", file2)

        // Case 3: Leading slash "/document.docx"
        val path3 = "/document.docx"
        val clean3 = path3.trim().removePrefix("/")
        val hasSlash = clean3.contains('/')
        val (parent3, file3) = if (hasSlash) {
            clean3.substringBeforeLast('/') to clean3.substringAfterLast('/')
        } else {
            "root" to clean3
        }
        assertEquals("root", parent3)
        assertEquals("document.docx", file3)

        // Case 4: Deep path "root/FolderA/SubFolderB/archive.zip"
        val path4 = "root/FolderA/SubFolderB/archive.zip"
        val clean4 = path4.trim().removePrefix("/")
        val parent4 = clean4.substringBeforeLast('/')
        val file4 = clean4.substringAfterLast('/')
        assertEquals("root/FolderA/SubFolderB", parent4)
        assertEquals("archive.zip", file4)
    }

    @Test
    fun testFilenameExtensionExtraction() {
        val f1 = "report.final.pdf"
        assertEquals("pdf", f1.substringAfterLast('.', ""))

        val f2 = "README"
        assertEquals("", f2.substringAfterLast('.', ""))

        val f3 = ".hidden"
        assertEquals("hidden", f3.substringAfterLast('.', ""))
    }
}
