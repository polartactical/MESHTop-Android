package org.meshtop.android.ui.screens

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.DateFormat
import java.util.Date
import java.util.Locale

private val WatchPanel = Color(0xFF192328)
private val WatchTeal = Color(0xFF39C6A5)
private val WatchMuted = Color(0xFF91A4AA)
private val WatchAmber = Color(0xFFFFB45C)

private enum class NodeListFilter(val title: String) {
    WATCHED("Watched"), FAVORITES("Favorites"), KNOWN("Known")
}

private data class WatchRow(
    val key: String,
    val name: String,
    val role: Int,
    val heardAt: Long,
    val contactAdvertAt: Long,
    val signal: NodeSignalSample?,
    val watched: Boolean,
    val favorite: Boolean,
    val currentContact: Boolean,
    val hasLocation: Boolean,
    val activity: WatchActivity
)

private fun roleName(role: Int): String = when (role) {
    1 -> "Node"
    2 -> "Repeater"
    3 -> "Room server"
    else -> "Unknown role"
}

private fun timeText(stamp: Long): String =
    if (stamp > 0) DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(stamp))
    else "Unknown"

private fun thresholdText(minutes: Int): String = when {
    minutes < 60 -> "$minutes min"
    minutes < 1440 -> "${minutes / 60} h"
    else -> "${minutes / 1440} day"
}

@Composable
internal fun MyNodesScreen(vm: MyNodesViewModel) {
    val state by vm.state.collectAsState()
    var filter by rememberSaveable {
        mutableStateOf(if (state.watched.isEmpty()) NodeListFilter.KNOWN.name else NodeListFilter.WATCHED.name)
    }
    var query by rememberSaveable { mutableStateOf("") }
    var thresholdMenu by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val favoritePrefs = remember(context) {
        context.getSharedPreferences("meshtop_map_favorites", Context.MODE_PRIVATE)
    }
    fun readFavorites() = favoritePrefs.all.mapNotNull { (key, value) ->
        val normalized = watchKey(key)
        if (value is Boolean && normalized != null) normalized to value else null
    }.toMap()
    var favoriteOverrides by remember(favoritePrefs) { mutableStateOf(readFavorites()) }
    DisposableEffect(favoritePrefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            favoriteOverrides = readFavorites()
        }
        favoritePrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { favoritePrefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    val rows = remember(state.watched, state.candidates, state.thresholdMinutes, state.monitor,
        state.elapsed, favoriteOverrides) {
        val byKey = state.candidates.associateBy { it.key }
        val watches = state.watched.associateBy { it.key }
        (watches.keys + byKey.keys).map { key ->
            val known = byKey[key]
            val watched = watches[key]
            val merged = if (watched != null && known != null) mergeWatch(watched, known) else watched
            WatchRow(
                key = key,
                name = (known?.name?.takeIf { it.isNotBlank() } ?: merged?.name.orEmpty())
                    .ifBlank { "Node ${key.take(12)}" },
                role = known?.role?.takeIf { it in 1..3 } ?: merged?.role ?: 0,
                heardAt = maxOf(known?.lastHeardAt ?: 0L, merged?.lastHeardAt ?: 0L),
                contactAdvertAt = maxOf(known?.lastContactAdvertAt ?: 0L, merged?.lastContactAdvertAt ?: 0L),
                signal = merged?.latestSignal ?: known?.latestSignal,
                watched = watched != null,
                favorite = favoriteOverrides[key] ?: known?.radioFavorite ?: false,
                currentContact = known?.currentContact == true,
                hasLocation = known?.hasLocation == true,
                activity = state.monitor.activity(key, state.elapsed, state.thresholdMinutes)
            )
        }
    }
    val visible = remember(rows, filter, query) {
        rows.asSequence().filter { row ->
            when (filter) {
                NodeListFilter.WATCHED.name -> row.watched
                NodeListFilter.FAVORITES.name -> row.favorite
                else -> true
            }
        }.filter { row ->
            query.isBlank() || row.name.contains(query.trim(), ignoreCase = true) ||
                row.key.contains(query.trim(), ignoreCase = true) ||
                roleName(row.role).contains(query.trim(), ignoreCase = true)
        }.sortedWith(compareByDescending<WatchRow> { it.activity == WatchActivity.QUIET && it.watched }
            .thenByDescending { it.watched }.thenByDescending { it.favorite }
            .thenByDescending { it.heardAt }.thenBy { it.name.lowercase() }.thenBy { it.key })
            .toList()
    }

    // One scroll container includes controls and list so short landscape windows
    // never get stuck with an immovable header.
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(bottom = 12.dp)
    ) {
        item(key = "header") {
            Text("MY NODES", color = WatchTeal, fontSize = 13.sp,
                fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
        }
        item(key = "monitor") {
            Surface(color = WatchPanel, shape = RoundedCornerShape(12.dp)) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("${state.watched.size} watched · ${state.quietCount} quiet",
                                color = Color.White, fontWeight = FontWeight.Bold)
                            Text(
                                if (state.foreground && state.connected) "Listening for radio adverts"
                                else "Monitoring paused — radio not ready or app not active",
                                color = WatchMuted, fontSize = 12.sp
                            )
                        }
                        if (state.quietCount > 0) Icon(Icons.Default.Warning, contentDescription = "Quiet nodes",
                            tint = WatchAmber)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Quiet after:", color = WatchMuted, modifier = Modifier.weight(1f))
                        Box {
                            OutlinedButton(onClick = { thresholdMenu = true }) {
                                Text(thresholdText(state.thresholdMinutes))
                            }
                            DropdownMenu(expanded = thresholdMenu, onDismissRequest = { thresholdMenu = false }) {
                                watchThresholdOptions.forEach { minutes ->
                                    DropdownMenuItem(text = { Text(thresholdText(minutes)) }, onClick = {
                                        vm.setThreshold(minutes)
                                        thresholdMenu = false
                                    })
                                }
                            }
                        }
                    }
                    Text(
                        "Quiet means no identifiable advert during the active listening interval, not proof the node is offline. " +
                            "Listening restarts after a disconnect or when returning to the app.",
                        color = WatchMuted, fontSize = 11.sp
                    )
                    state.error?.let { Text(it, color = WatchAmber, fontSize = 12.sp) }
                }
            }
        }
        item(key = "filters") {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                NodeListFilter.entries.forEach { choice ->
                    FilterChip(
                        selected = filter == choice.name, onClick = { filter = choice.name },
                        label = { Text(choice.title, fontSize = 12.sp) }
                    )
                }
            }
            OutlinedTextField(
                value = query, onValueChange = { query = it },
                label = { Text("Search name, role or public key") },
                singleLine = true, modifier = Modifier.fillMaxWidth()
            )
        }
        if (visible.isEmpty()) {
            item(key = "empty") {
                Text(
                    when {
                        query.isNotBlank() -> "No matching nodes."
                        filter == NodeListFilter.WATCHED.name -> "No watched nodes. Select Known or Favorites to add a watch."
                        filter == NodeListFilter.FAVORITES.name -> "No known favorites. Mark a node as favorite on the map."
                        else -> "No known nodes. Connect a radio or wait for an advert."
                    },
                    color = WatchMuted, modifier = Modifier.padding(12.dp)
                )
            }
        }
        items(visible, key = { it.key }) { row ->
            WatchNodeCard(row, onToggle = { vm.toggleWatch(row.key) })
        }
    }
}

@Composable
private fun WatchNodeCard(row: WatchRow, onToggle: () -> Unit) {
    val activityLabel = when (row.activity) {
        WatchActivity.QUIET -> "Quiet"
        WatchActivity.RECENT -> "Advert received"
        WatchActivity.LISTENING -> "Listening"
        WatchActivity.PAUSED -> "Paused"
    }
    val activityColor = when (row.activity) {
        WatchActivity.QUIET -> WatchAmber
        WatchActivity.RECENT -> WatchTeal
        else -> WatchMuted
    }
    Surface(color = WatchPanel, shape = RoundedCornerShape(12.dp)) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (row.favorite) {
                            Icon(Icons.Default.Star, "Favorite", tint = WatchTeal, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                        }
                        Text(row.name, color = Color.White, fontWeight = FontWeight.Bold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text("${roleName(row.role)} · ${row.key.take(12)}", color = WatchMuted, fontSize = 11.sp)
                }
                TextButton(onClick = onToggle, modifier = Modifier.semantics {
                    contentDescription = "${if (row.watched) "Unwatch" else "Watch"} ${row.name}"
                }) { Text(if (row.watched) "Unwatch" else "Watch") }
            }
            if (row.watched) {
                Text(activityLabel, color = activityColor, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
            Text(
                (if (row.currentContact) "Radio contact" else "Saved / heard node") +
                    if (row.hasLocation) " · Located" else " · No known location",
                color = WatchMuted, fontSize = 11.sp
            )
            Text("Last advert heard: ${timeText(row.heardAt)}", fontSize = 12.sp)
            Text("Radio contact advert: ${timeText(row.contactAdvertAt)}", color = WatchMuted, fontSize = 11.sp)
            row.signal?.let { sample ->
                Text(
                    "Last RF hop: ${sample.rssi} dBm · ${String.format(Locale.ROOT, "%.1f", sample.snr)} dB SNR" +
                        if (sample.flood) " · Flood" else " · Direct",
                    color = WatchMuted, fontSize = 11.sp
                )
                Text("Signal at: ${timeText(sample.receivedAt)}", color = WatchMuted, fontSize = 10.sp)
            }
        }
    }
}
