package com.nulldnx.explorer

import com.nulldnx.explorer.archive.ArchiveManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ArchiveManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun testZipCreateAndExtract() = runBlocking {
        val srcDir = tempFolder.newFolder("srcZip")
        val sampleFile1 = File(srcDir, "hello.txt").apply { writeText("Hello World!") }
        val subDir = File(srcDir, "sub").apply { mkdir() }
        File(subDir, "inner.txt").apply { writeText("Inner Content") }

        val targetZip = File(tempFolder.root, "test.zip")
        val created = ArchiveManager.createZip(listOf(sampleFile1, subDir), targetZip)
        assertTrue(created)
        assertTrue(targetZip.exists() && targetZip.length() > 0)

        val outDir = tempFolder.newFolder("outZip")
        val extracted = ArchiveManager.extractZip(targetZip, outDir)
        assertTrue(extracted)

        val extractedFile1 = File(outDir, "hello.txt")
        assertTrue(extractedFile1.exists())
        assertEquals("Hello World!", extractedFile1.readText())

        val extractedFile2 = File(outDir, "sub/inner.txt")
        assertTrue(extractedFile2.exists())
        assertEquals("Inner Content", extractedFile2.readText())
    }

    @Test
    fun testTarCreateAndExtract() = runBlocking {
        val srcDir = tempFolder.newFolder("srcTar")
        val sampleFile = File(srcDir, "document.txt").apply { writeText("Plain TAR Content") }

        val targetTar = File(tempFolder.root, "test.tar")
        val created = ArchiveManager.createTar(listOf(sampleFile), targetTar, isGzip = false)
        assertTrue(created)
        assertTrue(targetTar.exists() && targetTar.length() > 0)

        val outDir = tempFolder.newFolder("outTar")
        val extracted = ArchiveManager.extractTar(targetTar, outDir, isGzip = false)
        assertTrue(extracted)

        val extractedFile = File(outDir, "document.txt")
        assertTrue(extractedFile.exists())
        assertEquals("Plain TAR Content", extractedFile.readText())
    }

    @Test
    fun testTarGzCreateAndExtract() = runBlocking {
        val srcDir = tempFolder.newFolder("srcTarGz")
        val sampleFile = File(srcDir, "config.json").apply { writeText("{\"key\":\"value\"}") }

        val targetTarGz = File(tempFolder.root, "test.tar.gz")
        val created = ArchiveManager.createTar(listOf(sampleFile), targetTarGz, isGzip = true)
        assertTrue(created)
        assertTrue(targetTarGz.exists() && targetTarGz.length() > 0)

        val outDir = tempFolder.newFolder("outTarGz")
        val extracted = ArchiveManager.extractTar(targetTarGz, outDir, isGzip = true)
        assertTrue(extracted)

        val extractedFile = File(outDir, "config.json")
        assertTrue(extractedFile.exists())
        assertEquals("{\"key\":\"value\"}", extractedFile.readText())
    }
}
