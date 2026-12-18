package com.cmfnavigator.companion.intelligence

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class MapStyle(val id: String, val labelVi: String) {
    NIGHT("night", "Tối (Google Maps)"),
    HIGH_CONTRAST("high_contrast", "Tương phản cao (Đi nắng)");

    companion object {
        fun fromId(id: String?): MapStyle = entries.firstOrNull { it.id == id } ?: NIGHT
    }
}

data class MapSettings(
    val enabled: Boolean = true,
    val zoom: Int = 15,
    val refreshIntervalSec: Int = 4,
    val style: MapStyle = MapStyle.NIGHT,
    val headingUp: Boolean = true,
    val showRouteLine: Boolean = true,
)

/**
 * Persisted settings controlling how the companion renders and streams mini-map tiles to CMF Watch Pro 2.
 */
object MapSettingsStore {
    private const val PREFS_NAME = "cmf_map_settings"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_ZOOM = "zoom"
    private const val KEY_REFRESH_SEC = "refresh_sec"
    private const val KEY_STYLE = "style"
    private const val KEY_HEADING_UP = "heading_up"
    private const val KEY_SHOW_ROUTE = "show_route"

    private val _settings = MutableStateFlow(MapSettings())
    val settings: StateFlow<MapSettings> = _settings.asStateFlow()

    @Volatile
    private var initialized = false

    fun init(context: Context) {
        if (initialized) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        _settings.value = MapSettings(
            enabled = prefs.getBoolean(KEY_ENABLED, true),
            zoom = prefs.getInt(KEY_ZOOM, 15).coerceIn(14, 16),
            refreshIntervalSec = prefs.getInt(KEY_REFRESH_SEC, 4).coerceIn(2, 10),
            style = MapStyle.fromId(prefs.getString(KEY_STYLE, MapStyle.NIGHT.id)),
            headingUp = prefs.getBoolean(KEY_HEADING_UP, true),
            showRouteLine = prefs.getBoolean(KEY_SHOW_ROUTE, true),
        )
        initialized = true
    }

    fun update(context: Context, transform: (MapSettings) -> MapSettings) {
        init(context)
        val next = transform(_settings.value)
        _settings.value = next
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, next.enabled)
            .putInt(KEY_ZOOM, next.zoom)
            .putInt(KEY_REFRESH_SEC, next.refreshIntervalSec)
            .putString(KEY_STYLE, next.style.id)
            .putBoolean(KEY_HEADING_UP, next.headingUp)
            .putBoolean(KEY_SHOW_ROUTE, next.showRouteLine)
            .apply()
    }
}
