package com.nulldnx.explorer.server

import android.app.*
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.nulldnx.explorer.R
import com.nulldnx.explorer.ui.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class FtpServerService : Service() {

    private var ftpServer: FtpServer? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_START

        if (action == ACTION_STOP) {
            stopServer()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val port = intent?.getIntExtra(EXTRA_PORT, 2121) ?: 2121
        val username = intent?.getStringExtra(EXTRA_USER) ?: "pc"
        val password = intent?.getStringExtra(EXTRA_PASS) ?: ""
        val isAnonymous = intent?.getBooleanExtra(EXTRA_ANONYMOUS, false) ?: false

        startServer(port, username, password, isAnonymous)
        return START_NOT_STICKY
    }

    private fun startServer(port: Int, user: String, pass: String, isAnon: Boolean) {
        try {
            ftpServer?.stop()
            val server = FtpServer(
                port = port,
                username = user,
                password = pass,
                isAnonymous = isAnon
            )
            server.start()
            ftpServer = server

            val ip = FtpServer.getLocalIpAddress() ?: "127.0.0.1"
            val url = "ftp://$ip:$port"

            _serverState.value = ServerState(
                isRunning = true,
                url = url,
                ip = ip,
                port = port,
                user = user,
                password = pass,
                isAnonymous = isAnon
            )

            startForeground(NOTIFICATION_ID, buildNotification(url))
        } catch (e: Exception) {
            _serverState.value = ServerState(isRunning = false)
            stopSelf()
        }
    }

    private fun stopServer() {
        ftpServer?.stop()
        ftpServer = null
        _serverState.value = ServerState(isRunning = false)
    }

    override fun onDestroy() {
        stopServer()
        super.onDestroy()
    }

    private fun buildNotification(url: String): Notification {
        createNotificationChannel()

        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pOpen = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, FtpServerService::class.java).apply {
            action = ACTION_STOP
        }
        val pStop = PendingIntent.getService(
            this, 1, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Servidor FTP activo")
            .setContentText(url)
            .setSmallIcon(R.drawable.ic_network)
            .setContentIntent(pOpen)
            .addAction(R.drawable.ic_delete, "Detener", pStop)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Acceso desde red (Servidor FTP)",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Notificación persistente mientras el servidor FTP está activo"
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    data class ServerState(
        val isRunning: Boolean = false,
        val url: String = "",
        val ip: String = "",
        val port: Int = 2121,
        val user: String = "pc",
        val password: String = "",
        val isAnonymous: Boolean = false
    )

    companion object {
        const val ACTION_START = "com.nulldnx.explorer.server.START"
        const val ACTION_STOP = "com.nulldnx.explorer.server.STOP"

        const val EXTRA_PORT = "extra_port"
        const val EXTRA_USER = "extra_user"
        const val EXTRA_PASS = "extra_pass"
        const val EXTRA_ANONYMOUS = "extra_anonymous"

        private const val CHANNEL_ID = "ftp_server_channel"
        private const val NOTIFICATION_ID = 2121

        private val _serverState = MutableStateFlow(ServerState())
        val serverState: StateFlow<ServerState> = _serverState

        fun start(context: Context, port: Int = 2121, user: String = "pc", pass: String = "", isAnonymous: Boolean = false) {
            val intent = Intent(context, FtpServerService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_PORT, port)
                putExtra(EXTRA_USER, user)
                putExtra(EXTRA_PASS, pass)
                putExtra(EXTRA_ANONYMOUS, isAnonymous)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, FtpServerService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
