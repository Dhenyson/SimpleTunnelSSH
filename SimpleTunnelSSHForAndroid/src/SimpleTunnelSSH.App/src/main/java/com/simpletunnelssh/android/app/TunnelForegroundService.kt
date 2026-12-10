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
import com.simpletunnelssh.android.core.models.AppConfiguration
import com.simpletunnelssh.android.core.models.TunnelRuntimeSnapshot
import com.simpletunnelssh.android.core.services.TunnelRuntimeManager
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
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
            combine(applicationContextRef.runtimeSnapshots, applicationContextRef.configuration) { snapshots, configuration ->
                snapshots to configuration
            }.collectLatest { (snapshots, configuration) ->
                val notification = buildNotification(snapshots, configuration)

                if (!foregroundStarted) {
                    startForeground(NotificationId, notification)
                    foregroundStarted = true
                } else {
                    notificationManager().notify(NotificationId, notification)
                }

                // Faulted sessions stay in the map, so the service keeps running until every session is disconnected.
                val shouldStop = snapshots.values.none { it.isConnecting || it.isActive || it.isAwaitingAuthentication || it.isFaulted }
                if (shouldStop) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    foregroundStarted = false
                    stopSelf()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = buildNotification(applicationContextRef.runtimeSnapshots.value, applicationContextRef.configuration.value)
        if (!foregroundStarted) {
            startForeground(NotificationId, notification)
            foregroundStarted = true
        }

        when (intent?.action) {
            ActionRestore -> {
                // Runs in the application scope: this service may stop itself before the restore finishes.
                applicationContextRef.launchBootRestore()
            }

            ActionStop -> {
                serviceScope.launch {
                    applicationContextRef.deactivateAllConnections()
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

    private fun buildNotification(snapshots: Map<UUID, TunnelRuntimeSnapshot>, configuration: AppConfiguration): Notification {
        val runningCount = snapshots.values.count { TunnelRuntimeManager.isRunning(it) }
        val contentText = resources.getQuantityString(R.plurals.notification_tunnels_active, runningCount, runningCount)
        val sessionLines = snapshots.map { (connectionId, snapshot) ->
            val connectionName = configuration.connections.firstOrNull { it.id == connectionId }?.name ?: connectionId.toString()
            getString(R.string.notification_session_line, connectionName, snapshot.statusText)
        }
        val bigText = if (sessionLines.isEmpty()) contentText else sessionLines.joinToString(separator = "\n")

        return buildNotification(contentText, bigText)
    }

    private fun buildNotification(contentText: String, bigText: String): Notification {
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
            .setStyle(NotificationCompat.BigTextStyle().bigText(bigText))
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, getString(R.string.notification_open), openIntent)
            .addAction(0, getString(R.string.notification_stop_all), stopIntent)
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
