package com.cmfnavigator.companion.navigation

import com.cmfnavigator.companion.protocol.Maneuver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleMapsParserTest {

    @Test
    fun `ignores non-navigation Google Maps notifications`() {
        val reviewPrompt = RawNavNotification(
            packageName = GoogleMapsParser.GOOGLE_MAPS_PACKAGE,
            category = "recommendation",
            channelId = "ugc_prompts",
            isOngoing = false,
            title = "Đánh giá quán cà phê",
            text = "Chia sẻ trải nghiệm của bạn",
        )
        assertNull(GoogleMapsParser.parse(reviewPrompt))
    }

    @Test
    fun `parses Vietnamese turn left with comma-decimal remaining distance and ETA`() {
        val raw = RawNavNotification(
            packageName = GoogleMapsParser.GOOGLE_MAPS_PACKAGE,
            category = "navigation",
            title = "200 m · Rẽ trái vào Nguyễn Trãi",
            text = "hướng về Ngã Tư Sở",
            subText = "10 phút · 3,5 km · 08:45",
        )
        val u = GoogleMapsParser.parse(raw)
        assertNotNull(u)
        assertTrue(u!!.active)
        assertFalse(u.arrived)
        assertFalse(u.offRoute)
        assertEquals(Maneuver.LEFT, u.maneuver)
        assertEquals(200, u.distanceMeters)
        assertEquals(3500, u.remainingMeters)
        assertEquals(600, u.etaSeconds)
        assertEquals("Nguyễn Trãi", u.streetName)
    }

    @Test
    fun `parses Vietnamese roundabout and km distance`() {
        val raw = RawNavNotification(
            packageName = GoogleMapsParser.GOOGLE_MAPS_PACKAGE,
            category = "navigation",
            title = "1,2 km",
            text = "Vào vòng xoay rồi rẽ vào Đinh Tiên Hoàng",
            subText = "1 giờ 15 phút · 42 km",
        )
        val u = GoogleMapsParser.parse(raw)!!
        assertEquals(Maneuver.ROUNDABOUT, u.maneuver)
        assertEquals(1200, u.distanceMeters)
        assertEquals(42000, u.remainingMeters)
        assertEquals(4500, u.etaSeconds)
        assertEquals("Đinh Tiên Hoàng", u.streetName)
    }

    @Test
    fun `parses English slight right turn`() {
        val raw = RawNavNotification(
            packageName = GoogleMapsParser.GOOGLE_MAPS_PACKAGE,
            category = "navigation",
            title = "350 m",
            text = "Slight right onto Le Duan",
            subText = "5 min · 1.8 km",
        )
        val u = GoogleMapsParser.parse(raw)!!
        assertEquals(Maneuver.SLIGHT_RIGHT, u.maneuver)
        assertEquals(350, u.distanceMeters)
        assertEquals(1800, u.remainingMeters)
        assertEquals(300, u.etaSeconds)
        assertEquals("Le Duan", u.streetName)
    }

    @Test
    fun `parses rerouting and arrival states`() {
        val reroute = GoogleMapsParser.parse(
            RawNavNotification(
                packageName = GoogleMapsParser.GOOGLE_MAPS_PACKAGE,
                category = "navigation",
                title = "Đang tính toán lại lộ trình...",
                text = "Nguyễn Lương Bằng",
            )
        )!!
        assertTrue(reroute.offRoute)
        assertEquals(Maneuver.OFF_ROUTE, reroute.maneuver)

        val arrived = GoogleMapsParser.parse(
            RawNavNotification(
                packageName = GoogleMapsParser.GOOGLE_MAPS_PACKAGE,
                category = "navigation",
                title = "Bạn đã đến Hồ Hoàn Kiếm",
                text = "Điểm đến ở bên phải",
            )
        )!!
        assertTrue(arrived.arrived)
        assertEquals(Maneuver.ARRIVE, arrived.maneuver)
        assertEquals(0, arrived.distanceMeters)
    }

    @Test
    fun `parses real Google Maps notification with Unicode NBSP spaces`() {
        val raw = RawNavNotification(
            packageName = GoogleMapsParser.GOOGLE_MAPS_PACKAGE,
            category = "navigation",
            channelId = "1_foreground_1",
            title = "0\u00A0m",
            text = "toward Đ. Hà Huy Tập",
            subText = "33 min · 20\u00A0km · 23:37 ETA",
        )
        val u = GoogleMapsParser.parse(raw)!!
        assertTrue(u.active)
        assertEquals(0, u.distanceMeters)
        assertEquals(20_000, u.remainingMeters)
        assertEquals(33 * 60, u.etaSeconds)
        assertEquals("Đ. Hà Huy Tập", u.streetName)
    }

    @Test
    fun `uses largeIcon maneuver when street-only notification has no direction keyword`() {
        val raw = RawNavNotification(
            packageName = GoogleMapsParser.GOOGLE_MAPS_PACKAGE,
            category = "navigation",
            title = "150\u00A0m",
            text = "toward Đ. Hà Huy Tập",
            subText = "12 min · 5,2\u00A0km",
            iconManeuver = Maneuver.LEFT,
        )
        val u = GoogleMapsParser.parse(raw)!!
        assertEquals(Maneuver.LEFT, u.maneuver)
        assertEquals(150, u.distanceMeters)
        assertEquals("Đ. Hà Huy Tập", u.streetName)
    }

    @Test
    fun `parses roundabout exit wording and slight turn Vietnamese variants`() {
        val exit = GoogleMapsParser.parse(
            RawNavNotification(
                packageName = GoogleMapsParser.GOOGLE_MAPS_PACKAGE,
                category = "navigation",
                title = "250 m",
                text = "Đi theo lối ra thứ 2 vào Đường Láng",
            )
        )!!
        assertEquals(Maneuver.ROUNDABOUT, exit.maneuver)
        assertEquals("Đường Láng", exit.streetName)

        val slight = GoogleMapsParser.parse(
            RawNavNotification(
                packageName = GoogleMapsParser.GOOGLE_MAPS_PACKAGE,
                category = "navigation",
                title = "180 m",
                text = "Chếch về bên phải vào Phạm Hùng",
            )
        )!!
        assertEquals(Maneuver.SLIGHT_RIGHT, slight.maneuver)
        assertEquals("Phạm Hùng", slight.streetName)
    }
}
