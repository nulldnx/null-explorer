package com.nulldnx.explorer.backend.smb

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket

object SmbScanner {

    data class DiscoveredHost(val ip: String, val hostname: String)

    // NetBIOS Node Status Request packet (RFC 1002 NBSTAT query for wildcard "*")
    private val NETBIOS_REQUEST = byteArrayOf(
        0x80.toByte(), 0x01.toByte(), // Transaction ID: 0x8001
        0x00, 0x00,                   // Flags: Query
        0x00, 0x01,                   // Questions: 1
        0x00, 0x00,                   // Answer RRs: 0
        0x00, 0x00,                   // Authority RRs: 0
        0x00, 0x00,                   // Additional RRs: 0
        0x20,                         // Name length: 32 bytes (NetBIOS encoded name)
        // Encoded "*" wildcard name
        0x43, 0x4b, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41,
        0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41,
        0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41,
        0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41,
        0x00,                         // Name terminator
        0x00, 0x21,                   // Type: NBSTAT (0x0021)
        0x00, 0x01                    // Class: IN (0x0001)
    )

    suspend fun scanLocalNetwork(
        timeoutMs: Int = 300,
        onHostFound: ((DiscoveredHost) -> Unit)? = null
    ): List<DiscoveredHost> = withContext(Dispatchers.IO) {
        val localIp = getLocalIpv4Address() ?: return@withContext emptyList()
        val subnet = localIp.substringBeforeLast('.') + "."

        val results = mutableListOf<DiscoveredHost>()
        val jobs = (1..254).map { hostNum ->
            async {
                val ip = "$subnet$hostNum"
                if (isPortOpen(ip, 445, timeoutMs) || isPortOpen(ip, 139, timeoutMs)) {
                    val hostname = queryNetBiosName(ip, timeoutMs = 400)
                        ?: try {
                            val inet = InetAddress.getByName(ip)
                            val name = inet.canonicalHostName.ifBlank { inet.hostName }
                            if (name.isNotBlank() && name != ip) name else ip
                        } catch (e: Exception) {
                            ip
                        }
                    val host = DiscoveredHost(ip, hostname)
                    synchronized(results) {
                        results.add(host)
                    }
                    onHostFound?.invoke(host)
                }
            }
        }
        jobs.awaitAll()
        results.sortedWith(compareBy({ it.hostname == it.ip }, { it.hostname }))
    }

    fun queryNetBiosName(ip: String, timeoutMs: Int = 400): String? {
        return try {
            DatagramSocket().use { socket ->
                socket.soTimeout = timeoutMs
                val address = InetAddress.getByName(ip)
                val packet = DatagramPacket(NETBIOS_REQUEST, NETBIOS_REQUEST.size, address, 137)
                socket.send(packet)

                val buffer = ByteArray(1024)
                val responsePacket = DatagramPacket(buffer, buffer.size)
                socket.receive(responsePacket)

                val length = responsePacket.length
                if (length < 57) return null

                val numNames = buffer[56].toInt() and 0xFF
                var offset = 57
                for (i in 0 until numNames) {
                    if (offset + 18 > length) break
                    val type = buffer[offset + 15].toInt() and 0xFF
                    val flags = ((buffer[offset + 16].toInt() and 0xFF) shl 8) or (buffer[offset + 17].toInt() and 0xFF)
                    val isGroup = (flags and 0x8000) != 0

                    // 0x00 is Workstation / Computer Name, 0x20 is File Server Service
                    if (!isGroup && (type == 0x00 || type == 0x20)) {
                        val name = String(buffer, offset, 15, Charsets.ISO_8859_1).trim()
                        if (name.isNotEmpty() && !name.startsWith("\u0001") && !name.startsWith("__")) {
                            return name
                        }
                    }
                    offset += 18
                }
                null
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun isPortOpen(ip: String, port: Int, timeoutMs: Int): Boolean {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(ip, port), timeoutMs)
                true
            }
        } catch (e: Exception) {
            false
        }
    }

    private fun getLocalIpv4Address(): String? {
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (iface.isLoopback || !iface.isUp) continue
                val addresses = iface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val addr = addresses.nextElement()
                    if (!addr.isLoopbackAddress && addr is java.net.Inet4Address) {
                        return addr.hostAddress
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return null
    }
}
