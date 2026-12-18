package com.cmfnavigator.companion.transport

import android.content.Context

/** Caches the 32-hex pairing secret (`AT GETSECRET`) per hashed watch ID in private SharedPreferences. */
class SecretStore(context: Context) {
    private val prefs = context.getSharedPreferences("cmf_nav_secrets", Context.MODE_PRIVATE)

    fun get(watchId: String): String? = prefs.getString(watchId, null)

    fun put(watchId: String, secretHex: String) {
        prefs.edit().putString(watchId, secretHex).apply()
    }

    fun clear(watchId: String) {
        prefs.edit().remove(watchId).apply()
    }
}
