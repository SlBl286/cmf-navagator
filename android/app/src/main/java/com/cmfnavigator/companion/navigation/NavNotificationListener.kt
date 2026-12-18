package com.cmfnavigator.companion.navigation

import android.Manifest
import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.content.ContextCompat
import com.cmfnavigator.companion.service.NavigationBus
import com.cmfnavigator.companion.service.NavigationSyncService
import com.cmfnavigator.companion.service.WatchConnectionState

/**
 * Listens for active Google Maps turn-by-turn notifications, publishes normalized
 * updates onto [NavigationBus], and auto-starts/stops [NavigationSyncService] so
 * the user never needs to manually open the companion app on their phone.
 */
class NavNotificationListener : NotificationListenerService() {

    private var activeNavKey: String? = null

    override fun onListenerConnected() {
        super.onListenerConnected()
        activeInstance = this
        NavigationBus.setListenerConnected(true)
        NavigationBus.log("NotificationListener connected")
        // Pick up any already-active Google Maps navigation session
        rescanActiveNotifications(force = true)
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        if (activeInstance === this) activeInstance = null
        NavigationBus.setListenerConnected(false)
        NavigationBus.log("NotificationListener disconnected")
    }

    override fun onDestroy() {
        super.onDestroy()
        if (activeInstance === this) activeInstance = null
    }

    fun rescanActiveNotifications(force: Boolean = true) {
        val list = runCatching { activeNotifications }.getOrNull() ?: return
        var foundNav = false
        for (sbn in list) {
            if (sbn.packageName == GoogleMapsParser.GOOGLE_MAPS_PACKAGE) {
                if (inspectNotification(sbn, force = force)) {
                    foundNav = true
                }
            }
        }
        if (!foundNav && activeNavKey != null) {
            activeNavKey = null
            NavigationBus.onNavigationEnded(arrived = false)
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        inspectNotification(sbn, force = false)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (sbn.packageName != GoogleMapsParser.GOOGLE_MAPS_PACKAGE) return
        if (activeNavKey != null && sbn.key == activeNavKey) {
            activeNavKey = null
            NavigationBus.log("Google Maps navigation ended")
            NavigationBus.onNavigationEnded(arrived = false)
            NavigationSyncService.autoStop(applicationContext)
        }
    }

    private fun inspectNotification(sbn: StatusBarNotification, force: Boolean): Boolean {
        if (sbn.packageName != GoogleMapsParser.GOOGLE_MAPS_PACKAGE) return false
        val n = sbn.notification ?: return false
        val extras = n.extras ?: return false

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_TITLE_BIG)?.toString()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()
        val infoText = extras.getCharSequence(Notification.EXTRA_INFO_TEXT)?.toString()

        val iconManeuver = TurnIconClassifier.classifyIcon(applicationContext, n.getLargeIcon())

        val raw = RawNavNotification(
            packageName = sbn.packageName,
            category = n.category,
            channelId = n.channelId,
            isOngoing = sbn.isOngoing,
            title = title,
            text = text,
            bigText = bigText,
            subText = subText,
            infoText = infoText,
            iconManeuver = iconManeuver,
        )

        val parsed = GoogleMapsParser.parse(raw)
        if (parsed == null) {
            NavigationBus.log("GMaps ignored (cat=${n.category}, ch=${n.channelId}, ongoing=${sbn.isOngoing})")
            return false
        }
        activeNavKey = sbn.key
        NavigationBus.onNavigationUpdate(parsed, force = force)
        ensureSyncServiceRunning()
        return true
    }

    companion object {
        @Volatile
        private var activeInstance: NavNotificationListener? = null

        fun rescanIfConnected(force: Boolean = true) {
            activeInstance?.rescanActiveNotifications(force = force)
        }

        /**
         * Forces Android's NotificationManagerService to rebind this listener.
         * Required on ColorOS/OnePlus/MIUI where swiping the app from Recents leaves
         * the listener enabled in Settings but unbound, and `requestRebind()` alone is ignored.
         */
        fun forceRebind(context: Context) {
            val cn = ComponentName(context, NavNotificationListener::class.java)
            val pm = context.packageManager
            runCatching {
                pm.setComponentEnabledSetting(
                    cn,
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP,
                )
                pm.setComponentEnabledSetting(
                    cn,
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP,
                )
                requestRebind(cn)
                NavigationBus.log("Requested NotificationListener rebind")
            }.onFailure {
                NavigationBus.log("Rebind failed: ${it.message}")
            }
        }
    }

    private fun ensureSyncServiceRunning() {
        val st = NavigationBus.state.value.connectionState
        if (st == WatchConnectionState.CONNECTED || st == WatchConnectionState.CONNECTING) return
        val hasBle = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.BLUETOOTH_CONNECT,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasBle) {
            NavigationBus.log("Auto-start skipped: missing BLUETOOTH_CONNECT")
            return
        }
        runCatching {
            NavigationBus.log("Google Maps active -> auto-starting BLE sync")
            NavigationSyncService.autoStart(applicationContext)
        }.onFailure {
            NavigationBus.log("Auto-start failed: ${it.message}")
        }
    }
}
