package com.cmfnavigator.companion.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cmfnavigator.companion.intelligence.LatLon
import com.cmfnavigator.companion.intelligence.MapSettings
import com.cmfnavigator.companion.intelligence.MapSettingsStore
import com.cmfnavigator.companion.intelligence.MapStyle
import com.cmfnavigator.companion.protocol.Maneuver
import com.cmfnavigator.companion.protocol.NavUpdate
import com.cmfnavigator.companion.protocol.RoadSign
import com.cmfnavigator.companion.service.CompanionUiState
import com.cmfnavigator.companion.service.NavigationBus
import com.cmfnavigator.companion.service.NavigationSyncService
import com.cmfnavigator.companion.service.WatchConnectionState
import com.cmfnavigator.companion.service.WatchSyncManager

// Flat Google Maps Dark Palette (matches Watch v0.1.4)
private val BgDark = Color(0xFF121316)
private val SurfaceCard = Color(0xFF1F2124)
private val SurfaceElevated = Color(0xFF282B30)
private val BorderSubtle = Color(0xFF3C4043)
private val GMapGreen = Color(0xFF188038)
private val GMapGreenAccent = Color(0xFF34A853)
private val GMapGreenLight = Color(0xFF81C995)
private val GMapAmber = Color(0xFFFBBC04)
private val GMapRed = Color(0xFFEA4335)
private val TextPrimary = Color(0xFFE8EAED)
private val TextSecondary = Color(0xFF9AA0A6)

private val NavigatorColors = darkColorScheme(
    primary = GMapGreenAccent,
    onPrimary = Color.White,
    background = BgDark,
    surface = SurfaceCard,
    onBackground = TextPrimary,
    onSurface = TextPrimary,
    outline = BorderSubtle,
)

private enum class AppTab(val label: String) {
    NAV("Dẫn đường"),
    MAP("Bản đồ"),
    SYSTEM("Hệ thống"),
    LOGS("Nhật ký"),
}

private val HANOI_TEST_STEPS = listOf(
    NavUpdate(
        active = true,
        maneuver = Maneuver.LEFT,
        distanceMeters = 200,
        remainingMeters = 3500,
        etaSeconds = 540,
        speedLimitKmh = 50,
        trafficLightMeters = 120,
        progressPct = 25,
        currentSpeedKmh = 38,
        nextManeuver = Maneuver.SLIGHT_RIGHT,
        nextDistanceMeters = 300,
        streetName = "Nguyễn Trãi",
        destination = "Hồ Hoàn Kiếm",
        instructionVi = "Rẽ trái vào Nguyễn Trãi",
    ),
    NavUpdate(
        active = true,
        maneuver = Maneuver.SLIGHT_RIGHT,
        distanceMeters = 300,
        remainingMeters = 2900,
        etaSeconds = 480,
        speedLimitKmh = 50,
        progressPct = 40,
        currentSpeedKmh = 34,
        nextManeuver = Maneuver.ROUNDABOUT,
        nextDistanceMeters = 450,
        streetName = "Tây Sơn",
        destination = "Hồ Hoàn Kiếm",
        instructionVi = "Chếch phải vào Tây Sơn",
    ),
    NavUpdate(
        active = true,
        maneuver = Maneuver.ROUNDABOUT,
        distanceMeters = 450,
        remainingMeters = 2400,
        etaSeconds = 540,
        speedLimitKmh = 50,
        roadSign = RoadSign.SPEED_CAMERA,
        progressPct = 55,
        currentSpeedKmh = 18,
        nextManeuver = Maneuver.RIGHT,
        nextDistanceMeters = 90,
        streetName = "Ngã Tư Sở",
        destination = "Hồ Hoàn Kiếm",
        instructionVi = "Vào vòng xoay Ngã Tư Sở",
    ),
    NavUpdate(
        active = true,
        maneuver = Maneuver.RIGHT,
        distanceMeters = 90,
        remainingMeters = 1200,
        etaSeconds = 540,
        speedLimitKmh = 40,
        progressPct = 88,
        currentSpeedKmh = 10,
        nextManeuver = Maneuver.ARRIVE,
        nextDistanceMeters = 120,
        streetName = "Đinh Tiên Hoàng",
        destination = "Hồ Hoàn Kiếm",
        instructionVi = "Rẽ phải vào Đinh Tiên Hoàng",
    ),
)

@Composable
fun NavigatorApp(
    refreshTick: Int,
    hasBlePermissions: () -> Boolean,
    hasNotificationAccess: () -> Boolean,
    hasPostNotifications: () -> Boolean,
    hasBatteryExemption: () -> Boolean,
    hasLocationPermission: () -> Boolean,
    onRequestBlePermissions: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onRequestPostNotifications: () -> Unit,
    onRequestBatteryExemption: () -> Unit,
    onRequestLocationPermission: () -> Unit,
) {
    val ctx = LocalContext.current
    LaunchedEffect(ctx) { MapSettingsStore.init(ctx) }
    val state by NavigationBus.state.collectAsState()
    val mapSettings by MapSettingsStore.settings.collectAsState()
    var selectedTab by remember { mutableIntStateOf(0) }
    var testStepIndex by remember { mutableIntStateOf(0) }

    val bleOk = remember(refreshTick) { hasBlePermissions() }
    val notifAccessOk = remember(refreshTick) { hasNotificationAccess() }
    val postNotifOk = remember(refreshTick) { hasPostNotifications() }
    val batteryOk = remember(refreshTick) { hasBatteryExemption() }
    val locationOk = remember(refreshTick) { hasLocationPermission() }
    val missingPermsCount = listOf(bleOk, notifAccessOk, postNotifOk, batteryOk, locationOk).count { !it }

    MaterialTheme(colorScheme = NavigatorColors) {
        Scaffold(
            containerColor = BgDark,
            topBar = {
                FlatTopBar(
                    connectionState = state.connectionState,
                    tabTitle = AppTab.entries[selectedTab].label,
                )
            },
            bottomBar = {
                NavigationBar(
                    containerColor = SurfaceCard,
                    tonalElevation = 0.dp,
                ) {
                    AppTab.entries.forEachIndexed { idx, tab ->
                        val selected = selectedTab == idx
                        val tint = if (selected) GMapGreenLight else TextSecondary
                        NavigationBarItem(
                            selected = selected,
                            onClick = { selectedTab = idx },
                            icon = {
                                Box {
                                    TabVectorIcon(tab = tab, tint = tint)
                                    if (tab == AppTab.SYSTEM && missingPermsCount > 0) {
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(GMapAmber)
                                        )
                                    }
                                }
                            },
                            label = {
                                Text(
                                    text = tab.label,
                                    fontSize = 11.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                )
                            },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = GMapGreenLight,
                                selectedTextColor = GMapGreenLight,
                                indicatorColor = Color(0xFF1E3626),
                                unselectedIconColor = TextSecondary,
                                unselectedTextColor = TextSecondary,
                            ),
                        )
                    }
                }
            },
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                when (AppTab.entries[selectedTab]) {
                    AppTab.NAV -> NavTab(
                        state = state,
                        bleOk = bleOk,
                        missingPermsCount = missingPermsCount,
                        onConnectToggle = {
                            val isRunning = state.connectionState == WatchConnectionState.CONNECTED ||
                                state.connectionState == WatchConnectionState.CONNECTING
                            if (!bleOk) {
                                onRequestBlePermissions()
                            } else if (isRunning) {
                                NavigationSyncService.stop(ctx)
                            } else {
                                NavigationSyncService.start(ctx)
                            }
                        },
                        onSyncNow = { NavigationSyncService.syncNow(ctx) },
                        onGoToPermissions = { selectedTab = AppTab.SYSTEM.ordinal },
                        onSendSample = {
                            val step = HANOI_TEST_STEPS[testStepIndex % HANOI_TEST_STEPS.size]
                            testStepIndex++
                            NavigationBus.onNavigationUpdate(step)
                            val sampleRoute = listOf(
                                LatLon(21.0235, 105.8533),
                                LatLon(21.0252, 105.8530),
                                LatLon(21.0274, 105.8535),
                                LatLon(21.0306, 105.8533),
                                LatLon(21.0315, 105.8515),
                            )
                            WatchSyncManager.sendPreviewMapTile(
                                lat = 21.0252,
                                lon = 105.8530,
                                bearingDeg = 5f,
                                routePolyline = sampleRoute,
                                maneuver = step.maneuver,
                                distanceMeters = step.distanceMeters,
                            )
                        },
                        onStopNav = { NavigationBus.onNavigationEnded(arrived = false) },
                    )

                    AppTab.MAP -> MapTab(
                        mapSettings = mapSettings,
                        onUpdate = { transform -> MapSettingsStore.update(ctx, transform) },
                    )

                    AppTab.SYSTEM -> SystemTab(
                        state = state,
                        bleOk = bleOk,
                        notifAccessOk = notifAccessOk,
                        postNotifOk = postNotifOk,
                        batteryOk = batteryOk,
                        locationOk = locationOk,
                        onRequestBlePermissions = onRequestBlePermissions,
                        onOpenNotificationSettings = onOpenNotificationSettings,
                        onRequestPostNotifications = onRequestPostNotifications,
                        onRequestBatteryExemption = onRequestBatteryExemption,
                        onRequestLocationPermission = onRequestLocationPermission,
                    )

                    AppTab.LOGS -> LogsTab(logs = state.logs)
                }
            }
        }
    }
}

@Composable
private fun TabVectorIcon(tab: AppTab, tint: Color) {
    Canvas(modifier = Modifier.size(20.dp)) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        when (tab) {
            AppTab.NAV -> {
                // Navigation dart pointing up-right
                val p = Path().apply {
                    moveTo(w * 0.50f, h * 0.12f)
                    lineTo(w * 0.85f, h * 0.86f)
                    lineTo(w * 0.50f, h * 0.68f)
                    lineTo(w * 0.15f, h * 0.86f)
                    close()
                }
                drawPath(p, color = tint, style = stroke)
            }
            AppTab.MAP -> {
                // Folded map / pin silhouette
                val p = Path().apply {
                    moveTo(w * 0.12f, h * 0.25f)
                    lineTo(w * 0.38f, h * 0.15f)
                    lineTo(w * 0.62f, h * 0.27f)
                    lineTo(w * 0.88f, h * 0.17f)
                    lineTo(w * 0.88f, h * 0.75f)
                    lineTo(w * 0.62f, h * 0.85f)
                    lineTo(w * 0.38f, h * 0.73f)
                    lineTo(w * 0.12f, h * 0.83f)
                    close()
                }
                drawPath(p, color = tint, style = stroke)
                drawLine(tint, Offset(w * 0.38f, h * 0.15f), Offset(w * 0.38f, h * 0.73f), strokeWidth = 1.6.dp.toPx())
                drawLine(tint, Offset(w * 0.62f, h * 0.27f), Offset(w * 0.62f, h * 0.85f), strokeWidth = 1.6.dp.toPx())
            }
            AppTab.SYSTEM -> {
                // 3 horizontal sliders (settings)
                for ((yFrac, dotX) in listOf(0.24f to 0.35f, 0.50f to 0.68f, 0.76f to 0.42f)) {
                    val y = h * yFrac
                    drawLine(tint, Offset(w * 0.12f, y), Offset(w * 0.88f, y), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
                    drawCircle(tint, radius = 2.6.dp.toPx(), center = Offset(w * dotX, y))
                }
            }
            AppTab.LOGS -> {
                // Console / list lines
                for ((yFrac, endX) in listOf(0.24f to 0.88f, 0.50f to 0.78f, 0.76f to 0.62f)) {
                    val y = h * yFrac
                    drawLine(tint, Offset(w * 0.14f, y), Offset(w * endX, y), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                }
            }
        }
    }
}

@Composable
private fun FlatTopBar(
    connectionState: WatchConnectionState,
    tabTitle: String,
) {
    val (pillBg, pillText, label) = when (connectionState) {
        WatchConnectionState.CONNECTED -> Triple(Color(0xFF1B3324), GMapGreenLight, "Đã kết nối")
        WatchConnectionState.CONNECTING -> Triple(Color(0xFF332A14), GMapAmber, "Đang kết nối")
        WatchConnectionState.ERROR -> Triple(Color(0xFF381C1B), GMapRed, "Lỗi BLE")
        WatchConnectionState.DISCONNECTED -> Triple(SurfaceElevated, TextSecondary, "Chưa kết nối")
    }
    Column(modifier = Modifier.fillMaxWidth().background(BgDark)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(GMapGreenAccent)
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = "CMF Navigator",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary,
                )
                Text(
                    text = tabTitle,
                    fontSize = 12.sp,
                    color = TextSecondary,
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(pillBg)
                    .padding(horizontal = 10.dp, vertical = 5.dp)
            ) {
                Text(
                    text = label,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = pillText,
                )
            }
        }
        HorizontalDivider(color = BorderSubtle, thickness = 0.5.dp)
    }
}

@Composable
private fun NavTab(
    state: CompanionUiState,
    bleOk: Boolean,
    missingPermsCount: Int,
    onConnectToggle: () -> Unit,
    onSyncNow: () -> Unit,
    onGoToPermissions: () -> Unit,
    onSendSample: () -> Unit,
    onStopNav: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (missingPermsCount > 0) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onGoToPermissions),
                shape = RoundedCornerShape(12.dp),
                color = Color(0xFF2D2514),
                border = BorderStroke(1.dp, Color(0xFF5C4818)),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(GMapAmber)
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = "Còn $missingPermsCount quyền chưa cấp — chạm để thiết lập",
                        fontSize = 13.sp,
                        color = GMapAmber,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }

        // 1. Live Google Maps-style navigation card
        val nav = state.currentNav
        if (nav == null) {
            FlatCard {
                Text(
                    text = "Chưa có lộ trình",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = TextPrimary,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Mở Google Maps và bấm Bắt đầu để tự động đồng bộ chỉ đường sang đồng hồ.",
                    fontSize = 13.sp,
                    color = TextSecondary,
                    lineHeight = 19.sp,
                )
            }
        } else {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = SurfaceCard,
                border = BorderStroke(1.dp, BorderSubtle),
            ) {
                Column {
                    // Authentic Google Maps Emerald header
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(GMapGreen)
                            .padding(16.dp)
                    ) {
                        Text(
                            text = "${formatDistance(nav.distanceMeters)}  •  ${nav.maneuver.labelVi}",
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                        if (nav.streetName.isNotBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = nav.streetName,
                                fontSize = 15.sp,
                                color = Color(0xFFE6F4EA),
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                    // Flat dark telemetry footer
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val etaMin = nav.etaSeconds?.let { "${(it + 59) / 60} phút" } ?: "--"
                        Column {
                            Text(
                                text = etaMin,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = GMapGreenLight,
                            )
                            Text(
                                text = "Còn lại ${formatDistance(nav.remainingMeters)}",
                                fontSize = 12.sp,
                                color = TextSecondary,
                            )
                        }
                        if (nav.currentSpeedKmh != null || nav.speedLimitKmh != null) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                nav.currentSpeedKmh?.let { spd ->
                                    TelemetryChip("$spd km/h", TextPrimary)
                                }
                                nav.speedLimitKmh?.let { lim ->
                                    TelemetryChip("Max $lim", GMapRed)
                                }
                            }
                        }
                    }
                }
            }
        }

        // 2. Watch connection control card
        FlatCard(title = "Đồng hồ") {
            val isRunning = state.connectionState == WatchConnectionState.CONNECTED ||
                state.connectionState == WatchConnectionState.CONNECTING
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = state.watchName ?: "CMF Watch Pro 2",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp,
                        color = TextPrimary,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = state.statusDetail,
                        fontSize = 12.sp,
                        color = TextSecondary,
                    )
                }
                if (state.connectionState == WatchConnectionState.CONNECTED) {
                    OutlinedButton(
                        onClick = onSyncNow,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, BorderSubtle),
                    ) {
                        Text("Đồng bộ", fontSize = 12.sp, color = GMapGreenLight)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = onConnectToggle,
                modifier = Modifier.fillMaxWidth().height(46.dp),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isRunning) SurfaceElevated else GMapGreen,
                    contentColor = Color.White,
                ),
            ) {
                Text(
                    text = when {
                        !bleOk -> "Cấp quyền Bluetooth"
                        isRunning -> "Ngắt kết nối"
                        else -> "Kết nối đồng hồ"
                    },
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                )
            }
        }

        // 3. Quick simulator / test controls
        FlatCard(title = "Kiểm thử nhanh") {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = onSendSample,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, BorderSubtle),
                ) {
                    Text("Gửi thử mẫu Hà Nội", color = TextPrimary, fontSize = 13.sp)
                }
                if (nav != null) {
                    OutlinedButton(
                        onClick = onStopNav,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, GMapRed),
                    ) {
                        Text("Dừng", color = GMapRed, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun MapTab(
    mapSettings: MapSettings,
    onUpdate: ((MapSettings) -> MapSettings) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        FlatCard(title = "Bản đồ Vector 466×466 trên đồng hồ") {
            SettingSwitchRow(
                label = "Bật bản đồ (MapView)",
                subtitle = "Gửi bản đồ đường OSM & vạch lộ trình sang Watch",
                checked = mapSettings.enabled,
                onCheckedChange = { v -> onUpdate { it.copy(enabled = v) } },
            )
        }

        if (mapSettings.enabled) {
            FlatCard(title = "Phạm vi & Tốc độ cập nhật") {
                Text("Phạm vi hiển thị", fontSize = 12.sp, color = TextSecondary)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        14 to "Rộng 600m",
                        15 to "Vừa 320m",
                        16 to "Gần 180m",
                    ).forEach { (z, label) ->
                        OptionChip(
                            label = label,
                            selected = mapSettings.zoom == z,
                            onClick = { onUpdate { it.copy(zoom = z) } },
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))
                Text("Tần suất gửi lên đồng hồ", fontSize = 12.sp, color = TextSecondary)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(1, 2, 4, 6).forEach { sec ->
                        OptionChip(
                            label = "${sec}s",
                            selected = mapSettings.refreshIntervalSec == sec,
                            onClick = { onUpdate { it.copy(refreshIntervalSec = sec) } },
                        )
                    }
                }
            }

            FlatCard(title = "Hiển thị & Lộ trình") {
                Text("Chế độ màu nền", fontSize = 12.sp, color = TextSecondary)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OptionChip(
                        label = "Tối (Google)",
                        selected = mapSettings.style == MapStyle.NIGHT,
                        onClick = { onUpdate { it.copy(style = MapStyle.NIGHT) } },
                    )
                    OptionChip(
                        label = "Đi nắng (Rõ)",
                        selected = mapSettings.style == MapStyle.HIGH_CONTRAST,
                        onClick = { onUpdate { it.copy(style = MapStyle.HIGH_CONTRAST) } },
                    )
                }

                Spacer(Modifier.height(10.dp))
                HorizontalDivider(color = BorderSubtle, thickness = 0.5.dp)
                Spacer(Modifier.height(6.dp))

                SettingSwitchRow(
                    label = "Xoay theo hướng đi (Heading-up)",
                    checked = mapSettings.headingUp,
                    onCheckedChange = { v -> onUpdate { it.copy(headingUp = v) } },
                )
                SettingSwitchRow(
                    label = "Hiện vạch xanh lộ trình",
                    checked = mapSettings.showRouteLine,
                    onCheckedChange = { v -> onUpdate { it.copy(showRouteLine = v) } },
                )
            }

            FlatCard {
                Text(
                    text = "Mẹo: Bấm Chia sẻ địa điểm từ Google Maps → chọn CMF Navigator để vẽ chính xác tuyến đường màu xanh lên đồng hồ.",
                    fontSize = 12.sp,
                    color = TextSecondary,
                    lineHeight = 18.sp,
                )
            }
        }
    }
}

@Composable
private fun SystemTab(
    state: CompanionUiState,
    bleOk: Boolean,
    notifAccessOk: Boolean,
    postNotifOk: Boolean,
    batteryOk: Boolean,
    locationOk: Boolean,
    onRequestBlePermissions: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onRequestPostNotifications: () -> Unit,
    onRequestBatteryExemption: () -> Unit,
    onRequestLocationPermission: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        FlatCard(title = "Quyền hệ thống") {
            PermissionRow("Bluetooth (Quét & Kết nối)", bleOk, "Cấp quyền", onRequestBlePermissions)
            FlatDivider()
            PermissionRow("Đọc thông báo Google Maps", notifAccessOk, "Mở cài đặt", onOpenNotificationSettings)
            FlatDivider()
            PermissionRow("Thông báo dịch vụ nền", postNotifOk, "Cấp quyền", onRequestPostNotifications)
            FlatDivider()
            PermissionRow("Chạy nền không giới hạn pin", batteryOk, "Cho phép", onRequestBatteryExemption)
            FlatDivider()
            PermissionRow("GPS đo tốc độ & vị trí", locationOk, "Cấp quyền", onRequestLocationPermission)
        }

        FlatCard(title = "Trạng thái kết nối BLE") {
            InfoRow("Thiết bị", state.watchName ?: "CMF Watch Pro 2")
            FlatDivider()
            InfoRow("Notification Listener", if (state.listenerConnected) "Đang lắng nghe" else "Chưa gắn")
            FlatDivider()
            InfoRow("Gói đã gửi (TX)", "${state.packetsSent}")
            FlatDivider()
            InfoRow("Gói đã nhận (RX)", "${state.packetsReceived}")
            FlatDivider()
            InfoRow("Sequence hiện tại", "${state.lastSequence}")
        }
    }
}

@Composable
private fun LogsTab(logs: List<String>) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            shape = RoundedCornerShape(14.dp),
            color = SurfaceCard,
            border = BorderStroke(1.dp, BorderSubtle),
        ) {
            if (logs.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "Chưa có sự kiện nào.",
                        fontSize = 13.sp,
                        color = TextSecondary,
                    )
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    logs.take(40).forEach { line ->
                        Text(
                            text = line,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = TextPrimary,
                            lineHeight = 16.sp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FlatCard(
    title: String? = null,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = SurfaceCard,
        border = BorderStroke(1.dp, BorderSubtle),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            if (title != null) {
                Text(
                    text = title,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = TextSecondary,
                )
                Spacer(Modifier.height(10.dp))
            }
            content()
        }
    }
}

@Composable
private fun FlatDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(vertical = 8.dp),
        color = BorderSubtle,
        thickness = 0.5.dp,
    )
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = 13.sp, color = TextSecondary)
        Text(value, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = TextPrimary)
    }
}

@Composable
private fun TelemetryChip(text: String, color: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(SurfaceElevated)
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Text(text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = color)
    }
}

@Composable
private fun PermissionRow(
    label: String,
    granted: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            fontSize = 14.sp,
            color = TextPrimary,
        )
        if (granted) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xFF1B3324))
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text("Đã cấp", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = GMapGreenLight)
            }
        } else {
            OutlinedButton(
                onClick = onAction,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, GMapAmber),
            ) {
                Text(actionLabel, fontSize = 12.sp, color = GMapAmber)
            }
        }
    }
}

private fun formatDistance(meters: Int): String =
    if (meters >= 1000) "%.1f km".format(meters / 1000.0) else "$meters m"

@Composable
private fun SettingSwitchRow(
    label: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(text = label, fontSize = 14.sp, color = TextPrimary)
            if (subtitle != null) {
                Text(text = subtitle, fontSize = 12.sp, color = TextSecondary)
            }
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = GMapGreenAccent,
                uncheckedThumbColor = TextSecondary,
                uncheckedTrackColor = SurfaceElevated,
                uncheckedBorderColor = BorderSubtle,
            ),
        )
    }
}

@Composable
private fun OptionChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, fontSize = 12.sp) },
        border = FilterChipDefaults.filterChipBorder(
            enabled = true,
            selected = selected,
            borderColor = BorderSubtle,
            selectedBorderColor = GMapGreenAccent,
        ),
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = Color(0xFF1E3626),
            selectedLabelColor = GMapGreenLight,
            containerColor = SurfaceElevated,
            labelColor = TextSecondary,
        ),
    )
}
