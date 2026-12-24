package org.meshtop.android.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.meshtop.android.BuildConfig

private val SettingsPanel = Color(0xFF192328)
private val SettingsTeal = Color(0xFF39C6A5)
private val SettingsMuted = Color(0xFFB0C0C4)
private val SettingsAmber = Color(0xFFFFB45C)

@Composable
internal fun AppSettingsScreen(
    settings: AppSettingsViewModel,
    offlineMaps: OfflineMapPackViewModel,
    watches: MyNodesViewModel,
    radio: RadioViewModel,
    onBack: () -> Unit
) {
    val state by settings.state.collectAsState()
    val map = state.map
    val offline by offlineMaps.state.collectAsState()
    val watch by watches.state.collectAsState()
    val archive by radio.savedTraffic.collectAsState()
    var aboutOpen by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = aboutOpen) { aboutOpen = false }
    if (aboutOpen) {
        AboutScreen(onBack = { aboutOpen = false })
        return
    }
    var confirmReset by rememberSaveable { mutableStateOf(false) }
    var confirmRetention by rememberSaveable { mutableStateOf<Int?>(null) }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, contentDescription = "Back") }
            Column(Modifier.weight(1f)) {
                Text("Application settings", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Text("MeshHalla ${BuildConfig.VERSION_NAME}", color = SettingsMuted, fontSize = 11.sp)
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item(key = "about") {
                OutlinedButton(onClick = { aboutOpen = true }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Info, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("About MeshHalla")
                }
            }
            item {
                SettingsCard("Map") {
                    val basemaps = listOf(BASEMAP_ONLINE to "Online map", BASEMAP_RADIO_ONLY to "Radio-only map") +
                        offline.packs.map { it.id to "Offline · ${it.name}" }
                    val selectedBase = basemaps.firstOrNull { it.first == offline.selectedId }?.second
                        ?: if (offline.loading) "Loading selected map…" else "Unavailable pack (radio-only fallback)"
                    SettingChoice(
                        title = "Basemap",
                        selected = selectedBase,
                        options = basemaps,
                        enabled = !offline.loading && !offline.importing,
                        onChoice = offlineMaps::select
                    )
                    Text("Import or remove offline packs in MAP → Map options. Only the online basemap needs internet.",
                        color = SettingsMuted, fontSize = 11.sp)
                    HorizontalDivider(color = SettingsMuted.copy(alpha = 0.2f))
                    SettingToggle("Nodes / other", map.nodes) { checked -> settings.updateMap { it.copy(nodes = checked) } }
                    SettingToggle("Repeaters", map.repeaters) { checked -> settings.updateMap { it.copy(repeaters = checked) } }
                    SettingToggle("Room servers", map.rooms) { checked -> settings.updateMap { it.copy(rooms = checked) } }
                    SettingToggle("Favorites only", map.favoritesOnly) { checked -> settings.updateMap { it.copy(favoritesOnly = checked) } }
                    if (map.favoriteGroupIds.isNotEmpty()) {
                        TextButton(onClick = { settings.updateMap { it.copy(favoriteGroupIds = emptySet()) } }) {
                            Text("Clear favorite group filters (${map.favoriteGroupIds.size})", color = SettingsTeal)
                        }
                    }
                    Text("Manage and select named favorite groups in MAP → Filters.", color = SettingsMuted, fontSize = 11.sp)
                    SettingToggle("Node labels", map.labels) { checked -> settings.updateMap { it.copy(labels = checked) } }
                    SettingToggle("Packet routes", map.routes) { checked -> settings.updateMap { it.copy(routes = checked) } }
                    Text("Route categories", color = SettingsTeal, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    RouteKind.entries.forEach { kind ->
                        val bit = 1 shl kind.ordinal
                        SettingToggle(kind.title, (map.routeKindMask and bit) != 0) { checked ->
                            settings.updateMap {
                                it.copy(routeKindMask = if (checked) it.routeKindMask or bit else it.routeKindMask and bit.inv())
                            }
                        }
                    }
                    SettingToggle("Expand legend in Tools", map.legend) { checked -> settings.updateMap { it.copy(legend = checked) } }
                    Text("Map menu changes are saved here too. The receiving radio marker stays visible if located.",
                        color = SettingsMuted, fontSize = 11.sp)
                }
            }
            item {
                SettingsCard("Display") {
                    SettingToggle("Compact app header", state.compactHeader,
                        "Show a smaller app header. Settings remains available from the cog or STATUS.") {
                        settings.update { previous -> previous.copy(compactHeader = it) }
                    }
                    SettingToggle("Keep screen awake", state.keepScreenAwake,
                        "Prevents screen timeout while this app is visible. May increase battery use; does not enable background monitoring.") {
                        settings.update { previous -> previous.copy(keepScreenAwake = it) }
                    }
                    SettingToggle("Open Analytics in Saved history", state.openSavedAnalytics,
                        "Default view when opening Analytics; Live session remains available.") {
                        settings.update { previous -> previous.copy(openSavedAnalytics = it) }
                    }
                }
            }
            item {
                SettingsCard("Radio and monitoring") {
                    SettingToggle("Confirm disconnect / reconnect", state.confirmConnectionActions,
                        "Ask before manually ending or replacing the Bluetooth connection from MESH.") {
                        settings.update { previous -> previous.copy(confirmConnectionActions = it) }
                    }
                    SettingChoice(
                        title = "Watched node quiet threshold",
                        selected = quietLabel(watch.thresholdMinutes),
                        options = watchThresholdOptions.map { it to quietLabel(it) },
                        onChoice = watches::setThreshold
                    )
                    Text("Quiet alerts are based on foreground listening. Direct and flood adverts still require an explicit mode selection.",
                        color = SettingsMuted, fontSize = 11.sp)
                }
            }
            item {
                SettingsCard("Traffic storage") {
                    SettingChoice(
                        title = "Saved traffic retention",
                        selected = if (archive.loading) "Loading…" else daysLabel(archive.info.retentionDays),
                        options = TRAFFIC_RETENTION_CHOICES.map { it to daysLabel(it) },
                        enabled = !archive.loading && !archive.busy,
                        onChoice = { days ->
                            if (days < archive.info.retentionDays) confirmRetention = days
                            else if (days != archive.info.retentionDays) radio.setTrafficRetention(days)
                        }
                    )
                    Text("Up to $TRAFFIC_ARCHIVE_LIMIT receptions. Shortening retention permanently removes older saved observations.",
                        color = SettingsMuted, fontSize = 11.sp)
                    if (archive.busy) Text("Updating saved history…", color = SettingsMuted, fontSize = 11.sp)
                    archive.error?.let { Text(it, color = SettingsAmber, fontSize = 11.sp) }
                    Text("Export and clear data in FEED → Analytics → Saved history.", color = SettingsMuted, fontSize = 11.sp)
                }
            }
            item {
                SettingsCard("Diagnostics") {
                    SettingToggle("Expand map diagnostics in Tools", map.diagnostics) { checked ->
                        settings.updateMap { it.copy(diagnostics = checked) }
                    }
                    SettingToggle("Show recent native events in STATUS", state.showRecentProtocolEvents,
                        "Changes display only. All diagnostic logging and explicit exports remain unchanged.") {
                        settings.update { previous -> previous.copy(showRecentProtocolEvents = it) }
                    }
                }
            }
            item {
                SettingsCard("Restore defaults") {
                    Text("Resets map display, app display, connection confirmation and diagnostic preferences. Does not reset basemap, retention, watch threshold or any saved data.",
                        color = SettingsMuted, fontSize = 11.sp)
                    TextButton(onClick = { confirmReset = true }) { Text("Reset app preferences", color = SettingsAmber) }
                }
            }
        }
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("Reset app preferences?") },
            text = { Text("Restore the original map filters, labels, routes and display preferences. No stored nodes, messages, traffic, watches or offline packs will be deleted.") },
            confirmButton = { TextButton(onClick = { confirmReset = false; settings.resetPreferences() }) { Text("Reset") } },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancel") } }
        )
    }

    confirmRetention?.let { days ->
        AlertDialog(
            onDismissRequest = { confirmRetention = null },
            title = { Text("Keep only ${daysLabel(days)}?") },
            text = { Text("Saved receptions older than this period will be removed and cannot be restored by increasing retention later.") },
            confirmButton = { TextButton(onClick = { confirmRetention = null; radio.setTrafficRetention(days) }) { Text("Apply") } },
            dismissButton = { TextButton(onClick = { confirmRetention = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable () -> Unit) {
    Surface(color = SettingsPanel, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(title, color = SettingsTeal, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            content()
        }
    }
}

@Composable
private fun SettingToggle(title: String, checked: Boolean, detail: String? = null, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
            Text(title, color = Color.White, fontSize = 13.sp)
            detail?.let { Text(it, color = SettingsMuted, fontSize = 11.sp) }
        }
        Switch(checked = checked, onCheckedChange = onChange,
            modifier = Modifier.semantics { contentDescription = title })
    }
}

@Composable
private fun <T> SettingChoice(
    title: String,
    selected: String,
    options: List<Pair<T, String>>,
    enabled: Boolean = true,
    onChoice: (T) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Text(title, color = Color.White, fontSize = 13.sp)
    Box(Modifier.fillMaxWidth()) {
        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth(), enabled = enabled) {
            Text(selected, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        DropdownMenu(expanded = expanded && enabled, onDismissRequest = { expanded = false }) {
            options.forEach { (value, label) ->
                DropdownMenuItem(text = { Text(label) }, onClick = { expanded = false; onChoice(value) })
            }
        }
    }
}

private fun daysLabel(days: Int) = "$days day${if (days == 1) "" else "s"}"
private fun quietLabel(minutes: Int) = when {
    minutes == 1440 -> "24 hours"
    minutes >= 60 -> "${minutes / 60} hour${if (minutes == 60) "" else "s"}"
    else -> "$minutes minute${if (minutes == 1) "" else "s"}"
}
