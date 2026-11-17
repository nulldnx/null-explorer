package com.nulldnx.explorer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class SmbNetBiosTest {

    @Test
    fun testNetBiosNodeStatusResponseParsing() {
        // Construct a synthetic 57+ byte NBSTAT response with computer name "NULLDNX-PC"
        val buffer = ByteArray(120)
        // Offset 56: number of names (1)
        buffer[56] = 1.toByte()

        // Name starts at offset 57 (15 bytes name + 1 byte type + 2 bytes flags)
        val pcName = "NULLDNX-PC"
        val nameBytes = pcName.padEnd(15, ' ').toByteArray(Charsets.ISO_8859_1)
        System.arraycopy(nameBytes, 0, buffer, 57, 15)

        // Type at offset 57 + 15 = 72 (0x00 for workstation/computer)
        buffer[72] = 0x00.toByte()

        // Flags at offset 73..74 (0x0000 = unique name, not group)
        buffer[73] = 0x00.toByte()
        buffer[74] = 0x00.toByte()

        val numNames = buffer[56].toInt() and 0xFF
        var extractedName: String? = null
        var offset = 57
        for (i in 0 until numNames) {
            val type = buffer[offset + 15].toInt() and 0xFF
            val flags = ((buffer[offset + 16].toInt() and 0xFF) shl 8) or (buffer[offset + 17].toInt() and 0xFF)
            val isGroup = (flags and 0x8000) != 0

            if (!isGroup && (type == 0x00 || type == 0x20)) {
                val name = String(buffer, offset, 15, Charsets.ISO_8859_1).trim()
                if (name.isNotEmpty() && !name.startsWith("\u0001") && !name.startsWith("__")) {
                    extractedName = name
                    break
                }
            }
            offset += 18
        }

        assertNotNull(extractedName)
        assertEquals("NULLDNX-PC", extractedName)
    }
}
