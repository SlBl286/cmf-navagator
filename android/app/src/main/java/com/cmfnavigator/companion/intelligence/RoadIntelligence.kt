package com.cmfnavigator.companion.intelligence

import com.cmfnavigator.companion.protocol.RoadSign
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class GeoPoint(val lat: Double, val lon: Double)

data class SpeedWay(
    val speedLimitKmh: Int,
    val nodes: List<GeoPoint>,
)

data class RoadPoi(
    val lat: Double,
    val lon: Double,
    val isTrafficLight: Boolean = false,
    val roadSign: RoadSign = RoadSign.NONE,
)

data class RoadIntelSnapshot(
    val speedLimitKmh: Int? = null,
    val trafficLightMeters: Int? = null,
    val roadSign: RoadSign = RoadSign.NONE,
)

object GeoMath {
    private const val EARTH_RADIUS_M = 6_371_000.0

    fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            sin(dLon / 2) * sin(dLon / 2)
        return 2 * EARTH_RADIUS_M * atan2(sqrt(a), sqrt(1 - a))
    }

    /** Compass bearing in degrees [0, 360) from point 1 to point 2. */
    fun bearingDegrees(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val phi1 = Math.toRadians(lat1)
        val phi2 = Math.toRadians(lat2)
        val dLon = Math.toRadians(lon2 - lon1)
        val y = sin(dLon) * cos(phi2)
        val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLon)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    /** Smallest angular difference between two compass headings [0, 180]. */
    fun angleDiffDegrees(a: Double, b: Double): Double {
        val d = abs(a - b) % 360.0
        return if (d > 180.0) 360.0 - d else d
    }

    /** Minimum distance in meters from `(lat, lon)` to any node of a polyline. */
    fun minDistanceToWayMeters(lat: Double, lon: Double, nodes: List<GeoPoint>): Double {
        var best = Double.MAX_VALUE
        for (n in nodes) {
            val d = distanceMeters(lat, lon, n.lat, n.lon)
            if (d < best) best = d
        }
        return best
    }
}
