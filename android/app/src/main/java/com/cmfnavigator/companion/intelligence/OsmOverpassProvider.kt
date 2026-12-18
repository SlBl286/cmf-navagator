package com.cmfnavigator.companion.intelligence

import com.cmfnavigator.companion.protocol.MapSegment
import com.cmfnavigator.companion.protocol.RoadSign
import com.cmfnavigator.companion.service.NavigationBus
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.abs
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
            lastFetchAtMs = now2

            runCatching {
                val query = buildOverpassQuery(lat, lon)
                val body = fetcher(query)
                val parsed = parseOverpassJsonFull(body)
                cachedSpeedWays = parsed.speedWays
                cachedRoadPolylines = parsed.roadPolylines
                cachedStyledRoads = parsed.styledRoads
                cachedPois = parsed.pois
                cachedCenter = GeoPoint(lat, lon)
                NavigationBus.log(
                    "OSM cached: ${parsed.roadPolylines.size} roads, ${parsed.speedWays.size} speed, ${parsed.pois.size} POIs"
                )
            }.onFailure {
                NavigationBus.log("OSM fetch skipped: ${it.message}")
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
        private const val REFRESH_DISTANCE_M = 750.0
        private const val MIN_FETCH_INTERVAL_MS = 25_000L
        private const val BBOX_DELTA_DEG = 0.0135 // ~1.5 km radius around GPS
        private const val OVERPASS_URL = "https://overpass-api.de/api/interpreter"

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
            val conn = (URL(OVERPASS_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8000
                readTimeout = 10000
                doOutput = true
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                setRequestProperty("User-Agent", "CMF-Navigator/0.1 (Android)")
            }
            try {
                val payload = "data=" + URLEncoder.encode(query, "UTF-8")
                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                if (code !in 200..299) {
                    throw IllegalStateException("HTTP $code")
                }
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } finally {
                conn.disconnect()
            }
        }
    }
}
