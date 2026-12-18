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

data class GpsFix(
    val lat: Double,
    val lon: Double,
    val speedKmh: Int?,
    val bearingDeg: Float?,
)

/**
 * Lightweight GPS tracker (`LocationManager.GPS_PROVIDER`) that runs ONLY while
 * active navigation is streaming to the watch, supplying speed + coordinates for
 * `OsmOverpassProvider` road intelligence.
 */
class GpsSpeedTracker(
    private val context: Context,
    private val onFix: (GpsFix) -> Unit,
) {
    private val lm = context.getSystemService(LocationManager::class.java)
    @Volatile var lastFix: GpsFix? = null
        private set

    val currentSpeedKmh: Int? get() = lastFix?.speedKmh

    private var running = false
    private var lastReportedSpeed: Int? = null
    private var lastReportedAtMs: Long = 0L

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            val kmh = if (location.hasSpeed()) {
                (location.speed * 3.6f).roundToInt().coerceIn(0, 254)
            } else {
                null
            }
            val bearing = if (location.hasBearing() && (kmh == null || kmh >= 5)) {
                location.bearing
            } else {
                null
            }
            val fix = GpsFix(
                lat = location.latitude,
                lon = location.longitude,
                speedKmh = kmh,
                bearingDeg = bearing,
            )
            lastFix = fix

            val now = System.currentTimeMillis()
            val speedDelta = if (kmh != null && lastReportedSpeed != null) abs(kmh - lastReportedSpeed!!) else 99
            if (speedDelta >= 2 || now - lastReportedAtMs >= 4000L) {
                lastReportedSpeed = kmh
                lastReportedAtMs = now
                onFix(fix)
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun refreshLastKnownLocation(): GpsFix? {
        val hasPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPerm || lm == null) return lastFix

        val providers = listOf(
            LocationManager.FUSED_PROVIDER,
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER,
        )
        var best: Location? = null
        for (p in providers) {
            val loc = runCatching { lm.getLastKnownLocation(p) }.getOrNull() ?: continue
            if (best == null || loc.time > best.time) {
                best = loc
            }
        }
        if (best != null) {
            val fix = GpsFix(
                lat = best.latitude,
                lon = best.longitude,
                speedKmh = if (best.hasSpeed()) (best.speed * 3.6f).roundToInt().coerceIn(0, 254) else null,
                bearingDeg = if (best.hasBearing()) best.bearing else null,
            )
            lastFix = fix
            return fix
        }
        return lastFix
    }

    @SuppressLint("MissingPermission")
    fun start() {
        val hasPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPerm || lm == null) return

        // Seed immediately with last known location so MapView works even indoors!
        refreshLastKnownLocation()?.let { onFix(it) }

        if (running) return
        runCatching {
            val providersToBind = buildList {
                if (lm.allProviders.contains(LocationManager.FUSED_PROVIDER)) {
                    add(LocationManager.FUSED_PROVIDER)
                }
                if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                    add(LocationManager.GPS_PROVIDER)
                }
                if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                    add(LocationManager.NETWORK_PROVIDER)
                }
            }
            for (provider in providersToBind) {
                runCatching {
                    lm.requestLocationUpdates(
                        provider,
                        2000L,
                        0f,
                        listener,
                        Looper.getMainLooper(),
                    )
                    running = true
                }
            }
            if (running) {
                NavigationBus.log("Location tracker started (${providersToBind.joinToString()})")
            }
        }.onFailure {
            NavigationBus.log("GPS tracker start failed: ${it.message}")
        }
    }

    fun stop() {
        if (!running) return
        running = false
        lastFix = null
        lastReportedSpeed = null
        runCatching { lm?.removeUpdates(listener) }
        NavigationBus.log("GPS speed & OSM tracker stopped")
    }
}
