package org.meshtop.android.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.TextButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.maplibre.android.MapLibre
import org.maplibre.android.annotations.Icon
import org.maplibre.android.annotations.IconFactory
import org.maplibre.android.annotations.MarkerOptions
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory.lineColor
import org.maplibre.android.style.layers.PropertyFactory.lineOpacity
import org.maplibre.android.style.layers.PropertyFactory.lineWidth
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import org.meshtop.android.BuildConfig
import java.text.DateFormat
import java.util.Date

private const val MAP_STYLE = "https://tiles.openfreemap.org/styles/fiord"
private const val PATH_SOURCE = "meshtop-heard-packet-paths"

private val MapPanel = Color(0xE6192328)
private val MapTeal = Color(0xFF39C6A5)
private val MapMuted = Color(0xFFB0C0C4)

private enum class NodeRole(val title: String, val glyph: String, val color: String) {
    NODE("Node", "N", "#1769C4"),
    REPEATER("Repeater", "R", "#C75A11"),
    ROOM("Room server", "S", "#783EB7"),
    UNKNOWN("Unknown role", "?", "#596B79");

    companion object {
        fun fromType(type: Int): NodeRole = when (type) {
            1 -> NODE
            2 -> REPEATER
            3 -> ROOM
            else -> UNKNOWN
        }
    }
}

private const val FAVORITE_COLOR = "#148447"

private data class MapNode(
    val key: String,
    val name: String,
    val latitude: Double,
    val longitude: Double,
    val role: NodeRole,
    val favorite: Boolean,
    val origin: String,
    val cached: Boolean,
    val locationAt: Long
)

private data class MapPacketPath(
    val packetId: Long,
    val points: List<LatLng>
)

@Composable
fun LiveMapScreen(vm: RadioViewModel) {
    val snapshot by vm.snapshot.collectAsState()
    val archive by vm.nodeArchive.collectAsState()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // Map favorites are device-local overrides. Until explicitly changed on the map,
    // inherit the radio's contact favorite flag. Advert-only nodes use the same key store.
    val favoritePrefs = remember(context) {
        context.getSharedPreferences("meshtop_map_favorites", Context.MODE_PRIVATE)
    }
    var favoriteOverrides by remember(favoritePrefs) {
        mutableStateOf(favoritePrefs.all.mapNotNull { (key, value) ->
            (value as? Boolean)?.let { key to it }
        }.toMap())
    }
    var showNodes by rememberSaveable { mutableStateOf(true) }
    var showRepeaters by rememberSaveable { mutableStateOf(true) }
    var showRooms by rememberSaveable { mutableStateOf(true) }
    var favoritesOnly by rememberSaveable { mutableStateOf(false) }
    var selectedKey by remember { mutableStateOf<String?>(null) }
    val mapPrefs = remember(context) {
        context.getSharedPreferences("meshtop_map_options", Context.MODE_PRIVATE)
    }
    var showNames by remember(mapPrefs) {
        mutableStateOf(mapPrefs.getBoolean("show_node_names", false))
    }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var storageOpen by rememberSaveable { mutableStateOf(false) }
    var activityKey by remember { mutableStateOf<String?>(null) }
    var forgetKey by remember { mutableStateOf<String?>(null) }
    // Keep an explicit search focus through subsequent live adverts until Fit visible is tapped.
    var searchFocused by remember { mutableStateOf(false) }

    val removalCutoffs = remember(archive.forgottenAt, snapshot.contactRemovals) {
        mergeRemovalCutoffs(archive.forgottenAt, snapshot.contactRemovals)
    }
    val currentRecords = remember(snapshot.stateName, snapshot.contacts, snapshot.heardPackets, removalCutoffs) {
        locatedNodesFromSnapshot(snapshot, removalCutoffs)
    }
    val nodes = remember(currentRecords, archive.nodes, favoriteOverrides, snapshot.stateName, snapshot.contacts, removalCutoffs) {
        val currentByKey = currentRecords.associateBy { it.key }
        val contactsByKey = if (snapshot.stateName == "Connected") {
            snapshot.contacts.associateBy { it.key.trim().lowercase() }
        } else emptyMap()
        val byKey = archive.nodes.filter { afterForget(it.key, it.locationAt, removalCutoffs) }
            .associateBy { it.key }.toMutableMap()
        currentRecords.forEach { record ->
            val previous = byKey[record.key]
            byKey[record.key] = if (previous == null) record else mergeLocatedNode(previous, record)
        }
        byKey.values.sortedBy { it.key }.map { record ->
            val current = currentByKey[record.key]
            // "Current" means the connected radio reports these coordinates, not
            // necessarily that the node transmitted recently. A newer saved location
            // or any location missing from the radio is explicitly marked cached.
            val cached = current == null ||
                current.latitude != record.latitude || current.longitude != record.longitude
            MapNode(
                record.key, record.name.ifBlank { record.key.take(8) },
                record.latitude, record.longitude, NodeRole.fromType(record.role),
                favoriteOverrides[record.key] ?: contactsByKey[record.key]?.favorite
                    ?: record.radioFavorite ?: false,
                record.source, cached, record.locationAt
            )
        }
    }

    val visibleNodes = remember(nodes, showNodes, showRepeaters, showRooms, favoritesOnly) {
        nodes.filter { node ->
            val roleEnabled = when (node.role) {
                NodeRole.NODE, NodeRole.UNKNOWN -> showNodes
                NodeRole.REPEATER -> showRepeaters
                NodeRole.ROOM -> showRooms
            }
            roleEnabled && (!favoritesOnly || node.favorite)
        }
    }

    // Flood paths store repeater key hashes, sender-side first. A one-hop packet still
    // describes a drawable route when its advertised sender has a known location:
    // sender -> repeater. Never guess when a hop hash is missing or ambiguous.
    val packetsWithHops = remember(snapshot.stateName, snapshot.heardPackets) {
        if (snapshot.stateName == "Connected") {
            snapshot.heardPackets.count { it.flood && it.hops.isNotEmpty() }
        } else 0
    }
    // Stored coordinates are not evidence of a current route. Keep the path
    // resolver restricted to the connected radio's current snapshot.
    val paths = remember(snapshot.stateName, snapshot.heardPackets, currentRecords) {
        if (snapshot.stateName != "Connected") return@remember emptyList<MapPacketPath>()
        snapshot.heardPackets.mapNotNull { packet ->
            if (!packet.flood || packet.hops.isEmpty()) return@mapNotNull null
            val resolvedHops = packet.hops.map { hop ->
                currentRecords.filter { it.key.startsWith(hop, ignoreCase = true) }
            }
            if (resolvedHops.any { it.size != 1 }) return@mapNotNull null

            val routePoints = buildList {
                // Advert packets identify the originating node; include it before the
                // sender-side-first repeater hashes when that node is geolocated.
                if (packet.key.isNotBlank()) {
                    currentRecords.firstOrNull { it.key.equals(packet.key, ignoreCase = true) }?.let { sender ->
                        add(LatLng(sender.latitude, sender.longitude))
                    }
                }
                resolvedHops.forEach { matches ->
                    val repeater = matches.single()
                    add(LatLng(repeater.latitude, repeater.longitude))
                }
            }.distinct()

            // A single hop without a located sender is only one point, not a path.
            if (routePoints.size < 2) return@mapNotNull null
            MapPacketPath(packet.id, routePoints)
        }.distinctBy { it.packetId to it.points }.takeLast(60)
    }

    val mapView = remember(context) {
        MapLibre.getInstance(context)
        MapView(context).apply { onCreate(null) }
    }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var styleReady by remember { mutableStateOf(false) }
    var framedSignature by remember { mutableStateOf("") }
    var renderDiagnostics by remember { mutableStateOf("Waiting for camera idle…") }
    var showDiagnostics by rememberSaveable { mutableStateOf(false) }
    var markerKeys by remember { mutableStateOf<Map<Long, String>>(emptyMap()) }
    // Reuse each icon variant across all markers to avoid allocating a bitmap per node.
    val markerIcons = remember(mapView) {
        NodeRole.values().flatMap { role ->
            listOf(false, true).flatMap { favorite ->
                listOf(false, true).map { cached ->
                    Triple(role, favorite, cached) to createNodeIcon(context, role, favorite, cached)
                }
            }
        }.toMap()
    }
    var nodeUpdates by remember { mutableStateOf(0) }

    DisposableEffect(lifecycleOwner, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) mapView.onStart()
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) mapView.onResume()
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) mapView.onPause()
            if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) mapView.onStop()
            mapView.onDestroy()
        }
    }

    LaunchedEffect(mapView) {
        mapView.getMapAsync { readyMap ->
            map = readyMap
            readyMap.uiSettings.isAttributionEnabled = true
            readyMap.setStyle(Style.Builder().fromUri(MAP_STYLE)) { style ->
                style.addSource(GeoJsonSource(PATH_SOURCE, FeatureCollection.fromFeatures(emptyArray<Feature>())))
                style.addLayer(
                    LineLayer("meshtop-packet-lines", PATH_SOURCE).withProperties(
                        lineColor("#39C6A5"),
                        lineWidth(2.5f),
                        lineOpacity(0.72f)
                    )
                )
                styleReady = true
            }
        }
    }

    DisposableEffect(map, styleReady) {
        val activeMap = map
        if (activeMap == null || !styleReady) {
            onDispose { }
        } else {
            activeMap.setOnMarkerClickListener { marker ->
                val key = markerKeys[marker.id]
                if (key != null) {
                    selectedKey = key
                    true
                } else {
                    false
                }
            }
            onDispose { activeMap.setOnMarkerClickListener(null) }
        }
    }

    val nodeSignature = remember(nodes) {
        nodes.sortedBy { it.key }.joinToString("|") { "${it.key}:${it.latitude}:${it.longitude}" }
    }

    // A new timestamp/source alone does not require a native annotation refresh.
    val markerNodes = remember(visibleNodes) {
        visibleNodes.map { it.copy(locationAt = 0L, origin = "") }
    }
    LaunchedEffect(map, styleReady, markerNodes, markerIcons) {
        if (!styleReady) return@LaunchedEffect
        val activeMap = map ?: return@LaunchedEffect
        // Keep the native annotation path that made real nodes visible in PR #15.
        activeMap.markers.toList().forEach { activeMap.removeMarker(it) }
        val keys = mutableMapOf<Long, String>()
        markerNodes.forEach { node ->
            val marker = activeMap.addMarker(
                MarkerOptions()
                    .position(LatLng(node.latitude, node.longitude))
                    .title(node.name)
                    .icon(markerIcons.getValue(Triple(node.role, node.favorite, node.cached)))
            )
            keys[marker.id] = node.key
        }
        markerKeys = keys.toMap()
        nodeUpdates++
    }

    DisposableEffect(map, styleReady, mapView, nodeUpdates, showDiagnostics) {
        val activeMap = map
        if (activeMap == null || !styleReady) {
            onDispose { }
        } else {
            val listener = MapLibreMap.OnCameraIdleListener {
                val camera = activeMap.cameraPosition
                val markers = activeMap.markers
                val inViewport = markers.count { marker ->
                    val point = activeMap.projection.toScreenLocation(marker.position)
                    point.x >= 0f && point.x < mapView.width.toFloat() &&
                        point.y >= 0f && point.y < mapView.height.toFloat()
                }
                renderDiagnostics = buildString {
                    append("Registered annotations: ${markers.size} · in viewport: $inViewport · zoom ${"%.1f".format(camera.zoom)}")
                    camera.target?.let { append("\nCamera: ${"%.4f".format(it.latitude)}, ${"%.4f".format(it.longitude)}") }
                    if (showDiagnostics) {
                        markers.forEach { marker ->
                            val position = marker.position
                            val point = activeMap.projection.toScreenLocation(position)
                            append("\n${marker.title}: ${"%.5f".format(position.latitude)}, ${"%.5f".format(position.longitude)} · px ${point.x.toInt()}, ${point.y.toInt()}")
                        }
                    }
                }
            }
            activeMap.addOnCameraIdleListener(listener)
            listener.onCameraIdle()
            onDispose { activeMap.removeOnCameraIdleListener(listener) }
        }
    }

    LaunchedEffect(map, styleReady, paths) {
        if (!styleReady) return@LaunchedEffect
        val pathFeatures = paths.map { path ->
            Feature.fromGeometry(
                LineString.fromLngLats(path.points.map { Point.fromLngLat(it.longitude, it.latitude) })
            ).apply { addNumberProperty("packet_id", path.packetId) }
        }
        map?.style?.getSourceAs<GeoJsonSource>(PATH_SOURCE)
            ?.setGeoJson(FeatureCollection.fromFeatures(pathFeatures))
    }

    // Filter changes, labels and favorites do not move the camera. Once a search
    // result has been focused, new geometry will not pull the camera away either.
    LaunchedEffect(map, styleReady, nodeSignature) {
        val activeMap = map ?: return@LaunchedEffect
        if (!styleReady) return@LaunchedEffect
        if (nodes.isEmpty()) {
            framedSignature = ""
            searchFocused = false
        } else if (!searchFocused && nodeSignature != framedSignature) {
            fitMapNodes(activeMap, mapView, nodes)
            framedSignature = nodeSignature
        }
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())

        if (showNames && styleReady && map != null) {
            // A non-interactive overlay: the original native icons remain untouched and
            // all marker taps/pan/zoom gestures still go to MapLibre.
            map?.let { activeMap ->
                MapNodeNameOverlay(activeMap, visibleNodes, modifier = Modifier.fillMaxSize())
            }
        }

        Surface(
            color = MapPanel,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.align(Alignment.TopStart).padding(10.dp)
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
                Text("LIVE RADIO MAP · ${BuildConfig.VERSION_NAME}", color = MapTeal, fontSize = 11.sp)
                Text(
                    "${visibleNodes.size} of ${nodes.size} located nodes shown · ${paths.size} resolved paths · ${snapshot.heardPackets.size} heard packets",
                    color = Color.White,
                    fontSize = 12.sp
                )
                Text(
                    "${nodes.count { !it.cached }} current radio · ${nodes.count { it.cached }} cached · ${archive.nodes.size} saved",
                    color = MapMuted,
                    fontSize = 11.sp
                )
                Text(
                    if (snapshot.stateName == "Connected") "RADIO CONNECTED" else "RADIO DISCONNECTED",
                    color = MapMuted,
                    fontSize = 9.sp
                )
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    TextButton(
                        enabled = styleReady && nodes.isNotEmpty(),
                        onClick = { searchOpen = true }
                    ) { Text("Search", color = if (styleReady && nodes.isNotEmpty()) MapTeal else MapMuted, fontSize = 12.sp) }
                    TextButton(onClick = {
                        showNames = !showNames
                        mapPrefs.edit().putBoolean("show_node_names", showNames).apply()
                    }) {
                        Text(if (showNames) "Labels: on" else "Labels: off", color = MapTeal, fontSize = 12.sp)
                    }
                    TextButton(
                        enabled = styleReady && visibleNodes.isNotEmpty(),
                        onClick = {
                            map?.let { activeMap ->
                                fitMapNodes(activeMap, mapView, visibleNodes)
                                searchFocused = false
                                framedSignature = nodeSignature
                            }
                        }
                    ) { Text("Fit visible", color = if (styleReady && visibleNodes.isNotEmpty()) MapTeal else MapMuted, fontSize = 12.sp) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(
                        if (showDiagnostics) "Hide diagnostics ▲" else "Show diagnostics ▼",
                        color = MapTeal, fontSize = 11.sp,
                        modifier = Modifier.clickable { showDiagnostics = !showDiagnostics }.padding(vertical = 6.dp)
                    )
                    Text(
                        "Storage",
                        color = MapTeal, fontSize = 11.sp,
                        modifier = Modifier.clickable { storageOpen = true }.padding(vertical = 6.dp)
                    )
                }
                if (archive.loading) {
                    Text("Loading saved nodes…", color = MapMuted, fontSize = 10.sp)
                }
                archive.error?.let { Text(it, color = Color(0xFFFFB4AB), fontSize = 10.sp) }
                if (showDiagnostics) {
                    Column(Modifier.heightIn(max = 150.dp).verticalScroll(rememberScrollState())) {
                        Text(
                            if (styleReady) "Map style loaded" else "Waiting for map style…",
                            color = MapMuted, fontSize = 10.sp
                        )
                        Text("Native markers expected: ${visibleNodes.size} · refreshes: $nodeUpdates", color = MapMuted, fontSize = 10.sp)
                        Text(renderDiagnostics, color = MapMuted, fontSize = 10.sp)
                        if (paths.isEmpty()) {
                            Text(
                                if (packetsWithHops == 0) "No flooded packets with repeater-hop data heard yet."
                                else "Hop data heard, but no route with at least two uniquely located nodes could be resolved.",
                                color = MapMuted, fontSize = 10.sp
                            )
                        }
                    }
                }
            }
        }

        // The filter controls double as a compact marker legend.
        Surface(
            color = MapPanel,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.align(Alignment.BottomStart).padding(start = 10.dp, end = 10.dp, bottom = 30.dp)
        ) {
            Column(Modifier.padding(horizontal = 9.dp, vertical = 3.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    MapFilter("Nodes / other", NodeRole.NODE.glyph, NodeRole.NODE.color, showNodes) { showNodes = !showNodes }
                    MapFilter("Repeaters", NodeRole.REPEATER.glyph, NodeRole.REPEATER.color, showRepeaters) { showRepeaters = !showRepeaters }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    MapFilter("Room servers", NodeRole.ROOM.glyph, NodeRole.ROOM.color, showRooms) { showRooms = !showRooms }
                    MapFilter("Favorites only", "★", FAVORITE_COLOR, favoritesOnly) { favoritesOnly = !favoritesOnly }
                }
                Text("C cached location · ★ favorite · ? unknown", color = MapMuted, fontSize = 9.sp,
                    modifier = Modifier.padding(bottom = 4.dp))
            }
        }

        if (nodes.isEmpty()) {
            Surface(
                color = MapPanel,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.align(Alignment.Center).padding(24.dp)
            ) {
                Text(
                    if (archive.loading) "Loading stored map nodes…"
                    else "No stored or current node coordinates. Connect a radio to populate the map from geolocated contacts and adverts.",
                    color = Color.White,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(16.dp)
                )
            }
        } else if (visibleNodes.isEmpty()) {
            Surface(
                color = MapPanel,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.align(Alignment.Center).padding(24.dp)
            ) {
                Text(
                    "No nodes match these filters.",
                    color = Color.White,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(16.dp)
                )
            }
        }
    }

    if (storageOpen) {
        AlertDialog(
            onDismissRequest = { storageOpen = false },
            containerColor = Color(0xFF192328),
            titleContentColor = Color.White,
            textContentColor = Color.White,
            title = { Text("Stored map nodes") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${archive.nodes.size} saved locations · ${archive.signalHistory.values.sumOf { it.size }} signal samples.")
                    Text(
                        "Clearing deletes saved locations and signal history. Nodes currently reported by the connected radio remain on the map. New or changed observations can be saved again. Map favorites and chat history are kept.",
                        color = MapMuted, fontSize = 12.sp
                    )
                    if (archive.loading || archive.clearing) {
                        Text(if (archive.clearing) "Clearing…" else "Loading…", color = MapMuted)
                    }
                    archive.error?.let { Text(it, color = Color(0xFFFFB4AB), fontSize = 12.sp) }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !archive.loading && !archive.clearing &&
                        (archive.nodes.isNotEmpty() || archive.error != null),
                    onClick = vm::clearStoredNodes
                ) { Text("Clear stored nodes", color = Color(0xFFFFB4AB)) }
            },
            dismissButton = {
                TextButton(onClick = { storageOpen = false }) { Text("Close", color = MapTeal) }
            }
        )
    }

    if (searchOpen) {
        NodeSearchDialog(
            nodes = visibleNodes,
            locatedCount = nodes.size,
            onDismiss = { searchOpen = false },
            onSelect = { node ->
                searchOpen = false
                map?.let { activeMap ->
                    searchFocused = true
                    framedSignature = nodeSignature
                    activeMap.animateCamera(
                        CameraUpdateFactory.newLatLngZoom(
                            LatLng(node.latitude, node.longitude),
                            maxOf(13.0, activeMap.cameraPosition.zoom)
                        )
                    )
                }
            }
        )
    }

    LaunchedEffect(nodes, selectedKey) {
        if (selectedKey != null && nodes.none { it.key == selectedKey }) selectedKey = null
    }
    LaunchedEffect(nodes, activityKey, forgetKey) {
        if (activityKey != null && nodes.none { it.key == activityKey }) activityKey = null
        if (forgetKey != null && nodes.none { it.key == forgetKey }) forgetKey = null
    }
    nodes.firstOrNull { it.key == selectedKey }?.let { node ->
        val latestSignal = archive.signalHistory[node.key]?.firstOrNull()
        AlertDialog(
            onDismissRequest = { selectedKey = null },
            containerColor = Color(0xFF192328),
            titleContentColor = Color.White,
            textContentColor = Color.White,
            title = { Text(node.name) },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(node.role.title + if (node.favorite) " · ★ Favorite" else "")
                    Text("Coordinates: ${"%.5f".format(node.latitude)}, ${"%.5f".format(node.longitude)}")
                    Text("Public key: ${node.key.take(12)}${if (node.key.length > 12) "…" else ""}")
                    Text(if (node.cached) "Cached · last known location" else "Current radio location", color = MapMuted)
                    Text("Location source: ${node.origin}", color = MapMuted)
                    if (node.locationAt > 0L) {
                        Text("Location timestamp: ${DateFormat.getDateTimeInstance().format(Date(node.locationAt))}",
                            color = MapMuted, fontSize = 11.sp)
                    } else {
                        Text("Location timestamp: unknown", color = MapMuted, fontSize = 11.sp)
                    }
                    if (latestSignal != null) {
                        Text("Last heard: ${formatNodeTime(latestSignal.receivedAt)}", color = MapMuted, fontSize = 11.sp)
                        Text("Receiver: ${latestSignal.rssi} dBm · ${"%.1f".format(latestSignal.snr)} dB SNR",
                            color = Color.White, fontSize = 12.sp)
                    } else {
                        Text("Last heard: no saved advert readings", color = MapMuted, fontSize = 11.sp)
                    }
                    TextButton(onClick = {
                        selectedKey = null
                        activityKey = node.key
                    }) { Text("Activity & signal history", color = MapTeal) }
                    if (node.cached) {
                        TextButton(onClick = {
                            selectedKey = null
                            forgetKey = node.key
                        }) { Text("Forget cached node", color = Color(0xFFFFB4AB)) }
                    }
                    Text("Map favorites are saved on this device.", color = MapMuted, fontSize = 11.sp)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val favorite = !node.favorite
                    favoritePrefs.edit().putBoolean(node.key, favorite).apply()
                    favoriteOverrides = favoriteOverrides + (node.key to favorite)
                    selectedKey = null
                }) {
                    Text(if (node.favorite) "Remove favorite" else "Add favorite", color = MapTeal)
                }
            },
            dismissButton = {
                TextButton(onClick = { selectedKey = null }) { Text("Close", color = MapMuted) }
            }
        )
    }
    nodes.firstOrNull { it.key == activityKey }?.let { node ->
        NodeActivityDialog(node, archive.signalHistory[node.key].orEmpty()) { activityKey = null }
    }

    nodes.firstOrNull { it.key == forgetKey }?.let { node ->
        AlertDialog(
            onDismissRequest = { forgetKey = null },
            containerColor = Color(0xFF192328),
            titleContentColor = Color.White,
            textContentColor = Color.White,
            title = { Text("Forget cached node?") },
            text = {
                Text("Remove ${node.name}'s saved location and signal history from this device? " +
                    "This does not remove a radio contact or the local favorite preference. " +
                    "A new valid advert can rediscover the node.")
            },
            confirmButton = {
                TextButton(onClick = {
                    forgetKey = null
                    vm.forgetStoredNode(node.key)
                }) { Text("Forget node", color = Color(0xFFFFB4AB)) }
            },
            dismissButton = {
                TextButton(onClick = { forgetKey = null }) { Text("Cancel", color = MapTeal) }
            }
        )
    }

}

private fun formatNodeTime(at: Long): String =
    DateFormat.getDateTimeInstance().format(Date(at))

@Composable
private fun NodeActivityDialog(
    node: MapNode,
    samples: List<NodeSignalSample>,
    onDismiss: () -> Unit
) {
    val latest = samples.firstOrNull()
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF192328),
        titleContentColor = Color.White,
        textContentColor = Color.White,
        title = { Text("${node.name} · activity", maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("${node.role.title} · ${samples.size} retained receptions",
                    color = MapTeal, fontSize = 12.sp)
                if (latest == null) {
                    Text("No signal readings yet. Measurements are recorded when this app hears an advert for a located node.",
                        color = MapMuted, fontSize = 12.sp)
                } else {
                    Text("Last heard: ${formatNodeTime(latest.receivedAt)}", color = Color.White, fontSize = 12.sp)
                    Text("Latest RSSI: ${latest.rssi} dBm  ·  SNR: ${"%.1f".format(latest.snr)} dB",
                        color = Color.White, fontSize = 12.sp)
                    Text("RSSI range: ${samples.minOf { it.rssi }} to ${samples.maxOf { it.rssi }} dBm",
                        color = MapMuted, fontSize = 11.sp)
                    Text("Receiver readings describe the last RF hop, not necessarily the originating node for relayed traffic.",
                        color = MapMuted, fontSize = 11.sp)
                    LazyColumn(Modifier.heightIn(max = 240.dp)) {
                        items(samples) { sample ->
                            Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                                Text(formatNodeTime(sample.receivedAt), color = MapMuted, fontSize = 11.sp)
                                Text("${sample.rssi} dBm · ${"%.1f".format(sample.snr)} dB SNR · ${if (sample.flood) "Flood" else "Direct"}",
                                    color = Color.White, fontSize = 12.sp)
                            }
                        }
                    }
                }
                Text("Local history: up to 100 readings per node, 4096 total. No location history.",
                    color = MapMuted, fontSize = 10.sp)
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close", color = MapTeal) }
        }
    )
}

private fun fitMapNodes(map: MapLibreMap, mapView: MapView, nodes: List<MapNode>) {
    if (nodes.isEmpty()) return
    val locations = nodes.map { LatLng(it.latitude, it.longitude) }.distinct()
    if (locations.size == 1) {
        map.animateCamera(
            CameraUpdateFactory.newCameraPosition(
                CameraPosition.Builder()
                    .target(locations.single())
                    .zoom(8.5)
                    .build()
            )
        )
        return
    }
    val bounds = LatLngBounds.Builder().apply {
        locations.forEach { include(it) }
    }.build()
    val density = mapView.resources.displayMetrics.density
    val update = if (mapView.width > 0 && mapView.height > 0) {
        val side = (28 * density).toInt().coerceAtMost(mapView.width / 4)
        val top = (155 * density).toInt().coerceAtMost(mapView.height / 3)
        val bottom = (150 * density).toInt().coerceAtMost(mapView.height / 3)
        CameraUpdateFactory.newLatLngBounds(bounds, side, top, side, bottom)
    } else {
        CameraUpdateFactory.newLatLngBounds(bounds, 72)
    }
    map.animateCamera(update)
}

@Composable
private fun NodeSearchDialog(
    nodes: List<MapNode>,
    locatedCount: Int,
    onDismiss: () -> Unit,
    onSelect: (MapNode) -> Unit
) {
    var query by rememberSaveable { mutableStateOf("") }
    val results = remember(nodes, query) {
        val term = query.trim()
        nodes.filter { node ->
            node.name.contains(term, ignoreCase = true) || node.key.contains(term, ignoreCase = true)
        }.sortedWith(compareBy<MapNode> { node ->
            when {
                node.name.equals(term, ignoreCase = true) || node.key.equals(term, ignoreCase = true) -> 0
                node.name.startsWith(term, ignoreCase = true) || node.key.startsWith(term, ignoreCase = true) -> 1
                else -> 2
            }
        }.thenByDescending { it.favorite }.thenBy { it.name.lowercase() }.thenBy { it.key })
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF192328),
        titleContentColor = Color.White,
        textContentColor = Color.White,
        title = { Text("Find a map node") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Name or public key") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        cursorColor = MapTeal,
                        focusedBorderColor = MapTeal,
                        unfocusedBorderColor = MapMuted,
                        focusedLabelColor = MapTeal,
                        unfocusedLabelColor = MapMuted
                    )
                )
                Text(
                    "${results.size} matches · ${nodes.size} visible of $locatedCount located",
                    color = MapMuted, fontSize = 11.sp
                )
                if (results.isEmpty()) {
                    Text(
                        if (nodes.isEmpty()) "No located nodes match the current map filters."
                        else "No matching visible nodes. Check the name, public key or category filters.",
                        color = MapMuted,
                        fontSize = 12.sp
                    )
                } else {
                    LazyColumn(Modifier.heightIn(max = 280.dp)) {
                        items(results, key = { it.key }) { node ->
                            Column(
                                Modifier.fillMaxWidth()
                                    .clickable { onSelect(node) }
                                    .padding(vertical = 9.dp, horizontal = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Text(node.name, color = Color.White, fontSize = 14.sp,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    "${node.role.title}${if (node.favorite) " · ★" else ""} · ${if (node.cached) "Cached" else "Current"} · ${node.key.take(12)}",
                                    color = MapMuted, fontSize = 11.sp
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close", color = MapTeal) }
        }
    )
}

@Composable
private fun MapNodeNameOverlay(
    map: MapLibreMap,
    nodes: List<MapNode>,
    modifier: Modifier = Modifier
) {
    // Read this state in the draw phase, not composition: camera gestures only
    // invalidate the label canvas, and do not reconstruct the native annotations.
    val cameraRevision = remember(map) { mutableIntStateOf(0) }
    DisposableEffect(map) {
        val moveListener = MapLibreMap.OnCameraMoveListener { cameraRevision.intValue++ }
        val idleListener = MapLibreMap.OnCameraIdleListener { cameraRevision.intValue++ }
        map.addOnCameraMoveListener(moveListener)
        map.addOnCameraIdleListener(idleListener)
        onDispose {
            map.removeOnCameraMoveListener(moveListener)
            map.removeOnCameraIdleListener(idleListener)
        }
    }

    val orderedNodes = remember(nodes) {
        nodes.sortedWith(compareByDescending<MapNode> { it.favorite }
            .thenBy { it.name.lowercase() }.thenBy { it.key })
    }
    val textPaint = remember { TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        color = AndroidColor.WHITE
    } }
    val backgroundPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.argb(225, 25, 35, 40)
    } }

    ComposeCanvas(modifier) {
        // Explicit snapshot read to invalidate drawing after a camera move.
        cameraRevision.intValue
        if (size.width <= 0f || size.height <= 0f) return@ComposeCanvas
        val projection = map.projection
        val positions = orderedNodes.mapNotNull { node ->
            val point = projection.toScreenLocation(LatLng(node.latitude, node.longitude))
            if (point.x.isFinite() && point.y.isFinite() &&
                point.x in 0f..size.width && point.y in 0f..size.height
            ) node to point else null
        }

        textPaint.textSize = 11.sp.toPx()
        val metrics = textPaint.fontMetrics
        val horizontalPadding = 5.dp.toPx()
        val verticalPadding = 3.dp.toPx()
        val labelHeight = metrics.descent - metrics.ascent + 2 * verticalPadding
        val gap = 23.dp.toPx()
        val markerHalfWidth = 20.dp.toPx()
        val markerHeight = 44.dp.toPx()
        val labelSeparation = 2.dp.toPx()
        val corner = 4.dp.toPx()
        val screen = RectF(0f, 0f, size.width, size.height)
        // Reserve the footprint of every visible pin before placing any labels.
        // Labels yield to pins and to previously placed labels; favorites get priority.
        val reserved = positions.map { (_, point) ->
            RectF(point.x - markerHalfWidth, point.y - markerHeight,
                point.x + markerHalfWidth, point.y + 5.dp.toPx())
        }
        val placed = mutableListOf<RectF>()
        val maxTextWidth = minOf(155.dp.toPx(), size.width * 0.5f)

        drawIntoCanvas { canvas ->
            positions.forEach { (node, point) ->
                val label = TextUtils.ellipsize(
                    node.name.replace('\n', ' ').replace('\r', ' '),
                    textPaint, maxTextWidth, TextUtils.TruncateAt.END
                ).toString()
                if (label.isBlank()) return@forEach
                val labelWidth = textPaint.measureText(label) + 2 * horizontalPadding
                val top = point.y - 19.dp.toPx() - labelHeight / 2
                val right = RectF(point.x + gap, top, point.x + gap + labelWidth, top + labelHeight)
                val left = RectF(point.x - gap - labelWidth, top, point.x - gap, top + labelHeight)
                val rect = listOf(right, left).firstOrNull { candidate ->
                    screen.contains(candidate) &&
                        reserved.none { RectF.intersects(it, candidate) } &&
                        placed.none { RectF.intersects(it, candidate) }
                } ?: return@forEach

                canvas.nativeCanvas.drawRoundRect(rect, corner, corner, backgroundPaint)
                canvas.nativeCanvas.drawText(label, rect.left + horizontalPadding,
                    rect.top + verticalPadding - metrics.ascent, textPaint)
                placed.add(RectF(rect).apply { inset(-labelSeparation, -labelSeparation) })
            }
        }
    }
}

@Composable
private fun MapFilter(label: String, glyph: String, color: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, fontSize = 11.sp) },
        leadingIcon = {
            Surface(color = Color(AndroidColor.parseColor(color)), shape = RoundedCornerShape(4.dp)) {
                Text(glyph, color = Color.White, fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp))
            }
        }
    )
}

private fun createNodeIcon(context: Context, role: NodeRole, favorite: Boolean, cached: Boolean): Icon {
    val density = context.resources.displayMetrics.density
    val bitmap = Bitmap.createBitmap(
        (36 * density).toInt().coerceAtLeast(1),
        (44 * density).toInt().coerceAtLeast(1),
        Bitmap.Config.ARGB_8888
    ).apply { this.density = context.resources.displayMetrics.densityDpi }
    val canvas = Canvas(bitmap)
    canvas.scale(density, density)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val pin = Path().apply {
        moveTo(18f, 42f)
        cubicTo(15f, 36f, 3f, 25f, 3f, 18f)
        cubicTo(3f, 9f, 9f, 3f, 18f, 3f)
        cubicTo(27f, 3f, 33f, 9f, 33f, 18f)
        cubicTo(33f, 25f, 21f, 36f, 18f, 42f)
        close()
    }
    paint.color = AndroidColor.parseColor(if (favorite) FAVORITE_COLOR else role.color)
    canvas.drawPath(pin, paint)
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 2f
    paint.color = AndroidColor.WHITE
    canvas.drawPath(pin, paint)
    paint.style = Paint.Style.FILL
    paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    paint.textAlign = Paint.Align.CENTER
    paint.textSize = 16f
    canvas.drawText(role.glyph, 18f, 23f, paint)
    if (favorite) {
        // The green pin and star indicate favorite status; the underlying role letter remains.
        paint.color = AndroidColor.WHITE
        canvas.drawCircle(29f, 7f, 6.5f, paint)
        paint.color = AndroidColor.parseColor(FAVORITE_COLOR)
        paint.textSize = 10f
        canvas.drawText("★", 29f, 10.5f, paint)
    }
    if (cached) {
        // Keep the original role color and letter, even for cached favorites.
        paint.color = AndroidColor.WHITE
        canvas.drawCircle(7f, 7f, 6.5f, paint)
        paint.color = AndroidColor.parseColor("#596B79")
        canvas.drawCircle(7f, 7f, 5.5f, paint)
        paint.color = AndroidColor.WHITE
        paint.textSize = 8f
        canvas.drawText("C", 7f, 9.8f, paint)
    }
    return IconFactory.getInstance(context).fromBitmap(bitmap)
}

