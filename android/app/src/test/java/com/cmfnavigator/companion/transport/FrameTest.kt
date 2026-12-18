package com.cmfnavigator.companion.transport

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class FrameTest {

    @Test
    fun `seal and open round-trip with AES-128-CBC and CRC32`() {
        val key = channelKey("00112233445566778899aabbccddeeff")!!
        val plain = "CN\u0001\u0001hello".toByteArray()
        val sealed = seal(key, plain)
        val opened = open(key, sealed)
        assertNotNull(opened)
        assertArrayEquals(plain, opened)

        // Wrong key must return null (Nothing X coexistence filter)
        val wrongKey = channelKey("ffeeddccbbaa99887766554433221100")!!
        assertNull(open(wrongKey, sealed))
    }

    @Test
    fun `FrameParser reassembles chunked 0xF5 frames`() {
        val key = channelKey("00112233445566778899aabbccddeeff")!!
        val payload = bytes(0xFF, 0x43, 0x4E, 0x01, 0x03, 0x00)
        val wire = frame(Cmd.MSG, payload, key)

        val parser = FrameParser()
        val part1 = wire.copyOfRange(0, 7)
        val part2 = wire.copyOfRange(7, wire.size)

        assertEquals(0, parser.feed(part1).size)
        val frames = parser.feed(part2)
        assertEquals(1, frames.size)
        assertEquals(SYSTEM, frames[0].c1)
        assertEquals(Cmd.MSG, frames[0].c2)
        assertArrayEquals(payload, open(key, frames[0].body))
    }
}
