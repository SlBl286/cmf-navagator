package com.cmfnavigator.companion.navigation

import com.cmfnavigator.companion.protocol.Maneuver
import com.cmfnavigator.companion.protocol.NavUpdate

/**
 * Pure-Kotlin representation of an Android notification posted by Google Maps.
 * Decoupled from `android.app.Notification` so it can be unit-tested on the JVM.
 */
data class RawNavNotification(
    val packageName: String,
    val category: String? = null,
    val channelId: String? = null,
    val isOngoing: Boolean = true,
    val title: String? = null,
    val text: String? = null,
    val bigText: String? = null,
    val subText: String? = null,
    val infoText: String? = null,
    /** Optional maneuver classified from `notification.getLargeIcon()` bitmap. */
    val iconManeuver: Maneuver? = null,
)

object GoogleMapsParser {
    const val GOOGLE_MAPS_PACKAGE = "com.google.android.apps.maps"
    private const val CATEGORY_NAVIGATION = "navigation"

    private val DISTANCE_REGEX = Regex(
        """(?<!\d)(\d+(?:[.,]\d+)?)\s*(km|m|mi|ft)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val DURATION_HOUR_MIN_REGEX = Regex(
        """(\d+)\s*(?:giờ|gio|hr|hrs|h)\s*(?:(\d+)\s*(?:phút|phut|min|mins|m))?""",
        RegexOption.IGNORE_CASE,
    )
    private val DURATION_MIN_REGEX = Regex(
        """(\d+)\s*(?:phút|phut|min|mins)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val ONTO_STREET_REGEX = Regex(
        """(?:.*\s|^)(?:vào|về hướng|hướng về|trên|onto|toward|towards|on)\s+(.+)$""",
        RegexOption.IGNORE_CASE,
    )
    private val LEADING_DIST_SEP_REGEX = Regex(
        """^\s*\d+(?:[.,]\d+)?\s*(?:km|m|mi|ft)\s*[·\-–—•,:]\s*""",
        RegexOption.IGNORE_CASE,
    )

    fun isNavigationNotification(raw: RawNavNotification): Boolean {
        if (raw.packageName != GOOGLE_MAPS_PACKAGE) return false
        if (raw.category.equals(CATEGORY_NAVIGATION, ignoreCase = true)) return true
        if (!raw.isOngoing) return false
        if (raw.channelId?.contains("nav", ignoreCase = true) == true) return true
        // Some OEM/Google Maps versions use numeric channel IDs (e.g. "221534767:4") without CATEGORY_NAVIGATION
        val text = listOfNotNull(raw.title, raw.text, raw.bigText, raw.subText).joinToString(" ")
        return DISTANCE_REGEX.containsMatchIn(text) ||
            isRerouting(text.lowercase()) ||
            isArrival(text.lowercase())
    }

    /**
     * Parses a Google Maps navigation notification into a normalized [NavUpdate].
     * Returns `null` if the notification is not an active navigation notification.
     */
    fun parse(raw: RawNavNotification): NavUpdate? {
        if (!isNavigationNotification(raw)) return null

        val title = normalizeSpaces(raw.title)
        val body = normalizeSpaces(raw.bigText?.takeIf { it.isNotBlank() } ?: raw.text)
        val sub = normalizeSpaces(raw.subText?.takeIf { it.isNotBlank() } ?: raw.infoText)
        val combined = listOf(title, body).filter { it.isNotBlank() }.joinToString(" · ")

        if (combined.isBlank() && sub.isBlank()) return null

        val combinedLower = combined.lowercase()

        // 1. Rerouting check
        if (isRerouting(combinedLower)) {
            return NavUpdate(
                active = true,
                offRoute = true,
                maneuver = Maneuver.OFF_ROUTE,
                instructionVi = "Đang tính lại lộ trình",
                streetName = body.ifBlank { title },
            )
        }

        // 2. Arrival check
        if (isArrival(combinedLower)) {
            return NavUpdate(
                active = true,
                arrived = true,
                maneuver = Maneuver.ARRIVE,
                distanceMeters = 0,
                remainingMeters = 0,
                etaSeconds = 0,
                progressPct = 100,
                streetName = extractStreetName(title, body),
                instructionVi = "Đã đến nơi",
            )
        }

        // 3. Next turn distance (prefer title, fallback to body)
        val distanceMeters = parseDistanceMeters(title) ?: parseDistanceMeters(body) ?: 0

        // 4. Remaining distance & ETA from subText/infoText (e.g. "10 phút · 3,5 km · 08:45")
        val remainingMeters = parseDistanceMeters(sub) ?: distanceMeters
        val etaSeconds = parseEtaSeconds(sub)

        // 5. Maneuver classification: explicit text keyword wins; otherwise use `largeIcon` arrow classifier
        val maneuver = classifyManeuverFromText(combinedLower)
            ?: raw.iconManeuver?.takeIf { it != Maneuver.NONE }
            ?: Maneuver.STRAIGHT

        // 6. Optional follow-up maneuver ("Sau đó rẽ phải..." / "Then turn left...")
        val (nextManeuver, nextDist) = parseFollowUpStep(combinedLower)

        // 7. Street name & 100% Vietnamese instruction (never leak English "toward / onto / Turn...")
        val street = extractStreetName(title, body)
        val instruction = buildInstructionVi(maneuver, street)

        return NavUpdate(
            active = true,
            arrived = false,
            offRoute = false,
            maneuver = maneuver,
            distanceMeters = distanceMeters,
            remainingMeters = remainingMeters,
            etaSeconds = etaSeconds,
            nextManeuver = nextManeuver,
            nextDistanceMeters = nextDist,
            streetName = street,
            instructionVi = instruction,
        )
    }

    internal fun parseDistanceMeters(text: String): Int? {
        val m = DISTANCE_REGEX.find(text) ?: return null
        val number = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
        return when (m.groupValues[2].lowercase()) {
            "km" -> (number * 1000.0).toInt()
            "m" -> number.toInt()
            "mi" -> (number * 1609.34).toInt()
            "ft" -> (number * 0.3048).toInt()
            else -> null
        }?.coerceAtLeast(0)
    }

    internal fun parseEtaSeconds(text: String): Int? {
        if (text.isBlank()) return null
        val hm = DURATION_HOUR_MIN_REGEX.find(text)
        if (hm != null) {
            val hours = hm.groupValues[1].toIntOrNull() ?: 0
            val mins = hm.groupValues[2].toIntOrNull() ?: 0
            val total = hours * 3600 + mins * 60
            if (total > 0) return total
        }
        val m = DURATION_MIN_REGEX.find(text)
        if (m != null) {
            val mins = m.groupValues[1].toIntOrNull() ?: 0
            if (mins > 0) return mins * 60
        }
        return null
    }

    private fun isRerouting(lower: String): Boolean =
        lower.contains("tính toán lại") ||
            lower.contains("tính lại lộ trình") ||
            lower.contains("định tuyến lại") ||
            lower.contains("rerouting") ||
            lower.contains("recalculating")

    private fun isArrival(lower: String): Boolean =
        lower.contains("đã đến") ||
            lower.contains("bạn đã đến") ||
            lower.contains("you have arrived") ||
            lower.contains("arrived at") ||
            lower == "arrived"

    internal fun classifyManeuver(lower: String): Maneuver =
        classifyManeuverFromText(lower) ?: Maneuver.STRAIGHT

    internal fun classifyManeuverFromText(lower: String): Maneuver? = when {
        lower.contains("quay đầu") || lower.contains("u-turn") || lower.contains("u turn") ->
            Maneuver.UTURN_LEFT
        lower.contains("vòng xoay") || lower.contains("vòng xuyến") || lower.contains("bùng binh") ||
            lower.contains("lối ra thứ") || lower.contains("ra lối thứ") ||
            lower.contains("roundabout") || lower.contains("rotary") ||
            Regex("""\b[1-6](?:st|nd|rd|th)\s+exit\b""").containsMatchIn(lower) ->
            Maneuver.ROUNDABOUT
        lower.contains("ngoặt trái") || lower.contains("rẽ gắt sang trái") || lower.contains("sharp left") ->
            Maneuver.SHARP_LEFT
        lower.contains("ngoặt phải") || lower.contains("rẽ gắt sang phải") || lower.contains("sharp right") ->
            Maneuver.SHARP_RIGHT
        lower.contains("chếch trái") || lower.contains("chếch sang trái") ||
            lower.contains("chếch về bên trái") || lower.contains("nghiêng sang trái") ||
            lower.contains("slight left") || lower.contains("bear left") ->
            Maneuver.SLIGHT_LEFT
        lower.contains("chếch phải") || lower.contains("chếch sang phải") ||
            lower.contains("chếch về bên phải") || lower.contains("nghiêng sang phải") ||
            lower.contains("slight right") || lower.contains("bear right") ->
            Maneuver.SLIGHT_RIGHT
        lower.contains("làn trái") || lower.contains("bên trái") || lower.contains("giữ trái") ||
            lower.contains("keep left") ->
            Maneuver.KEEP_LEFT
        lower.contains("làn phải") || lower.contains("bên phải") || lower.contains("giữ phải") ||
            lower.contains("keep right") ->
            Maneuver.KEEP_RIGHT
        lower.contains("rẽ trái") || lower.contains("sang trái") || lower.contains("turn left") ||
            Regex("""\bleft\b""").containsMatchIn(lower) ->
            Maneuver.LEFT
        lower.contains("rẽ phải") || lower.contains("sang phải") || lower.contains("turn right") ||
            Regex("""\bright\b""").containsMatchIn(lower) ->
            Maneuver.RIGHT
        lower.contains("đi thẳng") || lower.contains("tiếp tục") || lower.contains("thẳng") ||
            lower.contains("straight") || lower.contains("continue") || lower.contains("head ") ->
            Maneuver.STRAIGHT
        else -> null
    }

    private fun extractStreetName(title: String, body: String): String {
        // 1. Check "vào <street>" / "onto <street>" in title or body (use last match for phrases like "Vào vòng xoay rồi rẽ vào <street>")
        for (src in listOf(title, body)) {
            val matches = ONTO_STREET_REGEX.findAll(src).toList()
            val onto = matches.lastOrNull()
            if (onto != null) {
                val cleaned = onto.groupValues[1].trim()
                if (cleaned.isNotBlank()) return cleaned
            }
        }
        // 2. If title is "200 m · Nguyễn Trãi", strip leading distance
        val strippedTitle = title.replace(LEADING_DIST_SEP_REGEX, "").trim()
        if (strippedTitle.isNotBlank() && strippedTitle != title) {
            return strippedTitle
        }
        // 3. If title is pure distance ("200 m"), body is usually the street name
        if (body.isNotBlank()) {
            return body.replace(LEADING_DIST_SEP_REGEX, "").trim().ifBlank { body }
        }
        return strippedTitle.ifBlank { title }
    }

    private val FOLLOW_UP_REGEX = Regex(
        """(?:sau đó|tiếp theo|then)\s+(.+)$""",
        RegexOption.IGNORE_CASE,
    )

    private fun parseFollowUpStep(lower: String): Pair<Maneuver, Int> {
        val m = FOLLOW_UP_REGEX.find(lower) ?: return Maneuver.NONE to 0
        val tail = m.groupValues[1]
        val nextMan = classifyManeuverFromText(tail) ?: return Maneuver.NONE to 0
        val nextDist = parseDistanceMeters(tail) ?: 0
        return nextMan to nextDist
    }

    private fun normalizeSpaces(s: String?): String =
        s?.replace('\u00A0', ' ')?.replace('\u202F', ' ')?.trim().orEmpty()

    private fun buildInstructionVi(maneuver: Maneuver, street: String): String {
        if (street.isBlank()) return maneuver.labelVi
        return when (maneuver) {
            Maneuver.NONE -> street
            Maneuver.STRAIGHT -> "Đi thẳng hướng $street"
            Maneuver.ARRIVE -> "Đã đến $street"
            Maneuver.OFF_ROUTE -> "Đang tính lại lộ trình"
            Maneuver.UTURN_LEFT, Maneuver.UTURN_RIGHT -> "Quay đầu tại $street"
            Maneuver.ROUNDABOUT -> "Vào vòng xoay ra $street"
            else -> "${maneuver.labelVi} vào $street"
        }
    }
}
