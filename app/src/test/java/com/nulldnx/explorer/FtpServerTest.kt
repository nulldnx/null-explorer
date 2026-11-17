package com.nulldnx.explorer

import com.nulldnx.explorer.server.FtpServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.Socket

class FtpServerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun testFtpServerLifecycleAndBasicCommands() {
        val testPort = 21215
        val root = tempFolder.newFolder("ftp_root")
        val server = FtpServer(
            port = testPort,
            username = "testuser",
            password = "testpass",
            isAnonymous = false,
            rootDir = root
        )

        try {
            server.start()
            assertTrue(server.isServerRunning())

            // Connect a socket client
            val socket = Socket("127.0.0.1", testPort)
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))

            fun readLine(): String = reader.readLine()
            fun send(cmd: String) {
                writer.write("$cmd\r\n")
                writer.flush()
            }

            // 1. Welcome banner
            val banner = readLine()
            assertTrue(banner.startsWith("220"))

            // 2. Auth with wrong user
            send("USER wrong")
            val userResp = readLine()
            assertTrue(userResp.startsWith("331"))
            send("PASS wrongpass")
            val passResp = readLine()
            assertTrue(passResp.startsWith("530"))

            // 3. Auth with correct credentials
            send("USER testuser")
            assertTrue(readLine().startsWith("331"))
            send("PASS testpass")
            assertTrue(readLine().startsWith("230"))

            // 4. PWD
            send("PWD")
            val pwdResp = readLine()
            assertTrue(pwdResp.startsWith("257"))
            assertTrue(pwdResp.contains("\"/\""))

            // 5. SYST
            send("SYST")
            assertTrue(readLine().startsWith("215"))

            // 6. QUIT
            send("QUIT")
            assertTrue(readLine().startsWith("221"))

            socket.close()
        } finally {
            server.stop()
            assertFalse(server.isServerRunning())
        }
    }

    @Test
    fun testFtpServerAnonymousLogin() {
        val testPort = 21216
        val root = tempFolder.newFolder("ftp_anon_root")
        val server = FtpServer(
            port = testPort,
            username = "pc",
            password = "",
            isAnonymous = true,
            rootDir = root
        )

        try {
            server.start()
            val socket = Socket("127.0.0.1", testPort)
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))

            val banner = reader.readLine()
            assertTrue(banner.startsWith("220"))

            writer.write("USER anonymous\r\n")
            writer.flush()
            val resp = reader.readLine()
            assertTrue(resp.startsWith("230"))

            writer.write("QUIT\r\n")
            writer.flush()
            socket.close()
        } finally {
            server.stop()
        }
    }
}
