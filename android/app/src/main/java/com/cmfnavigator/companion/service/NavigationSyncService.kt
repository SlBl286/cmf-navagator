package com.cmfnavigator.companion.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.service.notification.NotificationListenerService
import com.cmfnavigator.companion.R
import com.cmfnavigator.companion.navigation.NavNotificationListener
import com.cmfnavigator.companion.ui.MainActivity

/**
 * Foreground service (`connectedDevice`) that keeps [WatchSyncManager] alive
 * reliably while the screen is off or the UI is in the background.
 */
class NavigationSyncService : Service() {

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        WatchSyncManager.setNotificationCallback(::updateNotification)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISCONNECT -> {
                WatchSyncManager.stop()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_AUTO_STOP -> {
                WatchSyncManager.scheduleAutoStop {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
                return START_NOT_STICKY
            }
            ACTION_SYNC_NOW -> {
                WatchSyncManager.syncNow()
                return START_STICKY
            }
            ACTION_AUTO_CONNECT -> {
                startForeground(
                    NOTIF_ID,
                    buildNotification("Google Maps đang dẫn đường — kết nối đồng hồ..."),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
                )
                WatchSyncManager.start(this, isAuto = true)
                return START_STICKY
            }
            else -> {
                startForeground(
                    NOTIF_ID,
                    buildNotification("Đang kết nối CMF Watch Pro 2..."),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
                )
                if (!NavigationBus.state.value.listenerConnected) {
                    runCatching {
                        NotificationListenerService.requestRebind(
                            ComponentName(this, NavNotificationListener::class.java)
                        )
                    }
                }
                WatchSyncManager.start(this, isAuto = false)
                return START_STICKY
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        WatchSyncManager.setNotificationCallback(null)
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        val ch = NotificationChannel(
            CHANNEL_ID,
            "CMF Navigator BLE Sync",
            NotificationManager.IMPORTANCE_LOW,
        )
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("CMF Navigator")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_launcher_fg)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    companion object {
        private const val CHANNEL_ID = "cmf_navigator_sync"
        private const val NOTIF_ID = 1001
        private const val ACTION_CONNECT = "com.cmfnavigator.CONNECT"
        private const val ACTION_AUTO_CONNECT = "com.cmfnavigator.AUTO_CONNECT"
        private const val ACTION_DISCONNECT = "com.cmfnavigator.DISCONNECT"
        private const val ACTION_AUTO_STOP = "com.cmfnavigator.AUTO_STOP"
        private const val ACTION_SYNC_NOW = "com.cmfnavigator.SYNC_NOW"

        fun start(context: Context) {
            context.startForegroundService(
                Intent(context, NavigationSyncService::class.java).setAction(ACTION_CONNECT)
            )
        }

        fun autoStart(context: Context) {
            try {
                context.startForegroundService(
                    Intent(context, NavigationSyncService::class.java).setAction(ACTION_AUTO_CONNECT)
                )
            } catch (e: Exception) {
                // Android 14+ may block FGS start from background if battery optimization is on;
                // fall back to running BLE directly inside the NotificationListenerService process.
                NavigationBus.log("FGS blocked in background (${e.javaClass.simpleName}) -> direct BLE mode")
                WatchSyncManager.start(context.applicationContext, isAuto = true)
            }
        }

        fun stop(context: Context) {
            WatchSyncManager.stop()
            runCatching {
                context.startService(
                    Intent(context, NavigationSyncService::class.java).setAction(ACTION_DISCONNECT)
                )
            }
        }

        fun autoStop(context: Context) {
            WatchSyncManager.scheduleAutoStop {
                runCatching {
                    context.stopService(Intent(context, NavigationSyncService::class.java))
                }
            }
        }

        fun syncNow(context: Context) {
            WatchSyncManager.syncNow()
        }
    }
}
