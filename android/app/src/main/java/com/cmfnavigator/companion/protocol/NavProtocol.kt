package com.cmfnavigator.companion.protocol

/**
 * Binary BLE navigation protocol (`CN` v1) over FMC K-Channel (`MSG_MAX = 128` bytes).
 * Byte-for-byte compatible with `watch/cmf-navigator/src/proto.rs` and `nav.rs`.
 */
enum class Maneuver(val wireId: Int, val labelVi: String) {
    NONE(0, "Chờ dẫn đường"),
    STRAIGHT(1, "Đi thẳng"),
    SLIGHT_LEFT(2, "Chếch trái"),
    LEFT(3, "Rẽ trái"),
    SHARP_LEFT(4, "Rẽ ngoặt trái"),
    SLIGHT_RIGHT(5, "Chếch phải"),
    RIGHT(6, "Rẽ phải"),
    SHARP_RIGHT(7, "Rẽ ngoặt phải"),
    UTURN_LEFT(8, "Quay đầu"),
    UTURN_RIGHT(9, "Quay đầu"),
    ROUNDABOUT(10, "Vào vòng xoay"),
    KEEP_LEFT(11, "Đi làn trái"),
    KEEP_RIGHT(12, "Đi làn phải"),
    ARRIVE(13, "Đã đến nơi"),
    OFF_ROUTE(14, "Lệch tuyến");

    companion object {
        fun fromWireId(id: Int): Maneuver = entries.firstOrNull { it.wireId == id } ?: NONE
    }
}

enum class RoadSign(val wireId: Int, val labelVi: String) {
    NONE(0, ""),
    SPEED_CAMERA(1, "Camera phạt nguội"),
    SCHOOL_ZONE(2, "Khu trường học"),
    NO_ENTRY(3, "Đường cấm"),
    NO_TURN_LEFT(4, "Cấm rẽ trái"),
    NO_TURN_RIGHT(5, "Cấm rẽ phải"),
    RAILWAY_CROSSING(6, "Đường sắt"),
    MERGE(7, "Nhập làn");

    companion object {
        fun fromWireId(id: Int): RoadSign = entries.firstOrNull { it.wireId == id } ?: NONE
    }
}

data class MapSegment(
    val x0: Int,
    val y0: Int,
    val x1: Int,
    val y1: Int,
    val kind: Int = 0, // 0=minor, 1=secondary, 2=primary, 3=active blue route
)

data class NavUpdate(
    val active: Boolean = false,
    val arrived: Boolean = false,
    val offRoute: Boolean = false,
    val maneuver: Maneuver = Maneuver.NONE,
    val distanceMeters: Int = 0,
    val remainingMeters: Int = 0,
    val etaSeconds: Int? = null,
    val speedLimitKmh: Int? = null,
    val trafficLightMeters: Int? = null,
    val roadSign: RoadSign = RoadSign.NONE,
    val progressPct: Int? = null,
    val currentSpeedKmh: Int? = null,
    val nextManeuver: Maneuver = Maneuver.NONE,
    val nextDistanceMeters: Int = 0,
    val streetName: String = "",
    val destination: String = "",
    val instructionVi: String = "",
)

sealed interface WatchMessage {
    data class SyncReq(val supportsVnUnicode: Boolean) : WatchMessage
    data object Unknown : WatchMessage
}

object NavProtocol {
    const val MAGIC_0: Byte = 'C'.code.toByte()
    const val MAGIC_1: Byte = 'N'.code.toByte()
    const val VERSION: Byte = 1

    const val MSG_NAV_STATE: Byte = 0x01
    const val MSG_NAV_TEXT: Byte = 0x02
    const val MSG_NAV_STOP: Byte = 0x03
    const val MSG_MAP_VECTORS: Byte = 0x04
    const val MSG_MAP_TILE: Byte = 0x05
    const val MSG_SYNC_REQ: Byte = 0x81.toByte()

    const val SEG_MINOR: Int = 0
    const val SEG_SECONDARY: Int = 1
    const val SEG_PRIMARY: Int = 2
    const val SEG_ROUTE: Int = 3

    const val MAP_FLAG_FIRST: Int = 1 shl 0
    const val MAP_FLAG_LAST: Int = 1 shl 1
    const val MAP_FLAG_HIGH_CONTRAST: Int = 1 shl 2

    const val MAP_TILE_CHUNK_PAYLOAD: Int = 118
    const val MAP_TILE_MAX_RLE_BYTES: Int = 4096

    const val FLAG_ACTIVE: Int = 1 shl 0
    const val FLAG_ARRIVED: Int = 1 shl 1
    const val FLAG_OFF_ROUTE: Int = 1 shl 2
    const val FLAG_HAS_ETA: Int = 1 shl 3
    const val FLAG_HAS_SPEED_LIMIT: Int = 1 shl 4
    const val FLAG_HAS_TRAFFIC_LIGHT: Int = 1 shl 5
    const val FLAG_HAS_ROAD_SIGN: Int = 1 shl 6
    const val FLAG_SNAPSHOT: Int = 1 shl 7

    const val TEXT_STREET: Byte = 1
    const val TEXT_DESTINATION: Byte = 2
    const val TEXT_INSTRUCTION_VI: Byte = 3

    const val ALERT_BUZZ_TURN: Int = 1 shl 0
    const val ALERT_BUZZ_SPEED: Int = 1 shl 1

    const val CAP_VN_UNICODE: Int = 1 shl 0

    const val MAX_PACKET_BYTES: Int = 128
    const val MAX_TEXT_UTF8_BYTES: Int = 96 // Matches watch `TEXT_BUF_LEN = 96` (and <= 122 wire limit)

    fun encodeState(
        update: NavUpdate,
        seq: Int,
        snapshot: Boolean = false,
        buzzTurn: Boolean = false,
        buzzSpeed: Boolean = false,
    ): ByteArray {
        var flags = 0
        if (update.active) flags = flags or FLAG_ACTIVE
        if (update.arrived) flags = flags or FLAG_ARRIVED
        if (update.offRoute) flags = flags or FLAG_OFF_ROUTE
        if (update.etaSeconds != null) flags = flags or FLAG_HAS_ETA
        if (update.speedLimitKmh != null && update.speedLimitKmh > 0) flags = flags or FLAG_HAS_SPEED_LIMIT
        if (update.trafficLightMeters != null) flags = flags or FLAG_HAS_TRAFFIC_LIGHT
        if (update.roadSign != RoadSign.NONE) flags = flags or FLAG_HAS_ROAD_SIGN
        if (snapshot) flags = flags or FLAG_SNAPSHOT

        var alerts = 0
        if (buzzTurn) alerts = alerts or ALERT_BUZZ_TURN
        if (buzzSpeed) alerts = alerts or ALERT_BUZZ_SPEED

        val distClamped = update.distanceMeters.coerceIn(0, 65535)
        val rem10m = (update.remainingMeters.coerceAtLeast(0) / 10).coerceIn(0, 65535)
        val etaClamped = (update.etaSeconds ?: 0).coerceIn(0, 65535)
        val spdClamped = (update.speedLimitKmh ?: 0).coerceIn(0, 255)
        val tlClamped = (update.trafficLightMeters ?: 0xFFFF).coerceIn(0, 0xFFFF)
        val progress = update.progressPct?.coerceIn(0, 100) ?: 0xFF
        val curSpeed = update.currentSpeedKmh?.coerceIn(0, 254) ?: 0xFF

        return ByteArray(24).apply {
            this[0] = MAGIC_0
            this[1] = MAGIC_1
            this[2] = VERSION
            this[3] = MSG_NAV_STATE
            this[4] = (seq and 0xFF).toByte()
            this[5] = (flags and 0xFF).toByte()
            this[6] = (update.maneuver.wireId and 0xFF).toByte()
            this[7] = (update.roadSign.wireId and 0xFF).toByte()
            putLe16(8, distClamped)
            putLe16(10, rem10m)
            putLe16(12, etaClamped)
            this[14] = (spdClamped and 0xFF).toByte()
            putLe16(15, tlClamped)
            this[17] = (progress and 0xFF).toByte()
            this[18] = (curSpeed and 0xFF).toByte()
            this[19] = (alerts and 0xFF).toByte()
            this[20] = (update.nextManeuver.wireId and 0xFF).toByte()
            putLe16(21, update.nextDistanceMeters.coerceIn(0, 0xFFFF))
            this[23] = 0
        }
    }

    fun encodeText(seq: Int, textKind: Byte, text: String): ByteArray {
        val utf8 = truncateUtf8(text, MAX_TEXT_UTF8_BYTES)
        return ByteArray(6 + utf8.size).apply {
            this[0] = MAGIC_0
            this[1] = MAGIC_1
            this[2] = VERSION
            this[3] = MSG_NAV_TEXT
            this[4] = (seq and 0xFF).toByte()
            this[5] = textKind
            utf8.copyInto(this, destinationOffset = 6)
        }
    }

    fun encodeStop(arrived: Boolean): ByteArray = byteArrayOf(
        MAGIC_0,
        MAGIC_1,
        VERSION,
        MSG_NAV_STOP,
        if (arrived) 1 else 0,
    )

    /**
     * Encodes up to 80 typed vector map segments (5 bytes each) into <=128-byte K-channel packets
     * (`24` segments per packet = `8 + 24*5 = 128` bytes).
     */
    fun encodeMapVectorChunks(
        frameId: Int,
        radiusMeters: Int,
        segments: List<MapSegment>,
        highContrast: Boolean = false,
    ): List<ByteArray> {
        val capped = segments.take(80)
        if (capped.isEmpty()) return emptyList()
        val radius10m = (radiusMeters / 10).coerceIn(5, 255)
        val perPacket = 20 // 8 + 20*5 = 108 bytes (comfortably under 128-byte K-channel limit)
        val totalChunks = (capped.size + perPacket - 1) / perPacket
        val out = ArrayList<ByteArray>(totalChunks)
        for (c in 0 until totalChunks) {
            val start = c * perPacket
            val end = (start + perPacket).coerceAtMost(capped.size)
            val count = end - start
            var flags = 0
            if (c == 0) flags = flags or MAP_FLAG_FIRST
            if (c == totalChunks - 1) flags = flags or MAP_FLAG_LAST
            if (highContrast) flags = flags or MAP_FLAG_HIGH_CONTRAST
            val pkt = ByteArray(8 + count * 5).apply {
                this[0] = MAGIC_0
                this[1] = MAGIC_1
                this[2] = VERSION
                this[3] = MSG_MAP_VECTORS
                this[4] = (frameId and 0xFF).toByte()
                this[5] = flags.toByte()
                this[6] = radius10m.toByte()
                this[7] = count.toByte()
                for (i in 0 until count) {
                    val seg = capped[start + i]
                    val off = 8 + i * 5
                    this[off] = seg.x0.coerceIn(-120, 120).toByte()
                    this[off + 1] = seg.y0.coerceIn(-120, 120).toByte()
                    this[off + 2] = seg.x1.coerceIn(-120, 120).toByte()
                    this[off + 3] = seg.y1.coerceIn(-120, 120).toByte()
                    this[off + 4] = (seg.kind and 0x0F).toByte()
                }
            }
            out.add(pkt)
        }
        return out
    }

    fun encodeMapVectors(
        seq: Int,
        radiusMeters: Int,
        segments: List<MapSegment>,
    ): ByteArray = encodeMapVectorChunks(seq, radiusMeters, segments.take(24)).firstOrNull()
        ?: ByteArray(8).apply {
            this[0] = MAGIC_0
            this[1] = MAGIC_1
            this[2] = VERSION
            this[3] = MSG_MAP_VECTORS
            this[4] = (seq and 0xFF).toByte()
            this[5] = (MAP_FLAG_FIRST or MAP_FLAG_LAST).toByte()
            this[6] = (radiusMeters / 10).coerceIn(5, 255).toByte()
            this[7] = 0
        }

    /**
     * Splits an RLE-compressed 152x152 16-color map frame into <=128-byte K-channel chunks.
     * Header (10 bytes): `CN`, v1, MSG_MAP_TILE(0x05), frameId, chunkIdx, totalChunks, flags, totalLen(u16 LE).
     */
    fun encodeMapTileChunks(
        frameId: Int,
        rleBytes: ByteArray,
        scale: Int = 3,
    ): List<ByteArray> {
        if (rleBytes.isEmpty() || rleBytes.size > MAP_TILE_MAX_RLE_BYTES) return emptyList()
        val totalChunks = (rleBytes.size + MAP_TILE_CHUNK_PAYLOAD - 1) / MAP_TILE_CHUNK_PAYLOAD
        val result = ArrayList<ByteArray>(totalChunks)
        for (idx in 0 until totalChunks) {
            val start = idx * MAP_TILE_CHUNK_PAYLOAD
            val end = (start + MAP_TILE_CHUNK_PAYLOAD).coerceAtMost(rleBytes.size)
            val chunkLen = end - start
            val isLast = idx == totalChunks - 1
            val flags = ((scale and 0x0F) shl 4) or (if (isLast) 1 else 0)
            val pkt = ByteArray(10 + chunkLen).apply {
                this[0] = MAGIC_0
                this[1] = MAGIC_1
                this[2] = VERSION
                this[3] = MSG_MAP_TILE
                this[4] = (frameId and 0xFF).toByte()
                this[5] = (idx and 0xFF).toByte()
                this[6] = (totalChunks and 0xFF).toByte()
                this[7] = flags.toByte()
                putLe16(8, rleBytes.size)
                rleBytes.copyInto(this, destinationOffset = 10, startIndex = start, endIndex = end)
            }
            result.add(pkt)
        }
        return result
    }

    fun decodeWatchMessage(pkt: ByteArray): WatchMessage {
        if (pkt.size < 5 || pkt[0] != MAGIC_0 || pkt[1] != MAGIC_1 || pkt[2] != VERSION) {
            return WatchMessage.Unknown
        }
        return when (pkt[3]) {
            MSG_SYNC_REQ -> WatchMessage.SyncReq(
                supportsVnUnicode = (pkt[4].toInt() and CAP_VN_UNICODE) != 0
            )
            else -> WatchMessage.Unknown
        }
    }

    /** Truncates a string to at most [maxBytes] UTF-8 bytes without splitting multi-byte code points. */
    fun truncateUtf8(text: String, maxBytes: Int): ByteArray {
        val raw = text.toByteArray(Charsets.UTF_8)
        if (raw.size <= maxBytes) return raw
        var end = maxBytes
        // Back up past UTF-8 continuation bytes (10xxxxxx)
        while (end > 0 && (raw[end].toInt() and 0xC0) == 0x80) {
            end--
        }
        return raw.copyOf(end)
    }

    private fun ByteArray.putLe16(offset: Int, value: Int) {
        this[offset] = (value and 0xFF).toByte()
        this[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }
}
