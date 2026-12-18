package com.cmfnavigator.companion.intelligence

import com.cmfnavigator.companion.protocol.NavProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MapTileRendererTest {

    @Test
    fun rleRoundTripsShortAndLongRuns() {
        val pixels = ByteArray(152 * 4)
        for (i in 0 until 152) pixels[i] = 8        // 152 px gold road (long run)
        for (i in 152 until 157) pixels[i] = 2      // 5 px water (short run)
        for (i in 157 until 450) pixels[i] = 0      // 293 px land (splits into 271 + 22)
        for (i in 450 until pixels.size) pixels[i] = 7

        val rle = MapTileRenderer.encodeRle(pixels)
        assertTrue("Expected compact RLE, got ${rle.size}", rle.size < 16)

        // Decode using identical watch decoder rules
        val decoded = ByteArray(pixels.size)
        var ri = 0
        var di = 0
        while (ri < rle.size && di < decoded.size) {
            val b = rle[ri++].toInt() and 0xFF
            val color = (b ushr 4) and 0x0F
            val code = b and 0x0F
            val run = if (code < 15) code + 1 else 16 + (rle[ri++].toInt() and 0xFF)
            repeat(run) { decoded[di++] = color.toByte() }
        }
        assertEquals(pixels.size, di)
        assertEquals(pixels.toList(), decoded.toList())
    }

    @Test
    fun chunkedMapTilePacketsFitWithin128Bytes() {
        val rle = ByteArray(1500) { (it and 0xFF).toByte() }
        val chunks = NavProtocol.encodeMapTileChunks(frameId = 9, rleBytes = rle)
        assertEquals(13, chunks.size) // ceil(1500 / 118) = 13
        chunks.forEachIndexed { idx, pkt ->
            assertTrue("Packet $idx exceeds 128B: ${pkt.size}", pkt.size <= 128)
            assertEquals(NavProtocol.MSG_MAP_TILE, pkt[3])
            assertEquals(9.toByte(), pkt[4])
            assertEquals(idx.toByte(), pkt[5])
            assertEquals(13.toByte(), pkt[6])
            val totalLen = (pkt[8].toInt() and 0xFF) or ((pkt[9].toInt() and 0xFF) shl 8)
            assertEquals(1500, totalLen)
        }
    }

    @Test
    fun remapsVoyagerColorsToNightModePalette() {
        assertEquals(2, MapTileRenderer.remapVoyagerToNightMode(0xFFAAD3DF.toInt())) // water
        assertEquals(3, MapTileRenderer.remapVoyagerToNightMode(0xFFCFE6B8.toInt())) // park
        assertEquals(9, MapTileRenderer.remapVoyagerToNightMode(0xFFF9B29C.toInt())) // motorway
        assertEquals(8, MapTileRenderer.remapVoyagerToNightMode(0xFFFEF0A6.toInt())) // primary
        assertEquals(7, MapTileRenderer.remapVoyagerToNightMode(0xFFFFFFFF.toInt())) // street
        assertEquals(0, MapTileRenderer.remapVoyagerToNightMode(0xFFF2EFE9.toInt())) // land
    }

    @Test
    fun drawsBlueRouteLineOntoTileBuffer() {
        val indices = ByteArray(MapTileRenderer.OUT_SIZE * MapTileRenderer.OUT_SIZE)
        val (tx, ty) = MapTileRenderer.latLonToTile(21.0252, 105.8530, MapTileRenderer.ZOOM)
        val route = listOf(
            LatLon(21.0252, 105.8530),
            LatLon(21.0285, 105.8530),
        )
        MapTileRenderer.drawGeoRoutePolyline(indices, route, tx, ty, cosA = 1.0, sinA = 0.0)
        // Center pixel should be bright Google Blue (palette index 10)
        val center = (MapTileRenderer.OUT_SIZE / 2) * MapTileRenderer.OUT_SIZE + (MapTileRenderer.OUT_SIZE / 2)
        assertEquals(10, indices[center].toInt())
        val blueCount = indices.count { it.toInt() == 10 || it.toInt() == 11 }
        assertTrue("Expected visible blue route pixels, got $blueCount", blueCount > 60)
    }

    @Test
    fun extractsCoordinatesFromGoogleMapsShareUrl() {
        val c1 = RouteProvider.extractCoords("https://www.google.com/maps/place/@21.028511,105.854200,17z")
        assertEquals(21.028511, c1!!.lat, 1e-6)
        assertEquals(105.854200, c1.lon, 1e-6)

        val c2 = RouteProvider.extractCoords("geo:10.7769,106.7009?q=Ben+Thanh")
        assertEquals(10.7769, c2!!.lat, 1e-6)
        assertEquals(106.7009, c2.lon, 1e-6)
    }
}
