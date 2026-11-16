package com.nulldnx.explorer.backend.smb

import android.content.Context
import android.net.wifi.WifiManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket

object SmbScanner {

    data class DiscoveredHost(val ip: String, val hostname: String)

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
                if (isPortOpen(ip, 445, timeoutMs)) {
                    val hostname = try {
                        val inet = InetAddress.getByName(ip)
                        inet.canonicalHostName.ifBlank { inet.hostName }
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
        results.sortedBy { it.ip }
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
