package com.cmfnavigator.companion.service

import com.cmfnavigator.companion.protocol.NavUpdate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class WatchConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    ERROR,
}

data class CompanionUiState(
    val connectionState: WatchConnectionState = WatchConnectionState.DISCONNECTED,
    val watchName: String? = null,
    val statusDetail: String = "Chưa kết nối đồng hồ",
    val listenerConnected: Boolean = false,
    val currentNav: NavUpdate? = null,
    val packetsSent: Int = 0,
    val packetsReceived: Int = 0,
    val lastSequence: Int = 0,
    val logs: List<String> = emptyList(),
)

sealed interface NavEvent {
    data class Updated(val update: NavUpdate) : NavEvent
    data class Ended(val arrived: Boolean) : NavEvent
}

/**
 * Process-local reactive hub connecting [NavNotificationListener],
 * [NavigationSyncService], and the Jetpack Compose UI.
 */
object NavigationBus {
    private val _state = MutableStateFlow(CompanionUiState())
    val state: StateFlow<CompanionUiState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<NavEvent>(extraBufferCapacity = 32)
    val events: SharedFlow<NavEvent> = _events.asSharedFlow()

    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun setListenerConnected(connected: Boolean) {
        _state.update { it.copy(listenerConnected = connected) }
    }

    fun setConnection(
        state: WatchConnectionState,
        detail: String,
        watchName: String? = _state.value.watchName,
    ) {
        _state.update {
            it.copy(
                connectionState = state,
                statusDetail = detail,
                watchName = watchName,
            )
        }
    }

    fun onNavigationUpdate(update: NavUpdate, force: Boolean = false) {
        val prev = _state.value.currentNav
        if (!force && prev == update) return // Deduplicate identical Google Maps re-posts
        _state.update { it.copy(currentNav = update) }
        _events.tryEmit(NavEvent.Updated(update))
    }

    fun onNavigationEnded(arrived: Boolean) {
        _state.update { it.copy(currentNav = null) }
        _events.tryEmit(NavEvent.Ended(arrived))
    }

    fun recordTx(seq: Int) {
        _state.update { it.copy(packetsSent = it.packetsSent + 1, lastSequence = seq) }
    }

    fun recordRx() {
        _state.update { it.copy(packetsReceived = it.packetsReceived + 1) }
    }

    fun log(message: String) {
        val line = "${timeFmt.format(Date())}  $message"
        _state.update { cur ->
            cur.copy(logs = (listOf(line) + cur.logs).take(60))
        }
    }
}
