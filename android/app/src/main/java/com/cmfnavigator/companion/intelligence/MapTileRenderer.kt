package com.cmfnavigator.companion.intelligence

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.cmfnavigator.companion.protocol.Maneuver
import com.cmfnavigator.companion.protocol.NavProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tan

data class LatLon(val lat: Double, val lon: Double)

/**
 * Fetches CartoDB Voyager (no-labels) / OpenStreetMap tiles around the rider at Z15
 * (~675m across so intersections, blocks, parks & lakes are clearly visible),
 * rotates heading-up around `(lat, lon)`, remaps colors into the 16-color Google Maps
 * Night Mode palette, overlays the blue active route polyline (real OSRM route or
 * maneuver-based guide fallback), and compresses to <=4096-byte RLE for CMF Watch Pro 2.
 */
class MapTileRenderer {

    private val tileCache = object : LinkedHashMap<Long, IntArray>(48, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, IntArray>?): Boolean {
            return size > MAX_CACHED_TILES
        }
    }

    /**
     * Renders a heading-up 152x152 16-color RLE frame centered on `(lat, lon)` at zoom 15.
     * Draws [routePolyline] in Google Maps blue (`PALETTE[10]`) if provided, otherwise falls
     * back to a maneuver-based guide line from [maneuver] + [distanceMeters].
     */
    suspend fun renderTileRle(
        lat: Double,
        lon: Double,
        bearingDeg: Float,
        routePolyline: List<LatLon> = emptyList(),
        maneuver: Maneuver = Maneuver.NONE,
        distanceMeters: Int = 0,
        zoom: Int = ZOOM,
        style: MapStyle = MapStyle.NIGHT,
        showRouteLine: Boolean = true,
        styledRoads: List<StyledRoad> = emptyList(),
        source: MapSource = MapSource.ARCGIS_DARK,
    ): ByteArray? = withContext(Dispatchers.IO) {
        val z = zoom.coerceIn(14, 16)
        val (tx, ty) = latLonToTile(lat, lon, z)
        val baseTx = floor(tx - 0.5).toInt()
        val baseTy = floor(ty - 0.5).toInt()

        val tiles = arrayOfNulls<IntArray>(4)
        var fetchedAny = false
        for (dy in 0..1) {
            for (dx in 0..1) {
                val px = fetchTilePixels(source, z, baseTx + dx, baseTy + dy)
                if (px != null) {
                    tiles[dy * 2 + dx] = px
                    fetchedAny = true
                }
            }
        }
        if (!fetchedAny && styledRoads.isEmpty()) return@withContext null

        val cx = (tx - baseTx) * TILE_PX
        val cy = (ty - baseTy) * TILE_PX
        val rad = bearingDeg.toDouble() * PI / 180.0
        val cosA = cos(rad)
        val sinA = sin(rad)

        val indices = ByteArray(OUT_SIZE * OUT_SIZE)
        val half = OUT_SIZE / 2
        val radiusSq = half * half
        val hasVectorRoads = styledRoads.isNotEmpty()

        if (fetchedAny) {
            for (oy in 0 until OUT_SIZE) {
                val dy = oy - half
                val rowOff = oy * OUT_SIZE
                for (ox in 0 until OUT_SIZE) {
                    val dx = ox - half
                    if (dx * dx + dy * dy > radiusSq) {
                        indices[rowOff + ox] = 0
                        continue
                    }
                    val sx = (cx + dx * cosA - dy * sinA).toInt()
                    val sy = (cy + dx * sinA + dy * cosA).toInt()
                    if (sx < 0 || sx >= TILE_PX * 2 || sy < 0 || sy >= TILE_PX * 2) {
                        indices[rowOff + ox] = 0
                        continue
                    }
                    val tIdx = (sy / TILE_PX) * 2 + (sx / TILE_PX)
                    val tile = tiles[tIdx]
                    if (tile == null) {
                        indices[rowOff + ox] = 0
                    } else {
                        val argb = tile[(sy % TILE_PX) * TILE_PX + (sx % TILE_PX)]
                        val c = remapTilePixel(argb, source, style)
                        // When crisp OSM vector roads are available on daylight sources, keep water/parks clean
                        indices[rowOff + ox] = if (hasVectorRoads && source != MapSource.ARCGIS_DARK && c != 2 && c != 3) {
                            0
                        } else {
                            c.toByte()
                        }
                    }
                }
            }
            // Dilate raster roads by 1px when not overlaid by vector roads
            if (!hasVectorRoads) {
                dilateRoads(indices)
            }
        }

        // Draw razor-sharp unbroken vector roads from OSM Overpass cache (minor -> secondary -> primary)
        if (hasVectorRoads) {
            drawStyledVectorRoads(indices, styledRoads, tx, ty, cosA, sinA, z, style)
        }

        // Overlay Google Maps blue route line!
        if (showRouteLine) {
            if (routePolyline.size >= 2) {
                drawGeoRoutePolyline(indices, routePolyline, tx, ty, cosA, sinA, z)
            } else if (maneuver != Maneuver.NONE && maneuver != Maneuver.ARRIVE) {
                drawManeuverGuideLine(indices, maneuver, distanceMeters, lat, z)
            }
        }

        // Mask corners outside circular bezel so RLE stays tiny
        maskOutsideCircle(indices)

        var rle = encodeRle(indices)
        if (rle.size > NavProtocol.MAP_TILE_MAX_RLE_BYTES) {
            for (i in indices.indices) {
                val c = indices[i].toInt() and 0xFF
                if (c == 1 || c == 4) indices[i] = 0
            }
            rle = encodeRle(indices)
        }
        if (rle.size > NavProtocol.MAP_TILE_MAX_RLE_BYTES) {
            for (i in 0 until indices.size step 2) {
                indices[i + 1] = indices[i]
            }
            rle = encodeRle(indices)
        }
        if (rle.size > NavProtocol.MAP_TILE_MAX_RLE_BYTES) null else rle
    }

    private fun fetchTilePixels(source: MapSource, z: Int, x: Int, y: Int): IntArray? {
        val n = 1 shl z
        val wx = ((x % n) + n) % n
        if (y < 0 || y >= n) return null
        val key = (source.ordinal.toLong() shl 56) or (z.toLong() shl 44) or (wx.toLong() shl 22) or y.toLong()
        synchronized(tileCache) {
            tileCache[key]?.let { return it }
        }

        val arcgisUrl = "https://server.arcgisonline.com/ArcGIS/rest/services/Canvas/World_Dark_Gray_Base/MapServer/tile/$z/$y/$wx"
        val gmapsUrl = "https://mt1.google.com/vt/lyrs=m&hl=vi&x=$wx&y=$y&z=$z"
        val osmUrl = "https://tile.openstreetmap.org/$z/$wx/$y.png"

        val urls = when (source) {
            MapSource.ARCGIS_DARK -> arrayOf(arcgisUrl, gmapsUrl, osmUrl)
            MapSource.GOOGLE_MAPS -> arrayOf(gmapsUrl, arcgisUrl, osmUrl)
            MapSource.OSM -> arrayOf(osmUrl, arcgisUrl, gmapsUrl)
        }
        for (urlStr in urls) {
            val pixels = downloadPngPixels(urlStr)
            if (pixels != null) {
                synchronized(tileCache) {
                    tileCache[key] = pixels
                }
                return pixels
            }
        }
        return null
    }

    private fun downloadPngPixels(urlStr: String): IntArray? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5000
                readTimeout = 6000
                setRequestProperty("User-Agent", "CMFNavigator/1.0 (Android)")
            }
            if (conn.responseCode !in 200..299) return null
            val bmp: Bitmap = conn.inputStream.use { BitmapFactory.decodeStream(it) } ?: return null
            if (bmp.width != TILE_PX || bmp.height != TILE_PX) {
                val scaled = Bitmap.createScaledBitmap(bmp, TILE_PX, TILE_PX, true)
                bmp.recycle()
                val out = IntArray(TILE_PX * TILE_PX)
                scaled.getPixels(out, 0, TILE_PX, 0, 0, TILE_PX, TILE_PX)
                scaled.recycle()
                out
            } else {
                val out = IntArray(TILE_PX * TILE_PX)
                bmp.getPixels(out, 0, TILE_PX, 0, 0, TILE_PX, TILE_PX)
                bmp.recycle()
                out
            }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    companion object {
        const val ZOOM = 15
        const val TILE_PX = 256
        const val OUT_SIZE = 152
        private const val MAX_CACHED_TILES = 36

        /** Converts WGS84 `(lat, lon)` to continuous Web Mercator tile coordinates at [zoom]. */
        fun latLonToTile(lat: Double, lon: Double, zoom: Int): Pair<Double, Double> {
            val n = (1 shl zoom).toDouble()
            val x = (lon + 180.0) / 360.0 * n
            val latRad = lat.coerceIn(-85.0511, 85.0511) * PI / 180.0
            val y = (1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0 * n
            return x to y
        }

        /** Projects a WGS84 route polyline into the heading-up 152x152 tile and draws a blue route line. */
        fun drawGeoRoutePolyline(
            indices: ByteArray,
            polyline: List<LatLon>,
            centerTx: Double,
            centerTy: Double,
            cosA: Double,
            sinA: Double,
            zoom: Int = ZOOM,
        ) {
            val half = OUT_SIZE / 2.0
            var prevX: Double? = null
            var prevY: Double? = null
            for (pt in polyline) {
                val (ptx, pty) = latLonToTile(pt.lat, pt.lon, zoom)
                val mapDx = (ptx - centerTx) * TILE_PX
                val mapDy = (pty - centerTy) * TILE_PX
                // Inverse rotation of sampling matrix: screen = R(-bearing) * mapDelta
                val sx = half + (mapDx * cosA + mapDy * sinA)
                val sy = half + (-mapDx * sinA + mapDy * cosA)
                if (prevX != null && prevY != null) {
                    // Quick bounding reject for far-away segments
                    val inRange = (prevX >= -40 && prevX <= OUT_SIZE + 40 && prevY >= -40 && prevY <= OUT_SIZE + 40) ||
                        (sx >= -40 && sx <= OUT_SIZE + 40 && sy >= -40 && sy <= OUT_SIZE + 40)
                    if (inRange) {
                        // Outer cyan glow (radius 2) + inner bright Google Blue core (radius 1)
                        drawThickLine(indices, prevX.roundToInt(), prevY.roundToInt(), sx.roundToInt(), sy.roundToInt(), 2, 11)
                        drawThickLine(indices, prevX.roundToInt(), prevY.roundToInt(), sx.roundToInt(), sy.roundToInt(), 1, 10)
                    }
                }
                prevX = sx
                prevY = sy
            }
        }

        /**
         * Fallback route guide line when navigating directly from Google Maps notifications
         * without an OSRM route: draws a blue path from rider center straight ahead to the
         * upcoming maneuver distance, then bends toward the turn direction.
         */
        fun drawManeuverGuideLine(
            indices: ByteArray,
            maneuver: Maneuver,
            distanceMeters: Int,
            lat: Double,
            zoom: Int = ZOOM,
        ) {
            val metersPerPx = (156543.03392 * cos(lat * PI / 180.0)) / (1 shl zoom)
            val turnPx = (distanceMeters / metersPerPx).roundToInt().coerceIn(14, 48)
            val cx = OUT_SIZE / 2
            val cy = OUT_SIZE / 2
            val turnY = cy - turnPx

            // Straight approach from rider to upcoming turn
            drawThickLine(indices, cx, cy, cx, turnY, 2, 11)
            drawThickLine(indices, cx, cy, cx, turnY, 1, 10)

            // Post-turn continuation leg
            val (ex, ey) = when (maneuver) {
                Maneuver.LEFT -> (cx - 34) to turnY
                Maneuver.SLIGHT_LEFT, Maneuver.KEEP_LEFT -> (cx - 22) to (turnY - 26)
                Maneuver.SHARP_LEFT -> (cx - 26) to (turnY + 22)
                Maneuver.RIGHT -> (cx + 34) to turnY
                Maneuver.SLIGHT_RIGHT, Maneuver.KEEP_RIGHT -> (cx + 22) to (turnY - 26)
                Maneuver.SHARP_RIGHT -> (cx + 26) to (turnY + 22)
                Maneuver.UTURN_LEFT -> {
                    drawThickLine(indices, cx, turnY, cx - 12, turnY, 2, 11)
                    drawThickLine(indices, cx, turnY, cx - 12, turnY, 1, 10)
                    (cx - 12) to (turnY + 28)
                }
                Maneuver.UTURN_RIGHT -> {
                    drawThickLine(indices, cx, turnY, cx + 12, turnY, 2, 11)
                    drawThickLine(indices, cx, turnY, cx + 12, turnY, 1, 10)
                    (cx + 12) to (turnY + 28)
                }
                Maneuver.ROUNDABOUT -> cx to (turnY - 28)
                else -> cx to (turnY - 32)
            }
            val sx = when (maneuver) {
                Maneuver.UTURN_LEFT -> cx - 12
                Maneuver.UTURN_RIGHT -> cx + 12
                else -> cx
            }
            drawThickLine(indices, sx, turnY, ex, ey, 2, 11)
            drawThickLine(indices, sx, turnY, ex, ey, 1, 10)
        }

        private fun drawThickLine(
            indices: ByteArray,
            x0: Int,
            y0: Int,
            x1: Int,
            y1: Int,
            radius: Int,
            color: Int,
        ) {
            val dx = abs(x1 - x0)
            val dy = abs(y1 - y0)
            val steps = maxOf(dx, dy, 1)
            val c = color.toByte()
            for (s in 0..steps) {
                val px = x0 + (x1 - x0) * s / steps
                val py = y0 + (y1 - y0) * s / steps
                for (oy in -radius..radius) {
                    val y = py + oy
                    if (y < 0 || y >= OUT_SIZE) continue
                    val row = y * OUT_SIZE
                    for (ox in -radius..radius) {
                        if (ox * ox + oy * oy > radius * radius + 1) continue
                        val x = px + ox
                        if (x in 0 until OUT_SIZE) {
                            indices[row + x] = c
                        }
                    }
                }
            }
        }

        private fun maskOutsideCircle(indices: ByteArray) {
            val half = OUT_SIZE / 2
            val radiusSq = half * half
            for (oy in 0 until OUT_SIZE) {
                val dy = oy - half
                val rowOff = oy * OUT_SIZE
                for (ox in 0 until OUT_SIZE) {
                    val dx = ox - half
                    if (dx * dx + dy * dy > radiusSq) {
                        indices[rowOff + ox] = 0
                    }
                }
            }
        }

        fun remapTilePixel(argb: Int, source: MapSource, style: MapStyle): Int {
            val base = when (source) {
                MapSource.ARCGIS_DARK -> remapArcGisDark(argb)
                MapSource.GOOGLE_MAPS -> remapGoogleMaps(argb)
                MapSource.OSM -> remapVoyagerToNightMode(argb)
            }
            if (style != MapStyle.HIGH_CONTRAST) return base
            return when (base) {
                1 -> 0
                5, 6 -> 7
                7 -> 15
                8 -> 9
                else -> base
            }
        }

        /**
         * Remaps ArcGIS World_Dark_Gray_Base (clean label-free dark gray canvas):
         * water (<50 luma) -> 2 (Water Blue), land (50..85) -> 0 (OLED Dark),
         * streets (86..125) -> 7 (Cool Gray), major roads (>125) -> 8 (Gold).
         */
        fun remapArcGisDark(argb: Int): Int {
            val r = (argb ushr 16) and 0xFF
            val g = (argb ushr 8) and 0xFF
            val b = argb and 0xFF
            val luma = (r * 3 + g * 6 + b) / 10
            return when {
                luma < 48 -> 2      // lakes & rivers
                luma >= 122 -> 8    // major highways / arterial roads
                luma >= 84 -> 7     // streets & alleys
                else -> 0           // clean OLED dark land
            }
        }

        /**
         * Remaps Google Maps daylight tiles (`mt1.google.com/vt/lyrs=m`) into our 16-color Night Mode palette.
         */
        fun remapGoogleMaps(argb: Int): Int {
            val r = (argb ushr 16) and 0xFF
            val g = (argb ushr 8) and 0xFF
            val b = argb and 0xFF

            // 1. Water (rivers, lakes — light cyan/blue)
            if (b > r + 15 && b > 175 && r < 210) return 2
            // 2. Parks & green spaces
            if (g > r + 10 && g > b + 4 && g > 185) return 3
            // 3. Expressways / primary highways (Google slate-blue or warm amber/orange)
            if ((b > r + 10 && b in 120..185 && r in 80..145) || (r > 215 && b < 170 && r - b > 45)) return 8
            // 4. Streets (Google Maps light blue-gray road strokes #C8D4DF / #D6DEE6)
            if (b >= r && r in 182..226 && g in 192..234 && b in 200..242) return 7
            // 5. Clean OLED dark land
            return 0
        }

        fun remapVoyager(argb: Int, style: MapStyle): Int = remapTilePixel(argb, MapSource.OSM, style)

        /** Draws crisp, unbroken OSM vector roads ordered by hierarchy (minor -> secondary -> highway). */
        private fun drawStyledVectorRoads(
            indices: ByteArray,
            roads: List<StyledRoad>,
            centerTx: Double,
            centerTy: Double,
            cosA: Double,
            sinA: Double,
            zoom: Int,
            style: MapStyle,
        ) {
            val half = OUT_SIZE / 2.0
            for (tier in 0..2) {
                val (color, radius) = when (tier) {
                    2 -> (if (style == MapStyle.HIGH_CONTRAST) 9 else 8) to 2
                    1 -> (if (style == MapStyle.HIGH_CONTRAST) 15 else 7) to 1
                    else -> (if (style == MapStyle.HIGH_CONTRAST) 7 else 6) to 1
                }
                for (road in roads) {
                    if (road.tier != tier || road.points.size < 2) continue
                    var prevX: Double? = null
                    var prevY: Double? = null
                    for (pt in road.points) {
                        val (ptx, pty) = latLonToTile(pt.lat, pt.lon, zoom)
                        val mapDx = (ptx - centerTx) * TILE_PX
                        val mapDy = (pty - centerTy) * TILE_PX
                        val sx = half + (mapDx * cosA + mapDy * sinA)
                        val sy = half + (-mapDx * sinA + mapDy * cosA)
                        if (prevX != null && prevY != null) {
                            val inRange = (prevX >= -20 && prevX <= OUT_SIZE + 20 && prevY >= -20 && prevY <= OUT_SIZE + 20) ||
                                (sx >= -20 && sx <= OUT_SIZE + 20 && sy >= -20 && sy <= OUT_SIZE + 20)
                            if (inRange) {
                                drawThickLine(indices, prevX.roundToInt(), prevY.roundToInt(), sx.roundToInt(), sy.roundToInt(), radius, color)
                            }
                        }
                        prevX = sx
                        prevY = sy
                    }
                }
            }
        }

        /** Thickens thin 1px raster roads by 1px so streets remain bold and unbroken after rotation. */
        private fun dilateRoads(indices: ByteArray) {
            val src = indices.copyOf()
            for (y in 1 until OUT_SIZE - 1) {
                val row = y * OUT_SIZE
                for (x in 1 until OUT_SIZE - 1) {
                    val c = src[row + x].toInt() and 0xFF
                    if (c == 7 || c == 8 || c == 9 || c == 15) {
                        val cb = c.toByte()
                        if ((src[row + x + 1].toInt() and 0xFF) < 7) indices[row + x + 1] = cb
                        if ((src[row + x - 1].toInt() and 0xFF) < 7) indices[row + x - 1] = cb
                        if ((src[row + OUT_SIZE + x].toInt() and 0xFF) < 7) indices[row + OUT_SIZE + x] = cb
                    }
                }
            }
        }

        /**
         * Remaps CartoDB Voyager / OSM daylight RGB into our 16-color Google Maps Night Mode palette.
         * Drops dim buildings/casings to keep land clean OLED dark (zero muddy static, tiny RLE).
         */
        fun remapVoyagerToNightMode(argb: Int): Int {
            val r = (argb ushr 16) and 0xFF
            val g = (argb ushr 8) and 0xFF
            val b = argb and 0xFF

            // 1. Water (rivers, lakes — distinctly blue)
            if (b > r + 12 && b > 168 && r < 228) return 2

            // 2. Parks / forests / green spaces
            if (g > r + 5 && g > b + 5 && g > 162) return 3

            // 3. Motorways / trunk / primary highways (orange / salmon / warm yellow)
            if (r > 212 && b < 196 && (r - b) > 26) {
                return if (g < 196) 9 else 8
            }

            // 4. Secondary / crisp white streets
            if (r >= 244 && g >= 244 && b >= 240) return 7

            // 5. Clean OLED dark land background (no muddy building/casing speckles)
            return 0
        }

        /**
         * Encodes a 16-color pixel index array (`0..15`) into our watch RLE stream:
         * - 1 byte `(color << 4) | (run - 1)` for `run in 1..15`
         * - 2 bytes `[(color << 4) | 15, (run - 16)]` for `run in 16..271`
         */
        fun encodeRle(indices: ByteArray): ByteArray {
            val out = ByteArrayOutputStream(indices.size / 6)
            var i = 0
            val n = indices.size
            while (i < n) {
                val color = indices[i].toInt() and 0x0F
                var run = 1
                while (i + run < n && run < 271 && (indices[i + run].toInt() and 0x0F) == color) {
                    run++
                }
                if (run <= 15) {
                    out.write((color shl 4) or (run - 1))
                } else {
                    out.write((color shl 4) or 15)
                    out.write(run - 16)
                }
                i += run
            }
            return out.toByteArray()
        }
    }
}
