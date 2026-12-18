package com.cmfnavigator.companion.ui

import androidx.compose.foundation.background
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
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cmfnavigator.companion.intelligence.LatLon
import com.cmfnavigator.companion.intelligence.MapSettingsStore
import com.cmfnavigator.companion.intelligence.MapStyle
import com.cmfnavigator.companion.protocol.Maneuver
import com.cmfnavigator.companion.protocol.NavUpdate
import com.cmfnavigator.companion.protocol.RoadSign
import com.cmfnavigator.companion.service.NavigationBus
import com.cmfnavigator.companion.service.NavigationSyncService
import com.cmfnavigator.companion.service.WatchConnectionState
import com.cmfnavigator.companion.service.WatchSyncManager

private val BgDark = Color(0xFF0B0F14)
private val CardDark = Color(0xFF141B24)
private val CyanAccent = Color(0xFF00D4FF)
private val GreenOk = Color(0xFF2ECC71)
private val AmberWarn = Color(0xFFF39C12)
private val RedErr = Color(0xFFE74C3C)

private val NavigatorColors = darkColorScheme(
    primary = CyanAccent,
    onPrimary = Color(0xFF00141A),
    background = BgDark,
    surface = CardDark,
    onBackground = Color.White,
    onSurface = Color.White,
)

private val HANOI_TEST_STEPS = listOf(
    NavUpdate(
        active = true,
        maneuver = Maneuver.LEFT,
        distanceMeters = 200,
        remainingMeters = 3500,
        etaSeconds = 540, // ~23 km/h -> normal (white)
        speedLimitKmh = 50,
        trafficLightMeters = 120,
        progressPct = 25,
        currentSpeedKmh = 38,
        streetName = "Nguyễn Trãi",
        destination = "Hồ Hoàn Kiếm",
        instructionVi = "Rẽ trái vào Nguyễn Trãi",
    ),
    NavUpdate(
        active = true,
        maneuver = Maneuver.ROUNDABOUT,
        distanceMeters = 450,
        remainingMeters = 2400,
        etaSeconds = 540, // ~16 km/h -> moderate traffic (amber)
        speedLimitKmh = 50,
        roadSign = RoadSign.SPEED_CAMERA,
        progressPct = 55,
        currentSpeedKmh = 18,
        streetName = "Ngã Tư Sở",
        destination = "Hồ Hoàn Kiếm",
        instructionVi = "Vào vòng xoay Ngã Tư Sở",
    ),
    NavUpdate(
        active = true,
        maneuver = Maneuver.RIGHT,
        distanceMeters = 90,
        remainingMeters = 1200,
        etaSeconds = 540, // ~8 km/h -> heavy traffic (red)
        speedLimitKmh = 40,
        progressPct = 88,
        currentSpeedKmh = 10,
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
    var testStepIndex by remember { mutableIntStateOf(0) }

    // Re-evaluate permissions whenever Activity resumes
    val bleOk = remember(refreshTick) { hasBlePermissions() }
    val notifAccessOk = remember(refreshTick) { hasNotificationAccess() }
    val postNotifOk = remember(refreshTick) { hasPostNotifications() }
    val batteryOk = remember(refreshTick) { hasBatteryExemption() }
    val locationOk = remember(refreshTick) { hasLocationPermission() }

    MaterialTheme(colorScheme = NavigatorColors) {
        Scaffold(containerColor = BgDark) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = "CMF Navigator",
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
                Text(
                    text = "Google Maps → BLE K-channel → CMF Watch Pro 2",
                    fontSize = 13.sp,
                    color = Color(0xFF8FA3B8),
                )

                // 1. Watch connection card
                SectionCard(title = "Kết nối đồng hồ") {
                    val dotColor = when (state.connectionState) {
                        WatchConnectionState.CONNECTED -> GreenOk
                        WatchConnectionState.CONNECTING -> AmberWarn
                        WatchConnectionState.ERROR -> RedErr
                        WatchConnectionState.DISCONNECTED -> Color(0xFF64748B)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(12.dp)
                                .clip(CircleShape)
                                .background(dotColor)
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = state.watchName ?: "CMF Watch Pro 2",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 16.sp,
                            )
                            Text(
                                text = state.statusDetail,
                                fontSize = 13.sp,
                                color = Color(0xFF94A3B8),
                            )
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "TX: ${state.packetsSent} gói  •  RX: ${state.packetsReceived} gói  •  Seq: ${state.lastSequence}",
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        color = CyanAccent,
                    )

                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        val isRunning = state.connectionState == WatchConnectionState.CONNECTED ||
                            state.connectionState == WatchConnectionState.CONNECTING
                        Button(
                            onClick = {
                                if (!bleOk) {
                                    onRequestBlePermissions()
                                } else if (isRunning) {
                                    NavigationSyncService.stop(ctx)
                                } else {
                                    NavigationSyncService.start(ctx)
                                }
                            },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isRunning) Color(0xFF334155) else CyanAccent,
                                contentColor = if (isRunning) Color.White else Color(0xFF00141A),
                            ),
                        ) {
                            Text(
                                text = if (isRunning) "Ngắt kết nối" else "Kết nối đồng hồ",
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        if (state.connectionState == WatchConnectionState.CONNECTED) {
                            OutlinedButton(onClick = { NavigationSyncService.syncNow(ctx) }) {
                                Text("Đồng bộ")
                            }
                        }
                    }
                }

                // 2. Permissions checklist
                SectionCard(title = "Quyền hệ thống") {
                    PermissionRow(
                        label = "Bluetooth (Scan & Connect)",
                        granted = bleOk,
                        actionLabel = "Cấp quyền",
                        onAction = onRequestBlePermissions,
                    )
                    Spacer(Modifier.height(8.dp))
                    PermissionRow(
                        label = "Đọc thông báo Google Maps",
                        granted = notifAccessOk,
                        actionLabel = "Mở cài đặt",
                        onAction = onOpenNotificationSettings,
                    )
                    Spacer(Modifier.height(8.dp))
                    PermissionRow(
                        label = "Thông báo dịch vụ nền",
                        granted = postNotifOk,
                        actionLabel = "Cấp quyền",
                        onAction = onRequestPostNotifications,
                    )
                    Spacer(Modifier.height(8.dp))
                    PermissionRow(
                        label = "Chạy nền không giới hạn pin",
                        granted = batteryOk,
                        actionLabel = "Cho phép",
                        onAction = onRequestBatteryExemption,
                    )
                    Spacer(Modifier.height(8.dp))
                    PermissionRow(
                        label = "GPS đo tốc độ (km/h)",
                        granted = locationOk,
                        actionLabel = "Cấp quyền",
                        onAction = onRequestLocationPermission,
                    )
                }

                // 3. Live navigation preview + BLE test sender
                SectionCard(title = "Dẫn đường hiện tại") {
                    val nav = state.currentNav
                    if (nav == null) {
                        Text(
                            text = "Đang chờ Google Maps bắt đầu dẫn đường...",
                            color = Color(0xFF94A3B8),
                            fontSize = 14.sp,
                        )
                    } else {
                        Text(
                            text = "${nav.maneuver.labelVi}  •  ${formatDistance(nav.distanceMeters)}",
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = CyanAccent,
                        )
                        if (nav.streetName.isNotBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = nav.streetName,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                        val etaMin = nav.etaSeconds?.let { "${(it + 59) / 60} phút" } ?: "--"
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "Còn lại: ${formatDistance(nav.remainingMeters)}  •  ETA: $etaMin",
                            fontSize = 13.sp,
                            color = Color(0xFF94A3B8),
                        )
                    }

                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = {
                                val step = HANOI_TEST_STEPS[testStepIndex % HANOI_TEST_STEPS.size]
                                testStepIndex++
                                NavigationBus.onNavigationUpdate(step)
                                // Stream a Z15 Ho Guom (Hanoi) map tile + real blue route polyline along Dinh Tien Hoang -> Le Thai To
                                val sampleRoute = listOf(
                                    LatLon(21.0235, 105.8533), // Hang Bai
                                    LatLon(21.0252, 105.8530), // Trang Tien / Dinh Tien Hoang (rider center)
                                    LatLon(21.0274, 105.8535), // Dinh Tien Hoang (beside Ho Guom)
                                    LatLon(21.0306, 105.8533), // Dong Kinh Nghia Thuc sq
                                    LatLon(21.0315, 105.8515), // Hang Dao / Le Thai To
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
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Gửi thử mẫu Hà Nội")
                        }
                        if (nav != null) {
                            OutlinedButton(
                                onClick = { NavigationBus.onNavigationEnded(arrived = false) }
                            ) {
                                Text("Dừng")
                            }
                        }
                    }
                }

                // 4. Watch MapView settings
                SectionCard(title = "Cài đặt bản đồ gửi lên đồng hồ") {
                    SettingSwitchRow(
                        label = "Gửi bản đồ lên Watch (MapView)",
                        checked = mapSettings.enabled,
                        onCheckedChange = { v ->
                            MapSettingsStore.update(ctx) { it.copy(enabled = v) }
                        },
                    )

                    if (mapSettings.enabled) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = "Phạm vi bản đồ Vector 466×466",
                            fontSize = 12.sp,
                            color = Color(0xFF94A3B8),
                        )
                        Spacer(Modifier.height(4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(
                                14 to "Rộng 600m",
                                15 to "Vừa 320m",
                                16 to "Gần 180m",
                            ).forEach { (z, label) ->
                                OptionChip(
                                    label = label,
                                    selected = mapSettings.zoom == z,
                                    onClick = {
                                        MapSettingsStore.update(ctx) { it.copy(zoom = z) }
                                    },
                                )
                            }
                        }

                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = "Tần suất cập nhật bản đồ",
                            fontSize = 12.sp,
                            color = Color(0xFF94A3B8),
                        )
                        Spacer(Modifier.height(4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(1, 2, 4, 6).forEach { sec ->
                                OptionChip(
                                    label = "${sec}s",
                                    selected = mapSettings.refreshIntervalSec == sec,
                                    onClick = {
                                        MapSettingsStore.update(ctx) { it.copy(refreshIntervalSec = sec) }
                                    },
                                )
                            }
                        }

                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = "Kiểu màu bản đồ",
                            fontSize = 12.sp,
                            color = Color(0xFF94A3B8),
                        )
                        Spacer(Modifier.height(4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OptionChip(
                                label = "Tối (Google)",
                                selected = mapSettings.style == MapStyle.NIGHT,
                                onClick = {
                                    MapSettingsStore.update(ctx) { it.copy(style = MapStyle.NIGHT) }
                                },
                            )
                            OptionChip(
                                label = "Đi nắng (Rõ)",
                                selected = mapSettings.style == MapStyle.HIGH_CONTRAST,
                                onClick = {
                                    MapSettingsStore.update(ctx) { it.copy(style = MapStyle.HIGH_CONTRAST) }
                                },
                            )
                        }

                        Spacer(Modifier.height(8.dp))
                        SettingSwitchRow(
                            label = "Xoay theo hướng đi (Heading-up)",
                            checked = mapSettings.headingUp,
                            onCheckedChange = { v ->
                                MapSettingsStore.update(ctx) { it.copy(headingUp = v) }
                            },
                        )
                        SettingSwitchRow(
                            label = "Hiện vạch xanh lộ trình",
                            checked = mapSettings.showRouteLine,
                            onCheckedChange = { v ->
                                MapSettingsStore.update(ctx) { it.copy(showRouteLine = v) }
                            },
                        )
                    }
                }

                // 5. Diagnostics log
                SectionCard(title = "Nhật ký BLE & Parser") {
                    if (state.logs.isEmpty()) {
                        Text(
                            text = "Chưa có sự kiện nào.",
                            fontSize = 12.sp,
                            color = Color(0xFF64748B),
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            state.logs.take(15).forEach { line ->
                                Text(
                                    text = line,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = Color(0xFFCBD5E1),
                                    lineHeight = 15.sp,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = CardDark),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = title,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFF94A3B8),
            )
            Spacer(Modifier.height(10.dp))
            content()
        }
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
        Box(
            modifier = Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(if (granted) GreenOk else AmberWarn)
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            fontSize = 14.sp,
        )
        if (granted) {
            Text(
                text = "OK",
                color = GreenOk,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
            )
        } else {
            OutlinedButton(onClick = onAction) {
                Text(actionLabel, fontSize = 12.sp)
            }
        }
    }
}

private fun formatDistance(meters: Int): String =
    if (meters >= 1000) "%.1f km".format(meters / 1000.0) else "$meters m"

@Composable
private fun SettingSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            fontSize = 14.sp,
            color = Color.White,
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color(0xFF00141A),
                checkedTrackColor = CyanAccent,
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
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = CyanAccent,
            selectedLabelColor = Color(0xFF00141A),
            containerColor = Color(0xFF1E293B),
            labelColor = Color(0xFFCBD5E1),
        ),
    )
}
