package com.nulldnx.explorer.server

import android.os.Environment
import android.util.Log
import kotlinx.coroutines.*
import java.io.*
import java.net.*
import java.text.SimpleDateFormat
import java.util.*

class FtpServer(
    val port: Int = 2121,
    val username: String = "pc",
    val password: String = "",
    val isAnonymous: Boolean = false,
    val rootDir: File = Environment.getExternalStorageDirectory()
) {

    private val tag = "FtpServer"
    private var serverSocket: ServerSocket? = null
    private var isRunning = false
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private fun logI(msg: String) {
        try { Log.i(tag, msg) } catch (ignored: Throwable) {}
    }
    private fun logD(msg: String) {
        try { Log.d(tag, msg) } catch (ignored: Throwable) {}
    }
    private fun logE(msg: String, tr: Throwable? = null) {
        try { Log.e(tag, msg, tr) } catch (ignored: Throwable) {}
    }

    fun isServerRunning(): Boolean = isRunning

    fun start() {
        if (isRunning) return
        try {
            serverSocket = ServerSocket(port)
            isRunning = true
            logI("Servidor FTP iniciado en puerto $port, root=${rootDir.absolutePath}")

            scope.launch {
                while (isRunning && serverSocket != null && !serverSocket!!.isClosed) {
                    try {
                        val client = serverSocket!!.accept()
                        launch {
                            handleClient(client)
                        }
                    } catch (e: SocketException) {
                        break
                    } catch (e: Exception) {
                        logE("Error aceptando cliente FTP", e)
                    }
                }
            }
        } catch (e: Exception) {
            logE("Error al iniciar servidor FTP", e)
            isRunning = false
            throw e
        }
    }

    fun stop() {
        isRunning = false
        try {
            serverSocket?.close()
        } catch (ignored: Exception) {}
        serverSocket = null
        scope.cancel()
        logI("Servidor FTP detenido")
    }

    private suspend fun handleClient(socket: Socket) = withContext(Dispatchers.IO) {
        val clientIp = socket.inetAddress.hostAddress
        logD("Cliente conectado desde $clientIp")

        var currentDir = rootDir
        var userAuthenticated = isAnonymous
        var userAttempt: String? = null
        var passiveServerSocket: ServerSocket? = null
        var renameFrom: File? = null

        val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
        val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))

        fun send(code: Int, text: String) {
            try {
                writer.write("$code $text\r\n")
                writer.flush()
                logD("-> $code $text")
            } catch (ignored: Exception) {}
        }

        fun sendRaw(line: String) {
            try {
                writer.write("$line\r\n")
                writer.flush()
            } catch (ignored: Exception) {}
        }

        fun resolvePath(arg: String): File {
            val clean = arg.trim()
            val target = when {
                clean == "/" || clean.isEmpty() -> rootDir
                clean.startsWith("/") -> File(rootDir, clean.trimStart('/'))
                else -> File(currentDir, clean)
            }
            // Evitar Path Traversal fuera de rootDir
            val canonical = try { target.canonicalFile } catch (e: Exception) { target.absoluteFile }
            val rootCanonical = try { rootDir.canonicalFile } catch (e: Exception) { rootDir.absoluteFile }
            return if (canonical.path.startsWith(rootCanonical.path)) canonical else rootCanonical
        }

        fun getVirtualPath(file: File): String {
            val rootPath = try { rootDir.canonicalPath } catch (e: Exception) { rootDir.absolutePath }
            val filePath = try { file.canonicalPath } catch (e: Exception) { file.absolutePath }
            if (filePath == rootPath) return "/"
            if (filePath.startsWith(rootPath)) {
                return filePath.substring(rootPath.length).replace(File.separatorChar, '/')
            }
            return "/"
        }

        try {
            send(220, "null-explorer FTP server ready")

            while (isRunning && !socket.isClosed) {
                val line = reader.readLine() ?: break
                val trimmed = line.trim()
                if (trimmed.isEmpty()) continue

                val parts = trimmed.split(" ", limit = 2)
                val cmd = parts[0].uppercase(Locale.ROOT)
                val arg = if (parts.size > 1) parts[1].trim() else ""

                logD("<- $cmd $arg")

                when (cmd) {
                    "USER" -> {
                        userAttempt = arg
                        if (isAnonymous || arg.equals("anonymous", ignoreCase = true)) {
                            userAuthenticated = true
                            send(230, "User logged in, proceed.")
                        } else if (arg == username) {
                            if (password.isEmpty()) {
                                userAuthenticated = true
                                send(230, "User logged in.")
                            } else {
                                send(331, "User name okay, need password.")
                            }
                        } else {
                            send(331, "User name okay, need password.")
                        }
                    }

                    "PASS" -> {
                        if (userAuthenticated) {
                            send(230, "Already logged in.")
                        } else if (isAnonymous) {
                            userAuthenticated = true
                            send(230, "User logged in.")
                        } else if (userAttempt == username && (password.isEmpty() || arg == password)) {
                            userAuthenticated = true
                            send(230, "User logged in, proceed.")
                        } else {
                            send(530, "Authentication failed.")
                        }
                    }

                    "QUIT" -> {
                        send(221, "Goodbye.")
                        break
                    }

                    "NOOP" -> send(200, "OK")

                    "SYST" -> send(215, "UNIX Type: L8")

                    "FEAT" -> {
                        sendRaw("211-Features:")
                        sendRaw(" UTF8")
                        sendRaw(" SIZE")
                        sendRaw(" MLSD")
                        sendRaw("211 End")
                    }

                    "OPTS" -> {
                        if (arg.uppercase(Locale.ROOT).startsWith("UTF8")) {
                            send(200, "UTF8 mode enabled")
                        } else {
                            send(502, "Command not implemented")
                        }
                    }

                    "TYPE" -> {
                        send(200, "Type set to $arg")
                    }

                    "PWD", "XPWD" -> {
                        val virt = getVirtualPath(currentDir)
                        send(257, "\"$virt\" is current directory.")
                    }

                    "CWD", "XCWD" -> {
                        if (!userAuthenticated) {
                            send(530, "Please login first.")
                            continue
                        }
                        val target = resolvePath(arg)
                        if (target.exists() && target.isDirectory) {
                            currentDir = target
                            send(250, "Directory changed to ${getVirtualPath(currentDir)}")
                        } else {
                            send(550, "Failed to change directory.")
                        }
                    }

                    "CDUP", "XCUP" -> {
                        if (!userAuthenticated) {
                            send(530, "Please login first.")
                            continue
                        }
                        val parent = currentDir.parentFile
                        val rootCanonical = try { rootDir.canonicalPath } catch (e: Exception) { rootDir.absolutePath }
                        val parentPath = try { parent?.canonicalPath } catch (e: Exception) { parent?.absolutePath }
                        if (parent != null && parentPath != null && parentPath.startsWith(rootCanonical)) {
                            currentDir = parent
                        } else {
                            currentDir = rootDir
                        }
                        send(250, "Directory changed to ${getVirtualPath(currentDir)}")
                    }

                    "PASV" -> {
                        if (!userAuthenticated) {
                            send(530, "Please login first.")
                            continue
                        }
                        try {
                            passiveServerSocket?.close()
                            passiveServerSocket = ServerSocket(0)
                            val pPort = passiveServerSocket!!.localPort
                            val localAddr = socket.localAddress.hostAddress ?: "127.0.0.1"
                            val ipParts = localAddr.split(".").map { it.toInt() }
                            val p1 = pPort / 256
                            val p2 = pPort % 256
                            val pasvMsg = "Entering Passive Mode (${ipParts[0]},${ipParts[1]},${ipParts[2]},${ipParts[3]},$p1,$p2)"
                            send(227, pasvMsg)
                        } catch (e: Exception) {
                            send(425, "Cannot open passive connection.")
                        }
                    }

                    "EPSV" -> {
                        if (!userAuthenticated) {
                            send(530, "Please login first.")
                            continue
                        }
                        try {
                            passiveServerSocket?.close()
                            passiveServerSocket = ServerSocket(0)
                            val pPort = passiveServerSocket!!.localPort
                            send(229, "Entering Extended Passive Mode (|||$pPort|)")
                        } catch (e: Exception) {
                            send(425, "Cannot open passive connection.")
                        }
                    }

                    "LIST", "NLST" -> {
                        if (!userAuthenticated) {
                            send(530, "Please login first.")
                            continue
                        }
                        val pServer = passiveServerSocket
                        if (pServer == null) {
                            send(425, "Use PASV first.")
                            continue
                        }
                        send(150, "Here comes the directory listing.")
                        try {
                            val dataSocket = pServer.accept()
                            dataSocket.use { ds ->
                                val out = BufferedWriter(OutputStreamWriter(ds.getOutputStream(), Charsets.UTF_8))
                                val files = currentDir.listFiles() ?: emptyArray()
                                val sdf = SimpleDateFormat("MMM dd HH:mm", Locale.US)

                                for (f in files) {
                                    if (cmd == "NLST") {
                                        out.write("${f.name}\r\n")
                                    } else {
                                        val isDir = f.isDirectory
                                        val perms = if (isDir) "drwxr-xr-x" else "-rw-r--r--"
                                        val size = if (isDir) 0L else f.length()
                                        val dateStr = sdf.format(Date(f.lastModified()))
                                        out.write("$perms 1 owner group $size $dateStr ${f.name}\r\n")
                                    }
                                }
                                out.flush()
                            }
                            send(226, "Directory send OK.")
                        } catch (e: Exception) {
                            send(426, "Connection closed; transfer aborted.")
                        } finally {
                            try { pServer.close() } catch (ignored: Exception) {}
                            passiveServerSocket = null
                        }
                    }

                    "MLSD" -> {
                        if (!userAuthenticated) {
                            send(530, "Please login first.")
                            continue
                        }
                        val pServer = passiveServerSocket
                        if (pServer == null) {
                            send(425, "Use PASV first.")
                            continue
                        }
                        send(150, "Opening data connection for directory listing.")
                        try {
                            val dataSocket = pServer.accept()
                            dataSocket.use { ds ->
                                val out = BufferedWriter(OutputStreamWriter(ds.getOutputStream(), Charsets.UTF_8))
                                val files = currentDir.listFiles() ?: emptyArray()
                                val sdf = SimpleDateFormat("yyyyMMddHHmmss", Locale.US)

                                for (f in files) {
                                    val type = if (f.isDirectory) "dir" else "file"
                                    val size = if (f.isDirectory) 0L else f.length()
                                    val modify = sdf.format(Date(f.lastModified()))
                                    out.write("type=$type;size=$size;modify=$modify; ${f.name}\r\n")
                                }
                                out.flush()
                            }
                            send(226, "Directory send OK.")
                        } catch (e: Exception) {
                            send(426, "Connection closed; transfer aborted.")
                        } finally {
                            try { pServer.close() } catch (ignored: Exception) {}
                            passiveServerSocket = null
                        }
                    }

                    "RETR" -> {
                        if (!userAuthenticated) {
                            send(530, "Please login first.")
                            continue
                        }
                        val pServer = passiveServerSocket
                        if (pServer == null) {
                            send(425, "Use PASV first.")
                            continue
                        }
                        val target = resolvePath(arg)
                        if (!target.exists() || target.isDirectory) {
                            send(550, "File not found or is a directory.")
                            try { pServer.close() } catch (ignored: Exception) {}
                            passiveServerSocket = null
                            continue
                        }

                        send(150, "Opening BINARY mode data connection for ${target.name} (${target.length()} bytes).")
                        try {
                            val dataSocket = pServer.accept()
                            dataSocket.use { ds ->
                                val outStream = ds.getOutputStream()
                                FileInputStream(target).use { fis ->
                                    val buf = ByteArray(32768)
                                    var read: Int
                                    while (fis.read(buf).also { read = it } > 0) {
                                        outStream.write(buf, 0, read)
                                    }
                                    outStream.flush()
                                }
                            }
                            send(226, "Transfer complete.")
                        } catch (e: Exception) {
                            send(426, "Transfer aborted: ${e.message}")
                        } finally {
                            try { pServer.close() } catch (ignored: Exception) {}
                            passiveServerSocket = null
                        }
                    }

                    "STOR" -> {
                        if (!userAuthenticated) {
                            send(530, "Please login first.")
                            continue
                        }
                        val pServer = passiveServerSocket
                        if (pServer == null) {
                            send(425, "Use PASV first.")
                            continue
                        }
                        val target = resolvePath(arg)
                        send(150, "Opening BINARY mode data connection for ${target.name}.")
                        try {
                            val dataSocket = pServer.accept()
                            dataSocket.use { ds ->
                                val inStream = ds.getInputStream()
                                FileOutputStream(target).use { fos ->
                                    val buf = ByteArray(32768)
                                    var read: Int
                                    while (inStream.read(buf).also { read = it } > 0) {
                                        fos.write(buf, 0, read)
                                    }
                                    fos.flush()
                                }
                            }
                            send(226, "Transfer complete.")
                        } catch (e: Exception) {
                            send(426, "Transfer aborted: ${e.message}")
                        } finally {
                            try { pServer.close() } catch (ignored: Exception) {}
                            passiveServerSocket = null
                        }
                    }

                    "DELE" -> {
                        if (!userAuthenticated) {
                            send(530, "Please login first.")
                            continue
                        }
                        val target = resolvePath(arg)
                        if (target.exists() && !target.isDirectory && target.delete()) {
                            send(250, "File deleted successfully.")
                        } else {
                            send(550, "Failed to delete file.")
                        }
                    }

                    "MKD", "XMKD" -> {
                        if (!userAuthenticated) {
                            send(530, "Please login first.")
                            continue
                        }
                        val target = resolvePath(arg)
                        if (target.mkdirs()) {
                            send(257, "\"${getVirtualPath(target)}\" created.")
                        } else {
                            send(550, "Failed to create directory.")
                        }
                    }

                    "RMD", "XRMD" -> {
                        if (!userAuthenticated) {
                            send(530, "Please login first.")
                            continue
                        }
                        val target = resolvePath(arg)
                        if (target.exists() && target.isDirectory && target.deleteRecursively()) {
                            send(250, "Directory removed.")
                        } else {
                            send(550, "Failed to remove directory.")
                        }
                    }

                    "RNFR" -> {
                        if (!userAuthenticated) {
                            send(530, "Please login first.")
                            continue
                        }
                        val target = resolvePath(arg)
                        if (target.exists()) {
                            renameFrom = target
                            send(350, "Requested file action pending further information.")
                        } else {
                            send(550, "File not found.")
                        }
                    }

                    "RNTO" -> {
                        if (!userAuthenticated) {
                            send(530, "Please login first.")
                            continue
                        }
                        val from = renameFrom
                        if (from == null) {
                            send(503, "Bad sequence of commands; call RNFR first.")
                            continue
                        }
                        val target = resolvePath(arg)
                        if (from.renameTo(target)) {
                            renameFrom = null
                            send(250, "File renamed successfully.")
                        } else {
                            renameFrom = null
                            send(550, "Rename failed.")
                        }
                    }

                    "SIZE" -> {
                        if (!userAuthenticated) {
                            send(530, "Please login first.")
                            continue
                        }
                        val target = resolvePath(arg)
                        if (target.exists() && !target.isDirectory) {
                            send(213, "${target.length()}")
                        } else {
                            send(550, "File not found or is a directory.")
                        }
                    }

                    else -> {
                        send(502, "Command not implemented: $cmd")
                    }
                }
            }
        } catch (e: Exception) {
            logD("Conexión terminada con cliente: ${e.message}")
        } finally {
            try { passiveServerSocket?.close() } catch (ignored: Exception) {}
            try { socket.close() } catch (ignored: Exception) {}
            logD("Sesión cliente finalizada")
        }
    }

    companion object {
        fun getLocalIpAddress(): String? {
            try {
                val interfaces = NetworkInterface.getNetworkInterfaces()
                var fallbackIp: String? = null
                while (interfaces.hasMoreElements()) {
                    val iface = interfaces.nextElement()
                    if (iface.isLoopback || !iface.isUp) continue
                    val addresses = iface.inetAddresses
                    while (addresses.hasMoreElements()) {
                        val addr = addresses.nextElement()
                        if (!addr.isLoopbackAddress && addr is Inet4Address) {
                            val ip = addr.hostAddress ?: continue
                            if (iface.name.startsWith("wlan") || iface.name.startsWith("ap") || iface.name.startsWith("eth")) {
                                return ip
                            }
                            if (fallbackIp == null) {
                                fallbackIp = ip
                            }
                        }
                    }
                }
                return fallbackIp
            } catch (e: Exception) {
                return null
            }
        }
    }
}
