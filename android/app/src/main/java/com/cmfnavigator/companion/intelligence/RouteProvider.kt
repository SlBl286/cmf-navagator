package com.cmfnavigator.companion.intelligence

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class RoutePlan(
    val destinationLabel: String,
    val destination: LatLon,
    val polyline: List<LatLon>,
    val distanceMeters: Int,
    val durationSeconds: Int,
)

/**
 * Free, zero-API-key route polyline fetcher using OSRM (`router.project-osrm.org`)
 * and Nominatim geocoding (`nominatim.openstreetmap.org`), plus Google Maps Share URL parsing.
 */
object RouteProvider {

    /**
     * Fetches a road-snapped driving/motorbike route polyline from `(fromLat, fromLon)`
     * to a free-text destination or Google Maps shared link/coordinates.
     */
    suspend fun fetchRouteToQuery(
        fromLat: Double,
        fromLon: Double,
        rawQuery: String,
    ): RoutePlan? = withContext(Dispatchers.IO) {
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty()) return@withContext null

        val resolved = resolveDestination(trimmed) ?: return@withContext null
        val (label, dest) = resolved
        fetchOsrmRoute(fromLat, fromLon, dest.lat, dest.lon, label)
    }

    suspend fun fetchOsrmRoute(
        fromLat: Double,
        fromLon: Double,
        toLat: Double,
        toLon: Double,
        destinationLabel: String,
    ): RoutePlan? = withContext(Dispatchers.IO) {
        val urlStr =
            "https://router.project-osrm.org/route/v1/driving/$fromLon,$fromLat;$toLon,$toLat" +
                "?overview=full&geometries=geojson"
        val json = httpGetString(urlStr) ?: return@withContext null
        parseOsrmGeoJson(json, destinationLabel, LatLon(toLat, toLon))
    }

    fun parseOsrmGeoJson(
        jsonText: String,
        destinationLabel: String,
        destination: LatLon,
    ): RoutePlan? {
        return try {
            val root = JSONObject(jsonText)
            if (root.optString("code") != "Ok") return null
            val routes = root.optJSONArray("routes") ?: return null
            if (routes.length() == 0) return null
            val r0 = routes.getJSONObject(0)
            val dist = r0.optDouble("distance", 0.0).toInt()
            val dur = r0.optDouble("duration", 0.0).toInt()
            val coords = r0.getJSONObject("geometry").getJSONArray("coordinates")
            val pts = ArrayList<LatLon>(coords.length())
            for (i in 0 until coords.length()) {
                val c = coords.getJSONArray(i)
                pts.add(LatLon(lat = c.getDouble(1), lon = c.getDouble(0)))
            }
            if (pts.size < 2) return null
            RoutePlan(destinationLabel, destination, pts, dist, dur)
        } catch (_: Exception) {
            null
        }
    }

    private fun resolveDestination(text: String): Pair<String, LatLon>? {
        // 1. Direct coordinates in text or Google Maps URL (e.g. `@21.0285,105.8542` or `q=21.0285,105.8542`)
        extractCoords(text)?.let { coords ->
            val label = extractPlaceNameFromShare(text) ?: "%.4f, %.4f".format(coords.lat, coords.lon)
            return label to coords
        }

        // 2. Short Google Maps share link (https://maps.app.goo.gl/...) -> follow redirect to get `@lat,lon`
        val urlMatch = Regex("""https?://\S+""").find(text)?.value
        if (urlMatch != null) {
            val expanded = followRedirect(urlMatch)
            if (expanded != null) {
                extractCoords(expanded)?.let { coords ->
                    val label = extractPlaceNameFromShare(text)
                        ?: extractPlaceNameFromShare(expanded)
                        ?: "Điểm đến"
                    return label to coords
                }
            }
        }

        // 3. Free-text Vietnamese place search via Nominatim (biased toward Vietnam)
        val cleanQuery = extractPlaceNameFromShare(text) ?: text
        return geocodeNominatim(cleanQuery)
    }

    fun extractCoords(text: String): LatLon? {
        val patterns = listOf(
            Regex("""@(-?\d+\.\d+),(-?\d+\.\d+)"""),
            Regex("""[?&](?:q|query|ll|daddr)=(-?\d+\.\d+),(-?\d+\.\d+)"""),
            Regex("""geo:(-?\d+\.\d+),(-?\d+\.\d+)"""),
            Regex("""^\s*(-?\d+\.\d+)\s*,\s*(-?\d+\.\d+)\s*$"""),
        )
        for (p in patterns) {
            val m = p.find(text) ?: continue
            val lat = m.groupValues[1].toDoubleOrNull() ?: continue
            val lon = m.groupValues[2].toDoubleOrNull() ?: continue
            if (lat in -90.0..90.0 && lon in -180.0..180.0) {
                return LatLon(lat, lon)
            }
        }
        return null
    }

    private fun extractPlaceNameFromShare(text: String): String? {
        // Google Maps Share text often looks like: "Hồ Hoàn Kiếm\nhttps://maps.app.goo.gl/..."
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("http") }
        return lines.firstOrNull()?.take(60)
    }

    private fun geocodeNominatim(query: String): Pair<String, LatLon>? {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val urlStr = "https://nominatim.openstreetmap.org/search?q=$encoded&format=json&limit=1&countrycodes=vn"
        val body = httpGetString(urlStr) ?: return null
        return try {
            val arr = JSONArray(body)
            if (arr.length() == 0) return null
            val obj = arr.getJSONObject(0)
            val lat = obj.getString("lat").toDouble()
            val lon = obj.getString("lon").toDouble()
            val name = obj.optString("name").ifBlank {
                obj.optString("display_name").substringBefore(",")
            }.ifBlank { query }
            name to LatLon(lat, lon)
        } catch (_: Exception) {
            null
        }
    }

    private fun followRedirect(urlStr: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 5000
                readTimeout = 5000
                setRequestProperty("User-Agent", "CMFNavigator/1.0 (Android)")
            }
            conn.responseCode
            conn.url.toString()
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun httpGetString(urlStr: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6000
                readTimeout = 8000
                setRequestProperty("User-Agent", "CMFNavigator/1.0 (Android)")
            }
            if (conn.responseCode !in 200..299) return null
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
