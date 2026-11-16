package com.nulldnx.explorer.archive

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

object ArchiveManager {

    private const val BUFFER_SIZE = 64 * 1024

    suspend fun extractZip(
        zipFile: File,
        targetDir: File,
        onProgress: ((currentFile: String, extractedBytes: Long) -> Unit)? = null
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            if (!targetDir.exists()) targetDir.mkdirs()
            val canonicalTarget = targetDir.canonicalPath

            ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
                val buffer = ByteArray(BUFFER_SIZE)
                var totalBytes = 0L
                var entry = zis.nextEntry
                while (entry != null) {
                    val destFile = File(targetDir, entry.name)
                    // Security: Zip Slip prevention
                    if (!destFile.canonicalPath.startsWith(canonicalTarget)) {
                        entry = zis.nextEntry
                        continue
                    }

                    if (entry.isDirectory) {
                        destFile.mkdirs()
                    } else {
                        destFile.parentFile?.mkdirs()
                        FileOutputStream(destFile).use { fos ->
                            var len: Int
                            while (zis.read(buffer).also { len = it } > 0) {
                                fos.write(buffer, 0, len)
                                totalBytes += len
                                onProgress?.invoke(entry?.name ?: "", totalBytes)
                            }
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
            true
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    suspend fun createZip(
        sources: List<File>,
        targetZip: File,
        onProgress: ((currentFile: String, totalBytesWritten: Long) -> Unit)? = null
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            targetZip.parentFile?.mkdirs()
            ZipOutputStream(BufferedOutputStream(FileOutputStream(targetZip))).use { zos ->
                val buffer = ByteArray(BUFFER_SIZE)
                var bytesWritten = 0L

                fun addEntry(file: File, basePath: String) {
                    val entryName = if (basePath.isEmpty()) file.name else "$basePath/${file.name}"
                    if (file.isDirectory) {
                        val dirEntry = ZipEntry("$entryName/")
                        zos.putNextEntry(dirEntry)
                        zos.closeEntry()
                        file.listFiles()?.forEach { child ->
                            addEntry(child, entryName)
                        }
                    } else {
                        val fileEntry = ZipEntry(entryName)
                        fileEntry.time = file.lastModified()
                        fileEntry.size = file.length()
                        zos.putNextEntry(fileEntry)
                        FileInputStream(file).use { fis ->
                            var len: Int
                            while (fis.read(buffer).also { len = it } > 0) {
                                zos.write(buffer, 0, len)
                                bytesWritten += len
                                onProgress?.invoke(file.name, bytesWritten)
                            }
                        }
                        zos.closeEntry()
                    }
                }

                for (source in sources) {
                    if (source.exists()) {
                        addEntry(source, "")
                    }
                }
            }
            true
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    suspend fun extractTar(
        tarFile: File,
        targetDir: File,
        isGzip: Boolean,
        onProgress: ((currentFile: String, extractedBytes: Long) -> Unit)? = null
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            if (!targetDir.exists()) targetDir.mkdirs()
            val canonicalTarget = targetDir.canonicalPath

            val rawStream: InputStream = FileInputStream(tarFile)
            val inStream: InputStream = if (isGzip) GZIPInputStream(rawStream) else BufferedInputStream(rawStream)

            inStream.use { stream ->
                val header = ByteArray(512)
                val buffer = ByteArray(BUFFER_SIZE)
                var totalBytes = 0L

                while (true) {
                    val read = readFully(stream, header)
                    if (read < 512 || isAllZeros(header)) break

                    val name = parseTarString(header, 0, 100)
                    val prefix = parseTarString(header, 345, 155)
                    val fullName = if (prefix.isNotEmpty()) "$prefix/$name" else name
                    if (fullName.isEmpty()) break

                    val sizeOctal = parseTarString(header, 124, 12).trim()
                    val size = try { sizeOctal.toLong(8) } catch (e: Exception) { 0L }
                    val typeFlag = header[156] // '5' directory, '0' or 0 file

                    val destFile = File(targetDir, fullName)
                    if (!destFile.canonicalPath.startsWith(canonicalTarget)) {
                        skipBytes(stream, size)
                        continue
                    }

                    if (typeFlag == '5'.code.toByte() || fullName.endsWith("/")) {
                        destFile.mkdirs()
                    } else {
                        destFile.parentFile?.mkdirs()
                        FileOutputStream(destFile).use { fos ->
                            var remaining = size
                            while (remaining > 0) {
                                val toRead = Math.min(buffer.size.toLong(), remaining).toInt()
                                val bytesRead = stream.read(buffer, 0, toRead)
                                if (bytesRead < 0) break
                                fos.write(buffer, 0, bytesRead)
                                remaining -= bytesRead
                                totalBytes += bytesRead
                                onProgress?.invoke(destFile.name, totalBytes)
                            }
                        }
                    }

                    // Padding to 512 bytes
                    val padding = ((512 - (size % 512)) % 512).toInt()
                    if (padding > 0) {
                        skipBytes(stream, padding.toLong())
                    }
                }
            }
            true
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    suspend fun createTar(
        sources: List<File>,
        targetTar: File,
        isGzip: Boolean,
        onProgress: ((currentFile: String, totalBytesWritten: Long) -> Unit)? = null
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            targetTar.parentFile?.mkdirs()
            val rawOut: OutputStream = FileOutputStream(targetTar)
            val outStream: OutputStream = if (isGzip) GZIPOutputStream(rawOut) else BufferedOutputStream(rawOut)

            outStream.use { stream ->
                val buffer = ByteArray(BUFFER_SIZE)
                var bytesWritten = 0L

                fun writeTarFile(file: File, relativePath: String) {
                    val path = if (relativePath.isEmpty()) file.name else "$relativePath/${file.name}"
                    val isDir = file.isDirectory
                    val header = ByteArray(512)

                    // Write name
                    val nameBytes = (if (isDir) "$path/" else path).toByteArray(Charsets.US_ASCII)
                    System.arraycopy(nameBytes, 0, header, 0, Math.min(nameBytes.size, 100))

                    // Mode 0000644 or 0000755
                    val mode = if (isDir) "0000755" else "0000644"
                    writeOctal(header, 100, 8, mode.toLong(8))

                    // Uid, Gid
                    writeOctal(header, 108, 8, 0L)
                    writeOctal(header, 116, 8, 0L)

                    // Size
                    val fileSize = if (isDir) 0L else file.length()
                    writeOctal(header, 124, 12, fileSize)

                    // Mtime
                    writeOctal(header, 136, 12, file.lastModified() / 1000)

                    // Type
                    header[156] = if (isDir) '5'.code.toByte() else '0'.code.toByte()

                    // Magic: "ustar  \0"
                    val magic = "ustar  ".toByteArray(Charsets.US_ASCII)
                    System.arraycopy(magic, 0, header, 257, magic.size)

                    // Checksum calculation (with checksum field as spaces)
                    for (i in 148 until 156) header[i] = ' '.code.toByte()
                    var sum = 0L
                    for (b in header) sum += (b.toInt() and 0xFF)
                    val sumOctal = String.format("%06o", sum)
                    val sumBytes = sumOctal.toByteArray(Charsets.US_ASCII)
                    System.arraycopy(sumBytes, 0, header, 148, sumBytes.size)
                    header[154] = 0
                    header[155] = ' '.code.toByte()

                    stream.write(header)

                    if (!isDir) {
                        FileInputStream(file).use { fis ->
                            var len: Int
                            while (fis.read(buffer).also { len = it } > 0) {
                                stream.write(buffer, 0, len)
                                bytesWritten += len
                                onProgress?.invoke(file.name, bytesWritten)
                            }
                        }
                        // Padding to 512
                        val padding = ((512 - (fileSize % 512)) % 512).toInt()
                        if (padding > 0) {
                            stream.write(ByteArray(padding))
                        }
                    } else {
                        file.listFiles()?.forEach { child ->
                            writeTarFile(child, path)
                        }
                    }
                }

                for (source in sources) {
                    if (source.exists()) {
                        writeTarFile(source, "")
                    }
                }

                // Two 512 zero blocks at end of tar
                stream.write(ByteArray(1024))
            }
            true
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    private fun readFully(stream: InputStream, b: ByteArray): Int {
        var offset = 0
        while (offset < b.size) {
            val r = stream.read(b, offset, b.size - offset)
            if (r < 0) break
            offset += r
        }
        return offset
    }

    private fun skipBytes(stream: InputStream, count: Long) {
        var remaining = count
        val dummy = ByteArray(BUFFER_SIZE)
        while (remaining > 0) {
            val toRead = Math.min(dummy.size.toLong(), remaining).toInt()
            val r = stream.read(dummy, 0, toRead)
            if (r < 0) break
            remaining -= r
        }
    }

    private fun isAllZeros(b: ByteArray): Boolean {
        for (x in b) {
            if (x.toInt() != 0) return false
        }
        return true
    }

    private fun parseTarString(b: ByteArray, offset: Int, length: Int): String {
        var len = 0
        while (len < length && b[offset + len].toInt() != 0) {
            len++
        }
        return String(b, offset, len, Charsets.UTF_8).trim()
    }

    private fun writeOctal(b: ByteArray, offset: Int, length: Int, value: Long) {
        val s = String.format("%0${length - 1}o", value)
        val bytes = s.toByteArray(Charsets.US_ASCII)
        System.arraycopy(bytes, 0, b, offset, Math.min(bytes.size, length - 1))
        b[offset + length - 1] = 0
    }
}
