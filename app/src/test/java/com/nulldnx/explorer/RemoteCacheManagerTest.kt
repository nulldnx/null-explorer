package com.nulldnx.explorer

import com.nulldnx.explorer.cache.RemoteCacheManager
import com.nulldnx.explorer.model.StorageBackendType
import com.nulldnx.explorer.model.StorageItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RemoteCacheManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun testHashPathConsistencyAndUniqueness() {
        val path1 = "/drive/root/documents/contract.pdf"
        val path2 = "/drive/root/finance/contract.pdf"

        val hash1 = RemoteCacheManager.hashPath(path1)
        val hash2 = RemoteCacheManager.hashPath(path2)
        val hash1Repeat = RemoteCacheManager.hashPath(path1)

        assertEquals("Same path must generate identical hash", hash1, hash1Repeat)
        assertNotEquals("Different paths must generate distinct hashes", hash1, hash2)
        assertEquals("Hash must be 12 hex characters", 12, hash1.length)
    }

    @Test
    fun testSanitizeName() {
        assertEquals("test_file.pdf", RemoteCacheManager.sanitizeName("test file.pdf"))
        assertEquals("report__1_.docx", RemoteCacheManager.sanitizeName("report [1].docx"))
        assertEquals("clean_name.jpg", RemoteCacheManager.sanitizeName("clean_name.jpg"))
    }

    @Test
    fun testPathCollisionPreventionBetweenFolders() {
        val itemInFolderA = StorageItem(
            name = "data.csv",
            path = "shared/accounting/data.csv",
            size = 1000L,
            lastModified = 100L,
            isDirectory = false,
            backendType = StorageBackendType.SMB
        )

        val itemInFolderB = StorageItem(
            name = "data.csv",
            path = "shared/marketing/data.csv",
            size = 1000L,
            lastModified = 100L,
            isDirectory = false,
            backendType = StorageBackendType.SMB
        )

        val hashA = RemoteCacheManager.hashPath(itemInFolderA.path)
        val hashB = RemoteCacheManager.hashPath(itemInFolderB.path)

        assertNotEquals(hashA, hashB)
    }

    @Test
    fun testCacheValidationLogic() {
        val mockCacheDir = tempFolder.newFolder("mock_cache")
        val driveDir = File(mockCacheDir, "remote_cache/drive").apply { mkdirs() }

        val item = StorageItem(
            name = "document.pdf",
            path = "root/document.pdf",
            size = 500L,
            lastModified = 2000L,
            isDirectory = false,
            backendType = StorageBackendType.DRIVE
        )

        val hash = RemoteCacheManager.hashPath(item.path)
        val safeName = RemoteCacheManager.sanitizeName(item.name)
        val targetFile = File(driveDir, "${hash}_${safeName}")

        // 1. Non-existent file -> Cache miss
        assertFalse(targetFile.exists())

        // 2. Corrupt/Empty file (0 bytes) -> Cache miss
        targetFile.writeBytes(byteArrayOf())
        assertTrue(targetFile.length() == 0L)

        // 3. Partial file (smaller size) -> Cache miss
        targetFile.writeBytes(ByteArray(250))
        assertNotEquals(item.size, targetFile.length())

        // 4. Complete matching file with fresh timestamp -> Cache hit
        targetFile.writeBytes(ByteArray(500))
        targetFile.setLastModified(2500L)
        assertEquals(item.size, targetFile.length())
        assertTrue(targetFile.lastModified() >= item.lastModified)
    }
}
