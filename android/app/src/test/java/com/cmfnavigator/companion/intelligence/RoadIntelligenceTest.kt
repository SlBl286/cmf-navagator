package com.cmfnavigator.companion.intelligence

import com.cmfnavigator.companion.protocol.RoadSign
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoadIntelligenceTest {

    @Test
    fun `parses Overpass JSON for maxspeed ways, traffic lights, and speed cameras`() {
        val sampleJson = """
            {
              "elements": [
                {
                  "type": "way",
                  "id": 1001,
                  "tags": { "highway": "primary", "maxspeed": "50" },
                  "geometry": [
                    { "lat": 21.0000, "lon": 105.8200 },
                    { "lat": 21.0010, "lon": 105.8200 }
                  ]
                },
                {
                  "type": "node",
                  "id": 2001,
                  "lat": 21.0012,
                  "lon": 105.8200,
                  "tags": { "highway": "traffic_signals" }
                },
                {
                  "type": "node",
                  "id": 2002,
                  "lat": 21.0018,
                  "lon": 105.8200,
                  "tags": { "highway": "speed_camera" }
                },
                {
                  "type": "node",
                  "id": 2003,
                  "lat": 20.9990,
                  "lon": 105.8200,
                  "tags": { "highway": "traffic_signals" }
                }
              ]
            }
        """.trimIndent()

        val (ways, pois) = OsmOverpassProvider.parseOverpassJson(sampleJson)
        assertEquals(1, ways.size)
        assertEquals(50, ways[0].speedLimitKmh)
        assertEquals(3, pois.size)

        val provider = OsmOverpassProvider()
        // Rider at (21.0000, 105.8200) heading NORTH (0 deg):
        // - Node 2001 (133 m north) is AHEAD -> reported
        // - Node 2002 (200 m north, speed camera) is AHEAD -> reported
        // - Node 2003 (111 m south) is BEHIND -> must be ignored!
        val north = provider.evaluateCached(
            lat = 21.0000,
            lon = 105.8200,
            bearingDeg = 0f,
            ways = ways,
            pois = pois,
        )
        assertEquals(50, north.speedLimitKmh)
        assertNotNull(north.trafficLightMeters)
        assertTrue(north.trafficLightMeters!! in 125..145)
        assertEquals(RoadSign.SPEED_CAMERA, north.roadSign)

        // Rider heading SOUTH (180 deg):
        // - Node 2003 (111 m south) is AHEAD -> reported
        // - Node 2002 (north speed camera) is BEHIND -> NONE!
        val south = provider.evaluateCached(
            lat = 21.0000,
            lon = 105.8200,
            bearingDeg = 180f,
            ways = ways,
            pois = pois,
        )
        assertEquals(50, south.speedLimitKmh)
        assertNotNull(south.trafficLightMeters)
        assertTrue(south.trafficLightMeters!! in 100..120)
        assertEquals(RoadSign.NONE, south.roadSign)
    }

    @Test
    fun `extractMapSegments projects heading-up road vectors`() {
        val provider = OsmOverpassProvider()
        val road = listOf(
            GeoPoint(21.0000, 105.8200),
            GeoPoint(21.0010, 105.8200), // ~111 m north
        )
        val segsNorth = provider.extractMapSegments(
            lat = 21.0000,
            lon = 105.8200,
            bearingDeg = 0f,
            radiusMeters = 250.0,
            polylines = listOf(road),
        )
        assertEquals(1, segsNorth.size)
        assertEquals(0, segsNorth[0].x0)
        assertEquals(0, segsNorth[0].y0)
        assertEquals(0, segsNorth[0].x1)
        assertTrue(segsNorth[0].y1 in -48..-40) // North is UP (-Y)
    }

    @Test
    fun `parses maxspeed string formats safely`() {
        assertEquals(50, OsmOverpassProvider.parseMaxSpeedKmh("50"))
        assertEquals(60, OsmOverpassProvider.parseMaxSpeedKmh("60 km/h"))
        assertEquals(48, OsmOverpassProvider.parseMaxSpeedKmh("30 mph"))
        assertNull(OsmOverpassProvider.parseMaxSpeedKmh("VN:urban"))
        assertNull(OsmOverpassProvider.parseMaxSpeedKmh(""))
    }
}
