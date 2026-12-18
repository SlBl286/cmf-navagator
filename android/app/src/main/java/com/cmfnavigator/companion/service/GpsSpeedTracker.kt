package com.cmfnavigator.companion.service

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Lightweight GPS speed reader (`LocationManager.GPS_PROVIDER`) that runs ONLY while
 * active navigation is streaming to the watch, supplying `currentSpeedKmh` for `CN` v1.
 */
class GpsSpeedTracker(
    private val context: Context,
    private val onSpeedChanged: (Int) -> Unit,
) {
    private val lm = context.getSystemService(LocationManager::class.java)
    @Volatile var currentSpeedKmh: Int? = null
        private set

    private var running = false
    private var lastReportedSpeed: Int? = null

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            if (!location.hasSpeed()) return
            val kmh = (location.speed * 3.6f).roundToInt().coerceIn(0, 254)
            currentSpeedKmh = kmh
            val prev = lastReportedSpeed
            if (prev == null || abs(kmh - prev) >= 2) {
                lastReportedSpeed = kmh
                onSpeedChanged(kmh)
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun start() {
        if (running) return
        val hasPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPerm || lm == null) return

        runCatching {
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER,
                    1500L,
                    2f,
                    listener,
                    Looper.getMainLooper(),
                )
                running = true
                NavigationBus.log("GPS speed tracker started")
            }
        }.onFailure {
            NavigationBus.log("GPS speed start failed: ${it.message}")
        }
    }

    fun stop() {
        if (!running) return
        running = false
        currentSpeedKmh = null
        lastReportedSpeed = null
        runCatching { lm?.removeUpdates(listener) }
        NavigationBus.log("GPS speed tracker stopped")
    }
}
