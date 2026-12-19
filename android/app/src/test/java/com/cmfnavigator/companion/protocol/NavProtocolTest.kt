package com.cmfnavigator.companion.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NavProtocolTest {

    @Test
    fun `encodeState matches Rust proto rs test vector byte-for-byte`() {
        val update = NavUpdate(
            active = true,
            maneuver = Maneuver.LEFT,
            distanceMeters = 200,
            remainingMeters = 3500,
            etaSeconds = 600,
            speedLimitKmh = 50,
            trafficLightMeters = 120,
            roadSign = RoadSign.NONE,
            progressPct = 25,
            currentSpeedKmh = 38,
        )

        val actual = NavProtocol.encodeState(
            update = update,
            seq = 1,
            snapshot = true,
            buzzTurn = true,
            buzzSpeed = false,
        )

        // Exact 21-byte vector from `watch/cmf-navigator/src/proto.rs::decode_valid_nav_state_and_text`
        val expectedFlags = (
            NavProtocol.FLAG_ACTIVE or
                NavProtocol.FLAG_HAS_ETA or
                NavProtocol.FLAG_HAS_SPEED_LIMIT or
                NavProtocol.FLAG_HAS_TRAFFIC_LIGHT or
                NavProtocol.FLAG_SNAPSHOT
            ).toByte()

        val expected = byteArrayOf(
            'C'.code.toByte(), 'N'.code.toByte(), 1, 0x01,
            1,                       // seq
            expectedFlags,           // flags
            3,                       // Maneuver::Left
            0,                       // RoadSign::None
            200.toByte(), 0,         // distance_m = 200
            94, 1,                   // remaining_10m = 350 -> 3500 m
            88, 2,                   // eta_seconds = 600
            50,                      // speed_limit = 50
            120, 0,                  // traffic_light_m = 120
            25,                      // progress_pct = 25
            38,                      // current_speed_kmh = 38
            1,                       // ALERT_BUZZ_TURN
            0,                       // next_maneuver = NONE
            0, 0,                    // next_distance_m = 0
            0,                       // reserved
        )

        assertArrayEquals(expected, actual)
    }

    @Test
    fun `encodeText preserves Vietnamese UTF-8 and truncates cleanly on char boundary`() {
        val pkt = NavProtocol.encodeText(seq = 2, textKind = NavProtocol.TEXT_STREET, text = "Nguyễn Trãi")
        assertEquals('C'.code.toByte(), pkt[0])
        assertEquals('N'.code.toByte(), pkt[1])
        assertEquals(1.toByte(), pkt[2])
        assertEquals(NavProtocol.MSG_NAV_TEXT, pkt[3])
        assertEquals(2.toByte(), pkt[4])
        assertEquals(NavProtocol.TEXT_STREET, pkt[5])
        assertEquals("Nguyễn Trãi", String(pkt.copyOfRange(6, pkt.size), Charsets.UTF_8))

        val longVi = "Đường Nguyễn Lương Bằng kéo dài qua Ngã Tư Sở hướng về Hồ Hoàn Kiếm Hà Nội Việt Nam 1234567890"
        val longPkt = NavProtocol.encodeText(seq = 3, textKind = NavProtocol.TEXT_INSTRUCTION_VI, text = longVi)
        assertTrue(longPkt.size <= NavProtocol.MAX_PACKET_BYTES)
        val decoded = String(longPkt.copyOfRange(6, longPkt.size), Charsets.UTF_8)
        assertTrue(longVi.startsWith(decoded))
    }

    @Test
    fun `decodeWatchMessage parses SYNC_REQ and rejects invalid packets`() {
        val syncReq = byteArrayOf('C'.code.toByte(), 'N'.code.toByte(), 1, 0x81.toByte(), 1)
        assertEquals(WatchMessage.SyncReq(supportsVnUnicode = true), NavProtocol.decodeWatchMessage(syncReq))

        assertEquals(WatchMessage.Unknown, NavProtocol.decodeWatchMessage("R1Q\u0001\u0001".toByteArray()))
        assertEquals(WatchMessage.Unknown, NavProtocol.decodeWatchMessage(byteArrayOf('C'.code.toByte(), 'N'.code.toByte(), 2, 0x81.toByte(), 1)))
    }

    @Test
    fun `encodeMapVectors packs typed segments under 128 bytes`() {
        val segs = listOf(
            MapSegment(-50, 0, 50, 0, kind = NavProtocol.SEG_PRIMARY),
            MapSegment(0, -80, 0, 80, kind = NavProtocol.SEG_ROUTE),
        )
        val chunks = NavProtocol.encodeMapVectorChunks(
            frameId = 1,
            radiusMeters = 320,
            segments = segs,
            highContrast = true,
        )
        assertEquals(1, chunks.size)
        val expected = byteArrayOf(
            'C'.code.toByte(), 'N'.code.toByte(), 1, 0x04,
            1, (NavProtocol.MAP_FLAG_FIRST or NavProtocol.MAP_FLAG_LAST or NavProtocol.MAP_FLAG_HIGH_CONTRAST).toByte(), 32, 2,
            (-50).toByte(), 0, 50, 0, 2,
            0, (-80).toByte(), 0, 80, 3,
        )
        assertArrayEquals(expected, chunks[0])
    }
}
