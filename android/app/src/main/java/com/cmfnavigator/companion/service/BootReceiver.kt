package com.cmfnavigator.companion.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.cmfnavigator.companion.navigation.NavNotificationListener

/**
 * Ensures [NavNotificationListener] is rebound after device reboot or app update,
 * and makes the app eligible for ColorOS/OEM "Auto-launch" background whitelisting.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            -> NavNotificationListener.forceRebind(context.applicationContext)
        }
    }
}
