package com.simpletunnelssh.android.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class TunnelForegroundService : Service() {
    companion object {
        private const val NotificationId = 2001
        private const val ChannelId = "simple_tunnel_ssh_runtime"
        private const val ChannelName = "Simple Tunnel SSH"

        private const val ActionStart = "com.simpletunnelssh.android.app.action.START"
        private const val ActionRestore = "com.simpletunnelssh.android.app.action.RESTORE"
        private const val ActionStop = "com.simpletunnelssh.android.app.action.STOP"

        fun ensureRunning(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, TunnelForegroundService::class.java).setAction(ActionStart),
            )
        }

        fun restoreFromBoot(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, TunnelForegroundService::class.java).setAction(ActionRestore),
            )
        }

        fun stopTunnel(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, TunnelForegroundService::class.java).setAction(ActionStop),
            )
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var applicationContextRef: TunnelApplicationContext
    private var foregroundStarted = false

    override fun onCreate() {
        super.onCreate()
        applicationContextRef = TunnelApplicationContext.from(this)
        createNotificationChannel()

        serviceScope.launch {
            applicationContextRef.runtimeSnapshot.collectLatest { snapshot ->
                val notification = buildNotification(snapshot.statusText)

                if (!foregroundStarted) {
                    startForeground(NotificationId, notification)
                    foregroundStarted = true
                } else {
                    notificationManager().notify(NotificationId, notification)
                }

                val shouldStop = snapshot.connectionId == null && !snapshot.isConnecting && !snapshot.isActive && !snapshot.isAwaitingAuthentication && !snapshot.isFaulted
                if (shouldStop) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    foregroundStarted = false
                    stopSelf()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = buildNotification(applicationContextRef.runtimeSnapshot.value.statusText)
        if (!foregroundStarted) {
            startForeground(NotificationId, notification)
            foregroundStarted = true
        }

        when (intent?.action) {
            ActionRestore -> {
                serviceScope.launch {
                    applicationContextRef.restoreOnBootIfNeeded()
                }
            }

            ActionStop -> {
                serviceScope.launch {
                    applicationContextRef.deactivateConnection()
                }
            }
        }

        return START_STICKY
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildNotification(contentText: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainFormActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, TunnelForegroundService::class.java).setAction(ActionStop),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, ChannelId)
            .setSmallIcon(R.drawable.ic_notification_tunnel)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(contentText))
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, getString(R.string.notification_open), openIntent)
            .addAction(0, getString(R.string.notification_stop), stopIntent)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return
        }

        val channel = NotificationChannel(ChannelId, ChannelName, NotificationManager.IMPORTANCE_LOW).apply {
            description = getString(R.string.notification_channel_description)
        }
        notificationManager().createNotificationChannel(channel)
    }

    private fun notificationManager(): NotificationManager {
        return getSystemService(NotificationManager::class.java)
    }
}
