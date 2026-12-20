package org.meshtop.android.ui.screens

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal val ALL_ROUTE_KINDS_MASK = (1 shl RouteKind.entries.size) - 1

internal data class MapDisplayPreferences(
    val nodes: Boolean = true,
    val repeaters: Boolean = true,
    val rooms: Boolean = true,
    val favoritesOnly: Boolean = false,
    val labels: Boolean = false,
    val routes: Boolean = true,
    val routeKindMask: Int = ALL_ROUTE_KINDS_MASK,
    val legend: Boolean = false,
    val diagnostics: Boolean = false,
    val favoriteGroupIds: Set<String> = emptySet()
)

internal data class AppPreferences(
    val map: MapDisplayPreferences = MapDisplayPreferences(),
    val compactHeader: Boolean = false,
    val keepScreenAwake: Boolean = false,
    val confirmConnectionActions: Boolean = false,
    val showRecentProtocolEvents: Boolean = true,
    val openSavedAnalytics: Boolean = false
)

/** Preserve the old show_node_names key and tolerate malformed legacy values. */
internal fun readAppPreferences(values: Map<String, *>): AppPreferences {
    fun bool(key: String, fallback: Boolean) = values[key] as? Boolean ?: fallback
    return AppPreferences(
        map = MapDisplayPreferences(
            nodes = bool("show_nodes", true),
            repeaters = bool("show_repeaters", true),
            rooms = bool("show_rooms", true),
            favoritesOnly = bool("favorites_only", false),
            labels = bool("show_node_names", false),
            routes = bool("show_routes", true),
            routeKindMask = (values["route_kind_mask"] as? Int ?: ALL_ROUTE_KINDS_MASK) and ALL_ROUTE_KINDS_MASK,
            legend = bool("show_legend", false),
            diagnostics = bool("show_map_diagnostics", false),
            favoriteGroupIds = normalizedGroupFilter(values["favorite_group_ids"])
        ),
        compactHeader = bool("compact_header", false),
        keepScreenAwake = bool("keep_screen_awake", false),
        confirmConnectionActions = bool("confirm_connection_actions", false),
        showRecentProtocolEvents = bool("show_recent_protocol_events", true),
        openSavedAnalytics = bool("open_saved_analytics", false)
    )
}

internal fun preferenceValues(value: AppPreferences): Map<String, Any> = linkedMapOf(
    "show_nodes" to value.map.nodes,
    "show_repeaters" to value.map.repeaters,
    "show_rooms" to value.map.rooms,
    "favorites_only" to value.map.favoritesOnly,
    "show_node_names" to value.map.labels,
    "show_routes" to value.map.routes,
    "route_kind_mask" to (value.map.routeKindMask and ALL_ROUTE_KINDS_MASK),
    "show_legend" to value.map.legend,
    "show_map_diagnostics" to value.map.diagnostics,
    "favorite_group_ids" to normalizedGroupFilter(value.map.favoriteGroupIds),
    "compact_header" to value.compactHeader,
    "keep_screen_awake" to value.keepScreenAwake,
    "confirm_connection_actions" to value.confirmConnectionActions,
    "show_recent_protocol_events" to value.showRecentProtocolEvents,
    "open_saved_analytics" to value.openSavedAnalytics
)

/**
 * One app-scoped source for presentation preferences. Keep the original
 * map-options file so existing label choices survive upgrades. Basemaps,
 * watch thresholds and retention remain owned by their existing ViewModels.
 * Changes never issue a radio command or modify node/message history.
 */
internal class AppSettingsViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("meshtop_map_options", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(readAppPreferences(prefs.all))
    val state = _state.asStateFlow()

    fun update(change: (AppPreferences) -> AppPreferences) {
        val previous = _state.value
        val next = change(previous)
        val normalized = next.copy(map = next.map.copy(
            routeKindMask = next.map.routeKindMask and ALL_ROUTE_KINDS_MASK,
            favoriteGroupIds = normalizedGroupFilter(next.map.favoriteGroupIds)
        ))
        if (normalized == previous) return
        val editor = prefs.edit()
        for ((key, value) in preferenceValues(normalized)) {
            when (value) {
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
            }
        }
        editor.apply()
        _state.value = normalized
    }

    fun updateMap(change: (MapDisplayPreferences) -> MapDisplayPreferences) =
        update { it.copy(map = change(it.map)) }

    fun resetPreferences() = update { AppPreferences() }
}
