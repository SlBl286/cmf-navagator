package com.cmfnavigator.companion.intelligence

import com.cmfnavigator.companion.protocol.Maneuver
import com.cmfnavigator.companion.protocol.MapSegment
import com.cmfnavigator.companion.protocol.NavProtocol
import com.cmfnavigator.companion.protocol.RoadSign
import com.cmfnavigator.companion.service.NavigationBus
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class StyledRoad(
    val tier: Int, // 2=motorway/trunk/primary, 1=secondary/tertiary, 0=residential/unclassified
    val points: List<GeoPoint>,
)

/**
 * Free, zero-API-key Vietnam Road Intelligence & Vector Mini-Map backed by OpenStreetMap Overpass API.
 * Caches a ~1.5 km tile around the user's GPS position and only refreshes when moving > 750 m.
 */
class OsmOverpassProvider(
    private val fetcher: suspend (String) -> String = ::defaultHttpFetch,
) {
    private val fetchMutex = Mutex()

    @Volatile private var cachedCenter: GeoPoint? = null
    @Volatile private var cachedSpeedWays: List<SpeedWay> = emptyList()
    @Volatile private var cachedRoadPolylines: List<List<GeoPoint>> = emptyList()
    @Volatile private var cachedStyledRoads: List<StyledRoad> = emptyList()
    @Volatile private var cachedPois: List<RoadPoi> = emptyList()
    @Volatile private var lastFetchAtMs: Long = 0L

    fun getCachedStyledRoads(): List<StyledRoad> = cachedStyledRoads

    suspend fun evaluate(
        lat: Double,
        lon: Double,
        bearingDeg: Float?,
    ): RoadIntelSnapshot {
        refreshCacheIfNeeded(lat, lon)
        return evaluateCached(lat, lon, bearingDeg)
    }

    /**
     * Extracts up to 80 typed vector segments (`[-120..120]` mapped 2x -> native 466x466 OLED):
     * - Up to 56 OSM roads prioritized by road hierarchy (primary -> secondary -> residential)
     * - Up to 24 active Google Blue route segments (real OSRM polyline or road-aligned maneuver guide).
     * When [bearingDeg] is null (stationary indoors) and [headingUp] is true, snaps heading to the nearest road!
     */
    fun extractStyledVectorMap(
        lat: Double,
        lon: Double,
        bearingDeg: Float?,
        headingUp: Boolean = true,
        radiusMeters: Double = 320.0,
        routePolyline: List<LatLon> = emptyList(),
        maneuver: Maneuver = Maneuver.NONE,
        distanceMeters: Int = 0,
        showRouteLine: Boolean = true,
        roads: List<StyledRoad> = cachedStyledRoads,
    ): List<MapSegment> {
        val metersPerLat = 111_320.0
        val metersPerLon = 111_320.0 * cos(Math.toRadians(lat)).coerceAtLeast(0.1)

        // Snap heading to nearest road if stationary indoors and headingUp is enabled
        val effectiveHeadingDeg = if (!headingUp) {
            0.0
        } else {
            bearingDeg?.toDouble() ?: snapHeadingToNearestRoad(lat, lon, roads, metersPerLat, metersPerLon)
        }
        val headingRad = Math.toRadians(effectiveHeadingDeg)
        val cosH = cos(headingRad)
        val sinH = sin(headingRad)

        fun project(pLat: Double, pLon: Double): Pair<Int, Int> {
            val e = (pLon - lon) * metersPerLon
            val n = (pLat - lat) * metersPerLat
            val sx = ((e * cosH - n * sinH) / radiusMeters * 116.0).roundToInt()
            val sy = (-(e * sinH + n * cosH) / radiusMeters * 116.0).roundToInt()
            return sx to sy
        }

        val roadCandidates = ArrayList<Pair<Double, MapSegment>>()
        val maxLatDiff = (radiusMeters * 1.45) / metersPerLat
        val maxLonDiff = (radiusMeters * 1.45) / metersPerLon

        for (road in roads) {
            val pts = road.points
            for (i in 0 until pts.size - 1) {
                val p0 = pts[i]
                val p1 = pts[i + 1]
                if (abs(p0.lat - lat) > maxLatDiff && abs(p1.lat - lat) > maxLatDiff) continue
                if (abs(p0.lon - lon) > maxLonDiff && abs(p1.lon - lon) > maxLonDiff) continue

                val (sx0, sy0) = project(p0.lat, p0.lon)
                val (sx1, sy1) = project(p1.lat, p1.lon)
                if ((sx0 < -122 && sx1 < -122) || (sx0 > 122 && sx1 > 122)) continue
                if ((sy0 < -122 && sy1 < -122) || (sy0 > 122 && sy1 > 122)) continue
                if (sx0 == sx1 && sy0 == sy1) continue

                val midE = ((p0.lon + p1.lon) * 0.5 - lon) * metersPerLon
                val midN = ((p0.lat + p1.lat) * 0.5 - lat) * metersPerLat
                val distSq = midE * midE + midN * midN
                // Prioritize primary/secondary highways so major arterials are never dropped
                val priorityScore = distSq - road.tier * 25_000.0
                roadCandidates += priorityScore to MapSegment(
                    x0 = sx0.coerceIn(-120, 120),
                    y0 = sy0.coerceIn(-120, 120),
                    x1 = sx1.coerceIn(-120, 120),
                    y1 = sy1.coerceIn(-120, 120),
                    kind = road.tier.coerceIn(0, 2),
                )
            }
        }

        val result = ArrayList<MapSegment>(80)
        roadCandidates.sortBy { it.first }
        for (i in 0 until roadCandidates.size.coerceAtMost(56)) {
            result += roadCandidates[i].second
        }

        if (showRouteLine) {
            if (routePolyline.size >= 2) {
                var addedRoute = 0
                for (i in 0 until routePolyline.size - 1) {
                    if (addedRoute >= 24) break
                    val p0 = routePolyline[i]
                    val p1 = routePolyline[i + 1]
                    if (abs(p0.lat - lat) > maxLatDiff && abs(p1.lat - lat) > maxLatDiff) continue
                    if (abs(p0.lon - lon) > maxLonDiff && abs(p1.lon - lon) > maxLonDiff) continue
                    val (sx0, sy0) = project(p0.lat, p0.lon)
                    val (sx1, sy1) = project(p1.lat, p1.lon)
                    if ((sx0 < -122 && sx1 < -122) || (sx0 > 122 && sx1 > 122)) continue
                    if ((sy0 < -122 && sy1 < -122) || (sy0 > 122 && sy1 > 122)) continue
                    if (sx0 == sx1 && sy0 == sy1) continue
                    result += MapSegment(
                        x0 = sx0.coerceIn(-120, 120),
                        y0 = sy0.coerceIn(-120, 120),
                        x1 = sx1.coerceIn(-120, 120),
                        y1 = sy1.coerceIn(-120, 120),
                        kind = NavProtocol.SEG_ROUTE,
                    )
                    addedRoute++
                }
            } else if (maneuver != Maneuver.NONE && maneuver != Maneuver.ARRIVE) {
                val turnPx = ((distanceMeters / radiusMeters) * 116.0).roundToInt().coerceIn(22, 74)
                val turnY = -turnPx
                result += MapSegment(0, 0, 0, turnY, NavProtocol.SEG_ROUTE)
                val (ex, ey) = when (maneuver) {
                    Maneuver.LEFT -> -56 to turnY
                    Maneuver.SLIGHT_LEFT, Maneuver.KEEP_LEFT -> -36 to (turnY - 40)
                    Maneuver.SHARP_LEFT -> -42 to (turnY + 34)
                    Maneuver.RIGHT -> 56 to turnY
                    Maneuver.SLIGHT_RIGHT, Maneuver.KEEP_RIGHT -> 36 to (turnY - 40)
                    Maneuver.SHARP_RIGHT -> 42 to (turnY + 34)
                    Maneuver.UTURN_LEFT -> {
                        result += MapSegment(0, turnY, -20, turnY, NavProtocol.SEG_ROUTE)
                        -20 to (turnY + 46)
                    }
                    Maneuver.UTURN_RIGHT -> {
                        result += MapSegment(0, turnY, 20, turnY, NavProtocol.SEG_ROUTE)
                        20 to (turnY + 46)
                    }
                    else -> 0 to (turnY - 44)
                }
                val sx = when (maneuver) {
                    Maneuver.UTURN_LEFT -> -20
                    Maneuver.UTURN_RIGHT -> 20
                    else -> 0
                }
                result += MapSegment(sx, turnY, ex.coerceIn(-120, 120), ey.coerceIn(-120, 120), NavProtocol.SEG_ROUTE)
            }
        }

        return result
    }

    private fun snapHeadingToNearestRoad(
        lat: Double,
        lon: Double,
        roads: List<StyledRoad>,
        metersPerLat: Double,
        metersPerLon: Double,
    ): Double {
        var bestDistSq = 60.0 * 60.0
        var bestBearing = 0.0
        for (road in roads) {
            val pts = road.points
            for (i in 0 until pts.size - 1) {
                val p0 = pts[i]
                val p1 = pts[i + 1]
                val midE = ((p0.lon + p1.lon) * 0.5 - lon) * metersPerLon
                val midN = ((p0.lat + p1.lat) * 0.5 - lat) * metersPerLat
                val dSq = midE * midE + midN * midN
                if (dSq < bestDistSq) {
                    val dE = (p1.lon - p0.lon) * metersPerLon
                    val dN = (p1.lat - p0.lat) * metersPerLat
                    if (dE * dE + dN * dN > 4.0) {
                        bestDistSq = dSq
                        bestBearing = (Math.toDegrees(atan2(dE, dN)) + 360.0) % 360.0
                    }
                }
            }
        }
        return bestBearing
    }

    /**
     * Extracts up to [maxSegs] nearby road segments within [radiusMeters] of `(lat, lon)`,
     * projected to normalized `[-100..100]` screen coordinates rotated heading-up.
     */
    fun extractMapSegments(
        lat: Double,
        lon: Double,
        bearingDeg: Float?,
        radiusMeters: Double = 250.0,
        maxSegs: Int = 24,
        polylines: List<List<GeoPoint>> = cachedRoadPolylines,
    ): List<MapSegment> {
        if (polylines.isEmpty()) return emptyList()

        val metersPerLat = 111_320.0
        val metersPerLon = 111_320.0 * cos(Math.toRadians(lat)).coerceAtLeast(0.1)
        val headingRad = Math.toRadians((bearingDeg ?: 0f).toDouble())
        val cosH = cos(headingRad)
        val sinH = sin(headingRad)

        val candidates = ArrayList<Pair<Double, MapSegment>>()
        val maxLatDiff = (radiusMeters * 1.4) / metersPerLat
        val maxLonDiff = (radiusMeters * 1.4) / metersPerLon

        for (line in polylines) {
            for (i in 0 until line.size - 1) {
                val p0 = line[i]
                val p1 = line[i + 1]
                if (abs(p0.lat - lat) > maxLatDiff && abs(p1.lat - lat) > maxLatDiff) continue
                if (abs(p0.lon - lon) > maxLonDiff && abs(p1.lon - lon) > maxLonDiff) continue

                // East/North offsets in meters relative to rider
                val e0 = (p0.lon - lon) * metersPerLon
                val n0 = (p0.lat - lat) * metersPerLat
                val e1 = (p1.lon - lon) * metersPerLon
                val n1 = (p1.lat - lat) * metersPerLat

                // Rotate by -heading so rider heading points UP (-Y on watch screen)
                val sx0 = ((e0 * cosH - n0 * sinH) / radiusMeters * 100.0).roundToInt()
                val sy0 = (-(e0 * sinH + n0 * cosH) / radiusMeters * 100.0).roundToInt()
                val sx1 = ((e1 * cosH - n1 * sinH) / radiusMeters * 100.0).roundToInt()
                val sy1 = (-(e1 * sinH + n1 * cosH) / radiusMeters * 100.0).roundToInt()

                if ((sx0 < -105 && sx1 < -105) || (sx0 > 105 && sx1 > 105)) continue
                if ((sy0 < -105 && sy1 < -105) || (sy0 > 105 && sy1 > 105)) continue
                if (sx0 == sx1 && sy0 == sy1) continue

                val midDistSq = ((e0 + e1) * 0.5).let { it * it } + ((n0 + n1) * 0.5).let { it * it }
                candidates += midDistSq to MapSegment(
                    x0 = sx0.coerceIn(-100, 100),
                    y0 = sy0.coerceIn(-100, 100),
                    x1 = sx1.coerceIn(-100, 100),
                    y1 = sy1.coerceIn(-100, 100),
                )
            }
        }

        if (candidates.isEmpty()) return emptyList()
        candidates.sortBy { it.first }
        return candidates.take(maxSegs).map { it.second }
    }

    /** Pure evaluation against currently cached OSM ways/POIs (used in unit tests too). */
    internal fun evaluateCached(
        lat: Double,
        lon: Double,
        bearingDeg: Float?,
        ways: List<SpeedWay> = cachedSpeedWays,
        pois: List<RoadPoi> = cachedPois,
    ): RoadIntelSnapshot {
        // Fast bounding-box pre-filter (~50 m for speed ways, ~400 m for POIs)
        var bestWayDist = 45.0
        var speedLimit: Int? = null
        for (way in ways) {
            if (way.nodes.none { abs(it.lat - lat) < 0.001 && abs(it.lon - lon) < 0.001 }) continue
            val d = GeoMath.minDistanceToWayMeters(lat, lon, way.nodes)
            if (d < bestWayDist) {
                bestWayDist = d
                speedLimit = way.speedLimitKmh
            }
        }

        var bestTrafficLightM: Int? = null
        var bestSignDist = 300.0
        var bestSign = RoadSign.NONE

        for (poi in pois) {
            if (abs(poi.lat - lat) > 0.0036 || abs(poi.lon - lon) > 0.0040) continue
            val dist = GeoMath.distanceMeters(lat, lon, poi.lat, poi.lon)
            if (dist < 15.0 || dist > 350.0) continue

            if (bearingDeg != null) {
                val bearingToPoi = GeoMath.bearingDegrees(lat, lon, poi.lat, poi.lon)
                if (GeoMath.angleDiffDegrees(bearingDeg.toDouble(), bearingToPoi) > 55.0) {
                    continue
                }
            }

            if (poi.isTrafficLight) {
                val dm = dist.toInt()
                if (bestTrafficLightM == null || dm < bestTrafficLightM) {
                    bestTrafficLightM = dm
                }
            }
            if (poi.roadSign != RoadSign.NONE && dist < bestSignDist) {
                bestSignDist = dist
                bestSign = poi.roadSign
            }
        }

        return RoadIntelSnapshot(
            speedLimitKmh = speedLimit,
            trafficLightMeters = bestTrafficLightM,
            roadSign = bestSign,
        )
    }

    private suspend fun refreshCacheIfNeeded(lat: Double, lon: Double) {
        val center = cachedCenter
        val now = System.currentTimeMillis()
        if (center != null) {
            val moved = GeoMath.distanceMeters(center.lat, center.lon, lat, lon)
            if (moved < REFRESH_DISTANCE_M) return
        }
        if (now - lastFetchAtMs < MIN_FETCH_INTERVAL_MS) return

        fetchMutex.withLock {
            val recheck = cachedCenter
            val now2 = System.currentTimeMillis()
            if (recheck != null && GeoMath.distanceMeters(recheck.lat, recheck.lon, lat, lon) < REFRESH_DISTANCE_M) {
                return
            }
            if (now2 - lastFetchAtMs < MIN_FETCH_INTERVAL_MS) return

            val query = buildOverpassQuery(lat, lon)
            val result = runCatching {
                val body = fetcher(query)
                val parsed = parseOverpassJsonFull(body)
                if (parsed.roadPolylines.isEmpty() && parsed.pois.isEmpty()) {
                    throw IllegalStateException("Empty OSM tile")
                }
                parsed
            }
            result.onSuccess { parsed ->
                lastFetchAtMs = now2
                cachedSpeedWays = parsed.speedWays
                cachedRoadPolylines = parsed.roadPolylines
                cachedStyledRoads = parsed.styledRoads
                cachedPois = parsed.pois
                cachedCenter = GeoPoint(lat, lon)
                NavigationBus.log(
                    "OSM cached: ${parsed.roadPolylines.size} roads, ${parsed.speedWays.size} speed, ${parsed.pois.size} POIs"
                )
            }.onFailure {
                // Retry quickly (5s) after a mirror failure instead of waiting 25s
                lastFetchAtMs = now2 - MIN_FETCH_INTERVAL_MS + 5_000L
                NavigationBus.log("OSM fetch error: ${it.message}")
            }
        }
    }

    data class ParsedTile(
        val speedWays: List<SpeedWay>,
        val roadPolylines: List<List<GeoPoint>>,
        val styledRoads: List<StyledRoad> = emptyList(),
        val pois: List<RoadPoi>,
    )

    companion object {
        private const val REFRESH_DISTANCE_M = 600.0
        private const val MIN_FETCH_INTERVAL_MS = 25_000L
        private const val BBOX_DELTA_DEG = 0.009 // ~1.0 km radius (fast & reliable in dense VN cities)
        private val OVERPASS_MIRRORS = listOf(
            "https://maps.mail.ru/osm/tools/overpass/api/interpreter",
            "https://overpass-api.de/api/interpreter",
            "https://overpass.kumi.systems/api/interpreter",
        )

        fun buildOverpassQuery(lat: Double, lon: Double): String {
            val s = "%.5f".format(java.util.Locale.US, lat - BBOX_DELTA_DEG)
            val w = "%.5f".format(java.util.Locale.US, lon - BBOX_DELTA_DEG)
            val n = "%.5f".format(java.util.Locale.US, lat + BBOX_DELTA_DEG)
            val e = "%.5f".format(java.util.Locale.US, lon + BBOX_DELTA_DEG)
            return """
                [out:json][timeout:10];
                (
                  way["highway"~"^(motorway|trunk|primary|secondary|tertiary|unclassified|residential|motorway_link|trunk_link|primary_link)$"]($s,$w,$n,$e);
                  node["highway"="traffic_signals"]($s,$w,$n,$e);
                  node["highway"="speed_camera"]($s,$w,$n,$e);
                  node["railway"="level_crossing"]($s,$w,$n,$e);
                  node["amenity"="school"]($s,$w,$n,$e);
                );
                out body geom;
            """.trimIndent()
        }

        fun parseOverpassJson(jsonStr: String): Pair<List<SpeedWay>, List<RoadPoi>> {
            val full = parseOverpassJsonFull(jsonStr)
            return full.speedWays to full.pois
        }

        fun parseOverpassJsonFull(jsonStr: String): ParsedTile {
            val root = JSONObject(jsonStr)
            val elements = root.optJSONArray("elements")
                ?: return ParsedTile(emptyList(), emptyList(), emptyList(), emptyList())
            val speedWays = mutableListOf<SpeedWay>()
            val roadPolylines = mutableListOf<List<GeoPoint>>()
            val styledRoads = mutableListOf<StyledRoad>()
            val pois = mutableListOf<RoadPoi>()

            for (i in 0 until elements.length()) {
                val el = elements.optJSONObject(i) ?: continue
                val type = el.optString("type")
                val tags = el.optJSONObject("tags") ?: continue

                if (type == "way") {
                    val geom = el.optJSONArray("geometry") ?: continue
                    val pts = ArrayList<GeoPoint>(geom.length())
                    for (j in 0 until geom.length()) {
                        val pt = geom.optJSONObject(j) ?: continue
                        pts += GeoPoint(pt.optDouble("lat"), pt.optDouble("lon"))
                    }
                    if (pts.size >= 2) {
                        roadPolylines += pts
                        val hw = tags.optString("highway")
                        val tier = when {
                            hw.startsWith("motorway") || hw.startsWith("trunk") || hw.startsWith("primary") -> 2
                            hw == "secondary" || hw == "tertiary" -> 1
                            else -> 0
                        }
                        styledRoads += StyledRoad(tier, pts)
                    }
                    val speed = parseMaxSpeedKmh(tags.optString("maxspeed"))
                    if (speed != null && pts.isNotEmpty()) {
                        speedWays += SpeedWay(speedLimitKmh = speed, nodes = pts)
                    }
                } else if (type == "node") {
                    val lat = el.optDouble("lat", Double.NaN)
                    val lon = el.optDouble("lon", Double.NaN)
                    if (lat.isNaN() || lon.isNaN()) continue
                    val hw = tags.optString("highway")
                    val rail = tags.optString("railway")
                    val amenity = tags.optString("amenity")

                    when {
                        hw == "traffic_signals" -> pois += RoadPoi(lat, lon, isTrafficLight = true)
                        hw == "speed_camera" -> pois += RoadPoi(lat, lon, roadSign = RoadSign.SPEED_CAMERA)
                        rail == "level_crossing" -> pois += RoadPoi(lat, lon, roadSign = RoadSign.RAILWAY_CROSSING)
                        amenity == "school" -> pois += RoadPoi(lat, lon, roadSign = RoadSign.SCHOOL_ZONE)
                    }
                }
            }
            return ParsedTile(speedWays, roadPolylines, styledRoads, pois)
        }

        fun parseMaxSpeedKmh(raw: String?): Int? {
            if (raw.isNullOrBlank()) return null
            val trimmed = raw.trim().lowercase()
            val m = Regex("""(\d+)""").find(trimmed) ?: return null
            val num = m.groupValues[1].toIntOrNull() ?: return null
            val kmh = if (trimmed.contains("mph")) (num * 1.60934).toInt() else num
            return kmh.takeIf { it in 10..150 }
        }

        private suspend fun defaultHttpFetch(query: String): String = withContext(Dispatchers.IO) {
            val payload = ("data=" + URLEncoder.encode(query, "UTF-8")).toByteArray(Charsets.UTF_8)
            var lastErr: Exception? = null
            for (mirror in OVERPASS_MIRRORS) {
                try {
                    val conn = (URL(mirror).openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 7000
                        readTimeout = 10000
                        doOutput = true
                        setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                        setRequestProperty("Accept", "application/json")
                        setRequestProperty("User-Agent", "CMF-Navigator/0.1 (Android)")
                    }
                    try {
                        conn.outputStream.use { it.write(payload) }
                        val code = conn.responseCode
                        if (code !in 200..299) {
                            throw IllegalStateException("HTTP $code")
                        }
                        val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                        if (text.contains("\"elements\"") && text.length > 800) {
                            return@withContext text
                        }
                        throw IllegalStateException("Empty mirror response (${text.length}B)")
                    } finally {
                        conn.disconnect()
                    }
                } catch (e: Exception) {
                    lastErr = e
                }
            }
            throw lastErr ?: IllegalStateException("All Overpass mirrors failed")
        }
    }
}
