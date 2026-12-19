package com.cmfnavigator.companion.service

import android.content.Context
import com.cmfnavigator.companion.intelligence.LatLon
import com.cmfnavigator.companion.intelligence.MapSettingsStore
import com.cmfnavigator.companion.intelligence.MapStyle
import com.cmfnavigator.companion.intelligence.OsmOverpassProvider
import com.cmfnavigator.companion.intelligence.RoadIntelSnapshot
import com.cmfnavigator.companion.intelligence.RouteProvider
import com.cmfnavigator.companion.navigation.NavNotificationListener
import com.cmfnavigator.companion.protocol.Maneuver
import com.cmfnavigator.companion.protocol.NavProtocol
import com.cmfnavigator.companion.protocol.NavUpdate
import com.cmfnavigator.companion.protocol.RoadSign
import com.cmfnavigator.companion.protocol.WatchMessage
import com.cmfnavigator.companion.transport.BleLink
import com.cmfnavigator.companion.transport.KSession
import com.cmfnavigator.companion.transport.SecretStore
import com.cmfnavigator.companion.transport.WireError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Single process-wide owner of the CMF Watch Pro 2 BLE K-channel session.
 * Driven by [NavigationSyncService] when foregrounded, and also directly usable
 * by [NavNotificationListener] as a fallback when Android 14+ blocks background
 * foreground-service starts.
 */
object WatchSyncManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sendMutex = Mutex()

    @Volatile private var appContext: Context? = null
    @Volatile private var onStatusChanged: ((String) -> Unit)? = null

    private var link: BleLink? = null
    private var session: KSession? = null
    private var speedTracker: GpsSpeedTracker? = null
    private val osmProvider = OsmOverpassProvider()
    @Volatile private var lastRoadIntel: RoadIntelSnapshot = RoadIntelSnapshot()
    @Volatile private var activeRoutePolyline: List<LatLon> = emptyList()
    @Volatile private var lastLat: Double? = null
    @Volatile private var lastLon: Double? = null
    @Volatile private var lastBearing: Float = 0f
    @Volatile private var lastSpeedBuzzAtMs: Long = 0L
    private var connectJob: Job? = null
    private var rxJob: Job? = null
    private var navCollectorJob: Job? = null
    private var autoStopJob: Job? = null
    private var mapTileJob: Job? = null
    @Volatile private var autoStarted = false

    private var seq = 0
    private var mapTileFrameId = 0
    private var lastSentStreet = ""
    private var lastSentDest = ""
    private var lastSentInstr = ""
    private var lastManeuver: Maneuver? = null
    private var lastSentEnriched: NavUpdate? = null
    private var lastMapSentAtMs: Long = 0L
    private var lastTileSentAtMs: Long = 0L

    fun setNotificationCallback(cb: ((String) -> Unit)?) {
        onStatusChanged = cb
    }

    fun start(context: Context, isAuto: Boolean) {
        appContext = context.applicationContext
        MapSettingsStore.init(context.applicationContext)
        autoStopJob?.cancel()
        if (!isAuto) {
            autoStarted = false
        } else if (connectJob?.isActive != true) {
            autoStarted = true
        }
        startCollectorIfNeeded()
        startSpeedTrackerIfNeeded(context.applicationContext)
        startConnectLoop()
    }

    private fun startSpeedTrackerIfNeeded(ctx: Context) {
        if (speedTracker == null) {
            speedTracker = GpsSpeedTracker(ctx) { fix ->
                lastLat = fix.lat
                lastLon = fix.lon
                fix.bearingDeg?.let { lastBearing = it }
                scope.launch {
                    val intel = osmProvider.evaluate(fix.lat, fix.lon, fix.bearingDeg)
                    lastRoadIntel = intel
                    val cur = NavigationBus.state.value.currentNav ?: return@launch
                    if (cur.active && !cur.arrived) {
                        sendUpdate(
                            cur.copy(
                                currentSpeedKmh = fix.speedKmh,
                                speedLimitKmh = cur.speedLimitKmh ?: intel.speedLimitKmh,
                                trafficLightMeters = cur.trafficLightMeters ?: intel.trafficLightMeters,
                                roadSign = if (cur.roadSign != RoadSign.NONE) cur.roadSign else intel.roadSign,
                            ),
                            snapshot = false,
                        )
                        sendVectorMapIfDue(
                            lat = fix.lat,
                            lon = fix.lon,
                            bearingDeg = fix.bearingDeg,
                            routePolyline = activeRoutePolyline,
                            maneuver = cur.maneuver,
                            distanceMeters = cur.distanceMeters,
                            force = false,
                        )
                    }
                }
            }
        }
        speedTracker?.start()
    }

    fun setRouteDestination(rawQuery: String) {
        scope.launch {
            val fromLat = lastLat ?: 21.0252
            val fromLon = lastLon ?: 105.8530
            NavigationBus.log("Tìm tuyến OSRM: ${rawQuery.take(40)}...")
            val plan = RouteProvider.fetchRouteToQuery(fromLat, fromLon, rawQuery)
            if (plan == null) {
                NavigationBus.log("Không tìm được tuyến đường cho \"$rawQuery\"")
                return@launch
            }
            activeRoutePolyline = plan.polyline
            NavigationBus.log(
                "Đã tải tuyến → ${plan.destinationLabel} (${plan.polyline.size} điểm, ${plan.distanceMeters / 1000.0}km)"
            )
            osmProvider.evaluate(fromLat, fromLon, lastBearing)
            val cur = NavigationBus.state.value.currentNav
            sendVectorMapIfDue(
                lat = fromLat,
                lon = fromLon,
                bearingDeg = speedTracker?.lastFix?.bearingDeg,
                routePolyline = plan.polyline,
                maneuver = cur?.maneuver ?: Maneuver.STRAIGHT,
                distanceMeters = cur?.distanceMeters ?: 100,
                force = true,
            )
        }
    }

    fun sendPreviewMapTile(
        lat: Double,
        lon: Double,
        bearingDeg: Float,
        routePolyline: List<LatLon> = emptyList(),
        maneuver: Maneuver = Maneuver.LEFT,
        distanceMeters: Int = 180,
    ) {
        scope.launch {
            osmProvider.evaluate(lat, lon, bearingDeg)
            val snappedRoute = RouteProvider.fetchOsrmRoute(
                fromLat = lat,
                fromLon = lon,
                toLat = 21.0318,
                toLon = 105.8512,
                destinationLabel = "Hồ Hoàn Kiếm",
            )?.polyline ?: routePolyline
            sendVectorMapIfDue(lat, lon, bearingDeg, snappedRoute, maneuver, distanceMeters, force = true)
        }
    }

    private fun sendVectorMapIfDue(
        lat: Double,
        lon: Double,
        bearingDeg: Float?,
        routePolyline: List<LatLon>,
        maneuver: Maneuver,
        distanceMeters: Int,
        force: Boolean,
    ) {
        val s = session ?: return
        val cfg = MapSettingsStore.settings.value
        if (!cfg.enabled) return
        val now = System.currentTimeMillis()
        val intervalMs = cfg.refreshIntervalSec * 1000L
        if (!force && now - lastTileSentAtMs < intervalMs) return
        if (mapTileJob?.isActive == true) return
        lastTileSentAtMs = now
        mapTileJob = scope.launch {
            val radiusM = when (cfg.zoom) {
                14 -> 600.0
                16 -> 180.0
                else -> 320.0
            }
            val segs = osmProvider.extractStyledVectorMap(
                lat = lat,
                lon = lon,
                bearingDeg = bearingDeg,
                headingUp = cfg.headingUp,
                radiusMeters = radiusM,
                routePolyline = routePolyline,
                maneuver = maneuver,
                distanceMeters = distanceMeters,
                showRouteLine = cfg.showRouteLine,
            )
            if (segs.isEmpty()) {
                NavigationBus.log("VECTOR_MAP skipped: 0 segments (OSM chưa tải)")
                return@launch
            }
            mapTileFrameId = (mapTileFrameId + 1) and 0xFF
            val frameId = mapTileFrameId
            val chunks = NavProtocol.encodeMapVectorChunks(
                frameId = frameId,
                radiusMeters = radiusM.toInt(),
                segments = segs,
                highContrast = cfg.style == MapStyle.HIGH_CONTRAST,
            )
            for ((idx, pkt) in chunks.withIndex()) {
                if (session !== s) return@launch
                var sendErr: String? = null
                val ok = sendMutex.withLock {
                    runCatching {
                        s.send(pkt)
                        NavigationBus.recordTx(seq)
                        true
                    }.getOrElse { e ->
                        sendErr = e.message ?: e.javaClass.simpleName
                        false
                    }
                }
                if (!ok) {
                    NavigationBus.log("TX VECTOR_MAP #$frameId chunk ${idx + 1}/${chunks.size} err: $sendErr")
                    return@launch
                }
                delay(15)
            }
            NavigationBus.log("TX VECTOR_MAP #$frameId (${segs.size} segs / ${chunks.size} pkts, ${radiusM.toInt()}m)")
        }
    }

    fun syncNow() {
        scope.launch {
            NavNotificationListener.rescanIfConnected(force = true)
            val cur = NavigationBus.state.value.currentNav
            if (cur != null) sendUpdate(cur, snapshot = true)
        }
    }

    fun scheduleAutoStop(onStopped: () -> Unit) {
        if (!autoStarted) return
        autoStopJob?.cancel()
        autoStopJob = scope.launch {
            delay(2000)
            if (NavigationBus.state.value.currentNav == null && autoStarted) {
                NavigationBus.log("Auto-stopping BLE sync (navigation ended)")
                stop()
                onStopped()
            }
        }
    }

    fun stop() {
        autoStopJob?.cancel()
        autoStopJob = null
        autoStarted = false
        connectJob?.cancel()
        connectJob = null
        speedTracker?.stop()
        disconnectLink()
        NavigationBus.setConnection(WatchConnectionState.DISCONNECTED, "Đã ngắt kết nối")
        onStatusChanged?.invoke("Đã ngắt kết nối")
    }

    private fun startCollectorIfNeeded() {
        if (navCollectorJob?.isActive == true) return
        navCollectorJob = scope.launch {
            NavigationBus.events.collect { ev ->
                when (ev) {
                    is NavEvent.Updated -> sendUpdate(ev.update, snapshot = false)
                    is NavEvent.Ended -> sendStop(ev.arrived)
                }
            }
        }
    }

    private fun startConnectLoop() {
        if (connectJob?.isActive == true) return
        connectJob = scope.launch {
            while (isActive) {
                if (session != null) {
                    delay(2000)
                    continue
                }
                val ctx = appContext ?: break
                try {
                    NavigationBus.setConnection(
                        WatchConnectionState.CONNECTING,
                        "Đang tìm và kết nối CMF Watch Pro 2...",
                    )
                    NavigationBus.log("Connecting BLE GATT...")
                    val ble = BleLink(ctx)
                    ble.onDisconnected = {
                        NavigationBus.log("BLE disconnected — closing GATT for clean reconnect")
                        disconnectLink()
                        NavigationBus.setConnection(
                            WatchConnectionState.DISCONNECTED,
                            "Mất kết nối BLE — đang tự kết nối lại...",
                        )
                        onStatusChanged?.invoke("Mất kết nối — đang tự kết nối lại")
                    }
                    ble.connect(scan = true)
                    link = ble

                    val secrets = SecretStore(ctx)
                    val watchId = ble.watchId ?: "default"
                    val cached = secrets.get(watchId)
                    val (opened, secretHex) = try {
                        KSession.open(ble, secretHex = cached)
                    } catch (e: Exception) {
                        if (cached != null) {
                            NavigationBus.log("Cached secret failed, reading fresh AT GETSECRET")
                            secrets.clear(watchId)
                            KSession.open(ble, secretHex = null)
                        } else {
                            throw e
                        }
                    }
                    secrets.put(watchId, secretHex)
                    session = opened
                    resetTextCache()

                    val name = ble.watchName ?: "CMF Watch Pro 2"
                    NavigationBus.setConnection(
                        WatchConnectionState.CONNECTED,
                        "Đã kết nối K-channel ($name)",
                        watchName = name,
                    )
                    NavigationBus.log("K-channel ready on $name")
                    onStatusChanged?.invoke("Đã kết nối: $name")

                    startWatchRxLoop(opened)

                    NavNotificationListener.rescanIfConnected(force = false)
                    NavigationBus.state.value.currentNav?.let { sendUpdate(it, snapshot = true) }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    val msg = e.message ?: e.javaClass.simpleName
                    NavigationBus.log("Connect error: $msg")
                    NavigationBus.setConnection(WatchConnectionState.ERROR, msg)
                    onStatusChanged?.invoke("Lỗi BLE: $msg")
                    disconnectLink()
                    delay(2500)
                }
            }
        }
    }

    private fun startWatchRxLoop(s: KSession) {
        rxJob?.cancel()
        rxJob = scope.launch {
            while (isActive && session === s) {
                try {
                    val (_, data) = s.recvFrom(timeoutMs = 30_000)
                    NavigationBus.recordRx()
                    when (val msg = NavProtocol.decodeWatchMessage(data)) {
                        is WatchMessage.SyncReq -> {
                            NavigationBus.log("Watch SYNC_REQ (vn=${msg.supportsVnUnicode})")
                            if (NavigationBus.state.value.currentNav == null) {
                                NavNotificationListener.rescanIfConnected(force = false)
                            }
                            NavigationBus.state.value.currentNav?.let { sendUpdate(it, snapshot = true) }
                        }
                        WatchMessage.Unknown -> Unit
                    }
                } catch (_: WireError.Timeout) {
                    // Normal idle timeout
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    NavigationBus.log("RX loop ended: ${e.message}")
                    break
                }
            }
        }
    }

    private suspend fun sendUpdate(update: NavUpdate, snapshot: Boolean) {
        val s = session ?: return
        val intel = lastRoadIntel
        val enriched = update.copy(
            currentSpeedKmh = update.currentSpeedKmh ?: speedTracker?.currentSpeedKmh,
            speedLimitKmh = update.speedLimitKmh ?: intel.speedLimitKmh,
            trafficLightMeters = update.trafficLightMeters ?: intel.trafficLightMeters,
            roadSign = if (update.roadSign != RoadSign.NONE) update.roadSign else intel.roadSign,
        )
        sendMutex.withLock {
            if (!snapshot && enriched == lastSentEnriched) {
                return
            }
            lastSentEnriched = enriched
            try {
                val buzzTurn = !snapshot &&
                    enriched.maneuver != Maneuver.NONE &&
                    enriched.maneuver != lastManeuver
                lastManeuver = enriched.maneuver

                val now = System.currentTimeMillis()
                val overSpeed = enriched.currentSpeedKmh != null &&
                    enriched.speedLimitKmh != null &&
                    enriched.speedLimitKmh > 0 &&
                    enriched.currentSpeedKmh > enriched.speedLimitKmh + 3
                val buzzSpeed = overSpeed && (now - lastSpeedBuzzAtMs >= 15_000L)
                if (buzzSpeed) lastSpeedBuzzAtMs = now

                val stateSeq = nextSeq()

                if (snapshot || enriched.streetName != lastSentStreet) {
                    s.send(NavProtocol.encodeText(stateSeq, NavProtocol.TEXT_STREET, enriched.streetName))
                    NavigationBus.recordTx(stateSeq)
                    lastSentStreet = enriched.streetName
                }
                if (snapshot || enriched.destination != lastSentDest) {
                    s.send(NavProtocol.encodeText(stateSeq, NavProtocol.TEXT_DESTINATION, enriched.destination))
                    NavigationBus.recordTx(stateSeq)
                    lastSentDest = enriched.destination
                }
                if (snapshot || enriched.instructionVi != lastSentInstr) {
                    s.send(NavProtocol.encodeText(stateSeq, NavProtocol.TEXT_INSTRUCTION_VI, enriched.instructionVi))
                    NavigationBus.recordTx(stateSeq)
                    lastSentInstr = enriched.instructionVi
                }

                val statePkt = NavProtocol.encodeState(
                    update = enriched,
                    seq = stateSeq,
                    snapshot = snapshot,
                    buzzTurn = buzzTurn,
                    buzzSpeed = buzzSpeed,
                )
                s.send(statePkt)
                NavigationBus.recordTx(stateSeq)
                val spdStr = enriched.currentSpeedKmh?.let { " ${it}km/h" }.orEmpty()
                val limStr = enriched.speedLimitKmh?.let { " [lim:$it]" }.orEmpty()
                val tlStr = enriched.trafficLightMeters?.let { " [TL:${it}m]" }.orEmpty()
                NavigationBus.log(
                    "TX #$stateSeq ${enriched.maneuver.name} ${enriched.distanceMeters}m$spdStr$limStr$tlStr" +
                        (if (buzzSpeed) " [OVERSPEED]" else if (buzzTurn) " [BUZZ]" else "") +
                        " (${enriched.streetName})"
                )
            } catch (e: WireError.NoApp) {
                NavigationBus.log("TX skipped: ${e.message}")
            } catch (e: Exception) {
                NavigationBus.log("TX error (${e.message}) — resetting BLE link")
                disconnectLink()
                NavigationBus.setConnection(
                    WatchConnectionState.DISCONNECTED,
                    "Lỗi gửi BLE — đang tự kết nối lại...",
                )
            }
        }

        // Trigger map tile refresh on Google Maps updates too (works even indoors via Fused/Network location)
        if (enriched.active && !enriched.arrived) {
            val fix = speedTracker?.lastFix ?: speedTracker?.refreshLastKnownLocation()
            val lat = lastLat ?: fix?.lat
            val lon = lastLon ?: fix?.lon
            if (lat != null && lon != null) {
                lastLat = lat
                lastLon = lon
                val bearing = fix?.bearingDeg ?: lastBearing
                scope.launch {
                    osmProvider.evaluate(lat, lon, fix?.bearingDeg)
                    sendVectorMapIfDue(
                        lat = lat,
                        lon = lon,
                        bearingDeg = fix?.bearingDeg,
                        routePolyline = activeRoutePolyline,
                        maneuver = enriched.maneuver,
                        distanceMeters = enriched.distanceMeters,
                        force = snapshot,
                    )
                }
            }
        }
    }

    private suspend fun sendStop(arrived: Boolean) {
        val s = session ?: return
        sendMutex.withLock {
            runCatching {
                s.send(NavProtocol.encodeStop(arrived))
                NavigationBus.recordTx(seq)
                resetTextCache()
                NavigationBus.log("TX NAV_STOP (arrived=$arrived)")
            }.onFailure {
                NavigationBus.log("TX STOP error: ${it.message}")
            }
        }
    }

    private fun nextSeq(): Int {
        seq = (seq + 1) and 0xFF
        return seq
    }

    private fun resetTextCache() {
        lastSentStreet = ""
        lastSentDest = ""
        lastSentInstr = ""
        lastManeuver = null
        lastSentEnriched = null
        lastMapSentAtMs = 0L
        lastTileSentAtMs = 0L
        activeRoutePolyline = emptyList()
    }

    private fun disconnectLink() {
        mapTileJob?.cancel()
        mapTileJob = null
        rxJob?.cancel()
        rxJob = null
        session = null
        link?.disconnect()
        link = null
    }
}
