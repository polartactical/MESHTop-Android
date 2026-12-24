package org.meshtop.android.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

private val Panel = Color(0xFF192328)
private val Teal = Color(0xFF39C6A5)
private val Muted = Color(0xFFB0C0C4)
private val Warning = Color(0xFFFFB4AB)

internal fun localBasemapJson(pack: OfflineMapPack?): String {
    val sources = JSONObject()
    val layers = JSONArray().put(JSONObject().apply {
        put("id", "meshtop-background")
        put("type", "background")
        put("paint", JSONObject().put("background-color", "#25343D"))
    })
    if (pack != null) {
        sources.put("meshtop-offline", JSONObject().apply {
            put("type", "raster")
            put("url", "pmtiles://file://${pack.file.absolutePath}")
            put("tileSize", 256)
            val escaped = pack.attribution.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            put("attribution", escaped)
        })
        layers.put(JSONObject().apply {
            put("id", "meshtop-offline-raster")
            put("type", "raster")
            put("source", "meshtop-offline")
        })
    }
    // No external glyphs, sprites, styles or tile URLs: radio-only and local packs
    // can display native annotations and GeoJSON overlays without Internet.
    return JSONObject().put("version", 8).put("name", "MeshHalla local basemap")
        .put("sources", sources).put("layers", layers).toString()
}

private fun bytesText(bytes: Long): String =
    if (bytes >= 1024L * 1024 * 1024) String.format(Locale.ROOT, "%.2f GiB", bytes / (1024.0 * 1024 * 1024))
    else String.format(Locale.ROOT, "%.1f MiB", bytes / (1024.0 * 1024))

@Composable
internal fun OfflineMapPacksDialog(
    state: OfflineMapState,
    styleReady: Boolean,
    renderedId: String?,
    fallbackMessage: String?,
    onSelect: (String) -> Unit,
    onFit: (OfflineMapPack) -> Unit,
    onImport: () -> Unit,
    onCancel: () -> Unit,
    onDelete: (String) -> Unit,
    onCopyRegion: () -> Unit,
    onDismiss: () -> Unit
) {
    var deleteId by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Panel,
        titleContentColor = Color.White,
        textContentColor = Color.White,
        title = { Text("Basemap & offline maps") },
        text = {
            Column(Modifier.heightIn(max = 480.dp).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("Use a local raster PMTiles pack for a map without internet. The radio feed, node markers and route overlays do not need internet.", color = Muted, fontSize = 12.sp)
                TextButton(onClick = { onSelect(BASEMAP_ONLINE) }) {
                    Text(if (state.selectedId == BASEMAP_ONLINE && fallbackMessage == null) "Online map · selected"
                        else if (state.selectedId == BASEMAP_ONLINE) "Retry online map" else "Use online map", color = Teal)
                }
                TextButton(onClick = { onSelect(BASEMAP_RADIO_ONLY) }) {
                    Text(if (state.selectedId == BASEMAP_RADIO_ONLY) "Radio-only · selected" else "Use radio-only map", color = Teal)
                }
                fallbackMessage?.let { Text(it, color = Warning, fontSize = 11.sp) }
                Text("${state.packs.size} imported packs · ${bytesText(state.packs.sumOf { it.sizeBytes })} used · ${bytesText(state.freeBytes)} free", color = Muted, fontSize = 11.sp)
                if (state.loading) Text("Reading map storage…", color = Muted, fontSize = 11.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(enabled = !state.loading && !state.importing, onClick = onImport) {
                        Text("Import PMTiles", color = if (!state.loading && !state.importing) Teal else Muted)
                    }
                    if (state.importing) TextButton(onClick = onCancel) { Text("Cancel import", color = Warning) }
                }
                if (state.importing) Text("Copying ${bytesText(state.copiedBytes)}" +
                    (state.expectedBytes?.let { " / ${bytesText(it)}" } ?: "…"), color = Teal, fontSize = 11.sp)
                state.message?.let { Text(it, color = Muted, fontSize = 11.sp) }
                if (state.packs.isEmpty() && !state.loading) {
                    Text("No offline map packs imported. Make a raster .pmtiles pack using the original MESHTop map pack maker on your computer, copy it to your phone and import it here.", color = Muted, fontSize = 12.sp)
                }
                state.packs.forEach { pack ->
                    val selected = state.selectedId == pack.id
                    androidx.compose.material3.HorizontalDivider(color = Muted.copy(alpha = 0.3f))
                    Text(pack.name + if (selected) " · selected" else "", color = Color.White, fontSize = 14.sp)
                    Text("${bytesText(pack.sizeBytes)} · zoom ${pack.header.minZoom}–${pack.header.maxZoom}" +
                        (if (pack.header.addressedTiles > 0L) " · ${pack.header.addressedTiles} tiles" else ""), color = Muted, fontSize = 11.sp)
                    Text(String.format(Locale.ROOT, "%.3f, %.3f to %.3f, %.3f",
                        pack.header.south, pack.header.west, pack.header.north, pack.header.east), color = Muted, fontSize = 10.sp)
                    Text(pack.attribution, color = Muted, fontSize = 9.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        TextButton(onClick = { onSelect(pack.id) }) {
                            Text(if (selected && fallbackMessage == null) "Selected" else "Use map", color = Teal)
                        }
                        TextButton(enabled = selected && styleReady && renderedId == pack.id, onClick = { onFit(pack) }) {
                            Text("Fit pack", color = if (selected && styleReady && renderedId == pack.id) Teal else Muted)
                        }
                        val canDelete = !selected && renderedId != pack.id && styleReady && !state.loading && !state.importing
                        TextButton(enabled = canDelete, onClick = { deleteId = pack.id }) {
                            Text("Delete", color = if (canDelete) Warning else Muted)
                        }
                    }
                    if (selected) Text("Switch basemaps before deleting this pack.", color = Muted, fontSize = 10.sp)
                }
                Text("Prepare a region", color = Teal, fontSize = 13.sp)
                Text("Zoom to the region you need, then copy a command for the original MESHTop tools/mappack folder. The PC tool creates the raster pack. No bulk tile download is started by this app.", color = Muted, fontSize = 11.sp)
                TextButton(enabled = styleReady, onClick = onCopyRegion) { Text("Copy visible-region command", color = Teal) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close", color = Teal) } }
    )
    state.packs.firstOrNull { it.id == deleteId }?.let { pack ->
        AlertDialog(
            onDismissRequest = { deleteId = null },
            containerColor = Panel,
            titleContentColor = Color.White,
            textContentColor = Color.White,
            title = { Text("Delete offline pack?") },
            text = { Text("Remove the app's private copy of ${pack.name}? The original document, saved nodes, messages and favorites are not affected.") },
            confirmButton = { TextButton(onClick = { deleteId = null; onDelete(pack.id) }) { Text("Delete", color = Warning) } },
            dismissButton = { TextButton(onClick = { deleteId = null }) { Text("Cancel", color = Teal) } }
        )
    }
}
