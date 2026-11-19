package com.nulldnx.explorer

import com.nulldnx.explorer.backend.StorageBackend
import com.nulldnx.explorer.model.StorageBackendType
import com.nulldnx.explorer.model.StorageItem
import com.nulldnx.explorer.util.IncomingShareHelper
import com.nulldnx.explorer.util.IncomingSharedItem
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream
import java.io.OutputStream

class IncomingShareHelperTest {

    @Test
    fun testSanitizeFileName() {
        val dirty = "comprobante:pago/movil*2026?_final.jpg"
        val clean = IncomingShareHelper.sanitizeFileName(dirty)
        assertEquals("comprobante_pago_movil_2026__final.jpg", clean)
    }

    @Test
    fun testSanitizeFileNameWithSpaces() {
        val name = "  my receipt (1).pdf  "
        val clean = IncomingShareHelper.sanitizeFileName(name)
        assertEquals("my receipt (1).pdf", clean)
    }

    @Test
    fun testResolveUniqueTargetPath_WhenDoesNotExist() = runBlocking {
        val mockBackend = object : StorageBackend {
            override val type = StorageBackendType.LOCAL
            override val rootPath = "/storage/emulated/0"
            override val rootDisplayName = "Internal"
            override suspend fun listFiles(path: String, showHidden: Boolean) = emptyList<StorageItem>()
            override suspend fun createFolder(parentPath: String, folderName: String) = true
            override suspend fun delete(item: StorageItem) = true
            override suspend fun rename(item: StorageItem, newName: String) = true
            override suspend fun openInputStream(path: String): InputStream? = null
            override suspend fun openOutputStream(path: String, size: Long): OutputStream? = null
            override suspend fun exists(path: String): Boolean = false
        }

        val target = IncomingShareHelper.resolveUniqueTargetPath(mockBackend, "/storage/emulated/0/Download", "pago.pdf")
        assertEquals("/storage/emulated/0/Download/pago.pdf", target)
    }

    @Test
    fun testResolveUniqueTargetPath_WhenCollisionOccurs() = runBlocking {
        val existingPaths = setOf(
            "/storage/emulated/0/Download/pago.pdf",
            "/storage/emulated/0/Download/pago (1).pdf"
        )

        val mockBackend = object : StorageBackend {
            override val type = StorageBackendType.LOCAL
            override val rootPath = "/storage/emulated/0"
            override val rootDisplayName = "Internal"
            override suspend fun listFiles(path: String, showHidden: Boolean) = emptyList<StorageItem>()
            override suspend fun createFolder(parentPath: String, folderName: String) = true
            override suspend fun delete(item: StorageItem) = true
            override suspend fun rename(item: StorageItem, newName: String) = true
            override suspend fun openInputStream(path: String): InputStream? = null
            override suspend fun openOutputStream(path: String, size: Long): OutputStream? = null
            override suspend fun exists(path: String): Boolean = path in existingPaths
        }

        val target = IncomingShareHelper.resolveUniqueTargetPath(mockBackend, "/storage/emulated/0/Download", "pago.pdf")
        assertEquals("/storage/emulated/0/Download/pago (2).pdf", target)
    }

    @Test
    fun testIncomingSharedItem_WithRawBytes() {
        val bytes = "Pago exitoso Bs. 500".toByteArray(Charsets.UTF_8)
        val item = IncomingSharedItem("recibo.txt", bytes.size.toLong(), rawBytes = bytes)
        assertEquals("recibo.txt", item.name)
        assertEquals(bytes.size.toLong(), item.size)
        assertNotNull(item.rawBytes)
        assertEquals(bytes.size, item.rawBytes!!.size)
    }
}
