package com.cmfnavigator.companion.service

import android.content.Context
import com.cmfnavigator.companion.navigation.NavNotificationListener
import com.cmfnavigator.companion.protocol.Maneuver
import com.cmfnavigator.companion.protocol.NavProtocol
import com.cmfnavigator.companion.protocol.NavUpdate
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
    private var connectJob: Job? = null
    private var rxJob: Job? = null
    private var navCollectorJob: Job? = null
    private var autoStopJob: Job? = null
    @Volatile private var autoStarted = false

    private var seq = 0
    private var lastSentStreet = ""
    private var lastSentDest = ""
    private var lastSentInstr = ""
    private var lastManeuver: Maneuver? = null

    fun setNotificationCallback(cb: ((String) -> Unit)?) {
        onStatusChanged = cb
    }

    fun start(context: Context, isAuto: Boolean) {
        appContext = context.applicationContext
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
            speedTracker = GpsSpeedTracker(ctx) { kmh ->
                val cur = NavigationBus.state.value.currentNav ?: return@GpsSpeedTracker
                if (cur.active && !cur.arrived) {
                    scope.launch {
                        sendUpdate(cur.copy(currentSpeedKmh = kmh), snapshot = false)
                    }
                }
            }
        }
        speedTracker?.start()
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
        val enriched = if (update.currentSpeedKmh == null) {
            update.copy(currentSpeedKmh = speedTracker?.currentSpeedKmh)
        } else {
            update
        }
        sendMutex.withLock {
            try {
                val buzzTurn = !snapshot &&
                    enriched.maneuver != Maneuver.NONE &&
                    enriched.maneuver != lastManeuver
                lastManeuver = enriched.maneuver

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
                    buzzSpeed = false,
                )
                s.send(statePkt)
                NavigationBus.recordTx(stateSeq)
                val spdStr = enriched.currentSpeedKmh?.let { " ${it}km/h" }.orEmpty()
                NavigationBus.log(
                    "TX #$stateSeq ${enriched.maneuver.name} ${enriched.distanceMeters}m$spdStr" +
                        (if (buzzTurn) " [BUZZ]" else "") +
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
    }

    private fun disconnectLink() {
        rxJob?.cancel()
        rxJob = null
        session = null
        link?.disconnect()
        link = null
    }
}
