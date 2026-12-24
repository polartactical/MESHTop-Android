package org.meshtop.android.ui.screens

import android.content.Context
import android.content.SharedPreferences
import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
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
import org.maplibre.android.style.layers.PropertyFactory.lineDasharray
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
import kotlinx.coroutines.delay
import kotlin.math.hypot

private const val MAP_STYLE = "https://tiles.openfreemap.org/styles/fiord"
private fun routeSource(kind: RouteKind, complete: Boolean) =
    "meshtop-path-${kind.name.lowercase()}-${if (complete) "complete" else "partial"}"

private val MapPanel = Color(0xE6192328)
private val MapTeal = Color(0xFF39C6A5)
private val MapMuted = Color(0xFFB0C0C4)

private enum class NodeRole(val title: String, val glyph: String, val color: String) {
    NODE("Node", "N", "#1769C4"),
    REPEATER("Repeater", "R", "#C75A11"),
    ROOM("Room server", "S", "#783EB7"),
    UNKNOWN("Unknown role", "?", "#596B79"),
    RECEIVER("Receiving radio", "RX", "#087F8C");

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


@Composable
internal fun LiveMapScreen(vm: RadioViewModel, settings: AppSettingsViewModel, offlineVm: OfflineMapPackViewModel) {
    val snapshot by vm.snapshot.collectAsState()
    val archive by vm.nodeArchive.collectAsState()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val offlineState by offlineVm.state.collectAsState()
    val selectedPack = offlineState.packs.firstOrNull { it.id == offlineState.selectedId }
    var basemapOpen by rememberSaveable { mutableStateOf(false) }
    var basemapFallback by remember { mutableStateOf<String?>(null) }
    var styleAttempt by remember { mutableIntStateOf(0) }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(offlineVm::importDocument)
    }
    val desiredBasemapId = when {
        basemapFallback != null -> BASEMAP_RADIO_ONLY
        offlineState.selectedId == BASEMAP_ONLINE -> BASEMAP_ONLINE
        selectedPack != null -> selectedPack.id
        else -> BASEMAP_RADIO_ONLY
    }
    val desiredPack = selectedPack?.takeIf { it.id == desiredBasemapId }

    // Map favorites are device-local overrides. Until explicitly changed on the map,
    // inherit the radio's contact favorite flag. Advert-only nodes use the same key store.
    val favoritePrefs = remember(context) {
        context.getSharedPreferences("meshtop_map_favorites", Context.MODE_PRIVATE)
    }
    val favoriteStore = remember(favoritePrefs) { FavoriteGroupStore(favoritePrefs) }
    var favoriteState by remember(favoriteStore) { mutableStateOf(favoriteStore.read()) }
    fun refreshFavorites() { favoriteState = favoriteStore.read() }
    DisposableEffect(favoritePrefs, favoriteStore) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refreshFavorites() }
        favoritePrefs.registerOnSharedPreferenceChangeListener(listener)
        refreshFavorites()
        onDispose { favoritePrefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val favoriteOverrides = favoriteState.overrides
    val preferences by settings.state.collectAsState()
    // Debug simulation changes are transient and cannot overwrite live map preferences.
    var simulation by remember { mutableStateOf(false) }
    var demoOptions by remember { mutableStateOf(MapDisplayPreferences()) }
    val mapOptions = if (simulation) demoOptions else preferences.map
    val updateOptions: ((MapDisplayPreferences) -> MapDisplayPreferences) -> Unit = { change ->
        if (simulation) demoOptions = change(demoOptions) else settings.updateMap(change)
    }
    val showNodes = mapOptions.nodes
    val showRepeaters = mapOptions.repeaters
    val showRooms = mapOptions.rooms
    val favoritesOnly = mapOptions.favoritesOnly
    val favoriteGroups = favoriteState.groups
    val existingGroupIds = remember(favoriteGroups) { favoriteGroups.map { it.id }.toSet() }
    val selectedGroupIds = if (simulation || favoriteState.error != null) emptySet()
        else mapOptions.favoriteGroupIds.intersect(existingGroupIds)
    val groupMembers = remember(favoriteGroups, selectedGroupIds) { favoriteGroupMemberFilter(favoriteGroups, selectedGroupIds) }
    // Deleting a group cannot leave behind a hidden active filter. Do not
    // discard saved selections if group storage failed to load.
    LaunchedEffect(existingGroupIds, preferences.map.favoriteGroupIds, favoriteState.error, simulation) {
        if (!simulation && favoriteState.error == null) {
            val valid = preferences.map.favoriteGroupIds.intersect(existingGroupIds)
            if (valid != preferences.map.favoriteGroupIds) settings.updateMap {
                it.copy(favoriteGroupIds = it.favoriteGroupIds.intersect(existingGroupIds))
            }
        }
    }
    val showNames = mapOptions.labels
    val showLegend = mapOptions.legend
    val routesEnabled = mapOptions.routes
    val routeKindMask = mapOptions.routeKindMask
    val showDiagnostics = mapOptions.diagnostics
    var selectedKey by remember { mutableStateOf<String?>(null) }
    var groupsOpen by remember { mutableStateOf(false) }
    var groupNodeKey by remember { mutableStateOf<String?>(null) }
    var unfavoriteKey by remember { mutableStateOf<String?>(null) }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var storageOpen by rememberSaveable { mutableStateOf(false) }
    var routeOptionsOpen by rememberSaveable { mutableStateOf(false) }
    var menuSection by rememberSaveable { mutableStateOf(MapMenuSection.FILTERS) }
    var menuExpanded by rememberSaveable { mutableStateOf(false) }
    var priorCamera by remember { mutableStateOf<CameraPosition?>(null) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }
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

    // Feed entries remain visible across reconnects, but only receptions from
    // this radio connection may use its receiver position or current contacts.
    val sessionPackets = remember(snapshot.stateName, snapshot.radioSession, snapshot.heardPackets) {
        currentSessionPackets(snapshot)
    }
    val routeLocations = remember(snapshot.stateName, snapshot.contacts, sessionPackets, removalCutoffs) {
        locatedNodesFromSnapshot(snapshot.copy(heardPackets = sessionPackets), removalCutoffs)
    }
    val knownKeys = remember(snapshot.stateName, snapshot.contacts, sessionPackets) {
        if (snapshot.stateName == "Connected")
            (snapshot.contacts.map { it.key } + sessionPackets.filter { it.type == 0x04 }.map { it.key }).toSet()
        else emptySet()
    }
    val liveReceiver = remember(snapshot.stateName, snapshot.selfKey, snapshot.hasSelfLocation,
        snapshot.selfLatitude, snapshot.selfLongitude) { receiverFromSnapshot(snapshot) }
    val receiver = if (simulation) RouteDemo.receiver else liveReceiver
    val receiverMarker = receiver?.let {
        MapNode(it.key, if (simulation) "Demo receiver" else snapshot.selfName.ifBlank { "Your radio" },
            it.latitude, it.longitude, NodeRole.RECEIVER, false,
            if (simulation) "Simulation" else "Radio receiver", false, 0L)
    }
    val mapNodes = remember(nodes, simulation, receiverMarker) {
        val displayed = if (simulation) RouteDemo.nodes.map {
            MapNode(it.key, it.name, it.latitude, it.longitude, NodeRole.fromType(it.role),
                false, "Simulation", false, 0L)
        } else nodes
        // The receiver is an explicit separate marker, not a contact or saved node.
        displayed.filterNot { it.key == receiverMarker?.key } + listOfNotNull(receiverMarker)
    }
    val visibleNodes = remember(mapNodes, showNodes, showRepeaters, showRooms, favoritesOnly, groupMembers) {
        mapNodes.filter { node ->
            val roleEnabled = when (node.role) {
                NodeRole.NODE, NodeRole.UNKNOWN -> showNodes
                NodeRole.REPEATER -> showRepeaters
                NodeRole.ROOM -> showRooms
                NodeRole.RECEIVER -> true
            }
            node.role == NodeRole.RECEIVER || (roleEnabled && (!favoritesOnly || node.favorite) &&
                (groupMembers == null || node.key in groupMembers))
        }
    }
    val result = remember(simulation, sessionPackets, routeLocations, knownKeys, liveReceiver,
        if (simulation) RouteDemo.now else now, removalCutoffs) {
        if (simulation) resolvePacketRoutes(RouteDemo.packets, RouteDemo.nodes,
            RouteDemo.nodes.map { it.key }.toSet(), RouteDemo.receiver, RouteDemo.now)
        else resolvePacketRoutes(sessionPackets, routeLocations, knownKeys, liveReceiver, now, removalCutoffs)
    }
    val paths = remember(result.routes, routesEnabled, routeKindMask) {
        if (routesEnabled) result.routes.filter { (routeKindMask and (1 shl it.kind.ordinal)) != 0 }
        else emptyList()
    }

    val mapView = remember(context) {
        MapLibre.getInstance(context)
        MapView(context).apply { onCreate(null) }
    }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var styleReady by remember { mutableStateOf(false) }
    var styleRevision by remember { mutableIntStateOf(0) }
    var renderedBasemapId by remember { mutableStateOf<String?>(null) }
    var fittedPackId by remember { mutableStateOf<String?>(null) }
    var framedSignature by remember { mutableStateOf("") }
    var renderDiagnostics by remember { mutableStateOf("Waiting for camera idle…") }
    val diagnosticsVisible = menuExpanded && menuSection == MapMenuSection.TOOLS && showDiagnostics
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

    val toggleSimulation: () -> Unit = {
        if (!simulation) {
            // Start the demo with all sample categories visible and leave saved options alone.
            demoOptions = MapDisplayPreferences()
            priorCamera = map?.cameraPosition
        } else if (nodes.isEmpty() && liveReceiver == null) {
            priorCamera?.let { map?.moveCamera(CameraUpdateFactory.newCameraPosition(it)) }
        }
        simulation = !simulation
        selectedKey = null
        groupNodeKey = null
        unfavoriteKey = null
        groupsOpen = false
        activityKey = null
        forgetKey = null
        searchOpen = false
        storageOpen = false
        searchFocused = false
        framedSignature = ""
        routeOptionsOpen = false
        menuExpanded = false
    }
    BackHandler(enabled = simulation) { toggleSimulation() }
    // Declared after the simulation handler so Back closes the drawer first.
    BackHandler(enabled = menuExpanded) { menuExpanded = false }

    DisposableEffect(lifecycleOwner, mapView) {
        var started = false
        var resumed = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> if (!started) {
                    mapView.onStart()
                    started = true
                }
                Lifecycle.Event.ON_RESUME -> if (!resumed) {
                    mapView.onResume()
                    resumed = true
                }
                Lifecycle.Event.ON_PAUSE -> if (resumed) {
                    mapView.onPause()
                    resumed = false
                }
                Lifecycle.Event.ON_STOP -> if (started) {
                    mapView.onStop()
                    started = false
                }
                else -> Unit
            }
            Unit
        }
        // addObserver synchronizes the observer to the current lifecycle.
        // Calling onStart/onResume manually as well duplicates those callbacks.
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (resumed) mapView.onPause()
            if (started) mapView.onStop()
            mapView.onDestroy()
        }
    }

    DisposableEffect(mapView) {
        var accepting = true
        mapView.getMapAsync { readyMap ->
            if (accepting) {
                map = readyMap
                readyMap.uiSettings.isAttributionEnabled = true
            }
        }
        // A late map-ready callback must not publish a discarded MapView.
        onDispose { accepting = false }
    }

    // Every style change discards its style sources/layers. Recreate route layers
    // and refresh native marker registrations for both online and local styles.
    DisposableEffect(map, desiredBasemapId, styleAttempt) {
        val activeMap = map
        if (activeMap == null) {
            onDispose { }
        } else {
            var accepting = true
            styleReady = false
            renderedBasemapId = null
            val fail = MapView.OnDidFailLoadingMapListener { _ ->
                if (accepting && !styleReady && desiredBasemapId != BASEMAP_RADIO_ONLY) {
                    basemapFallback = "Basemap could not load. Using radio-only map; choose Basemap to retry."
                }
            }
            mapView.addOnDidFailLoadingMapListener(fail)
            val builder = if (desiredBasemapId == BASEMAP_ONLINE) Style.Builder().fromUri(MAP_STYLE)
                else Style.Builder().fromJson(localBasemapJson(desiredPack))
            activeMap.setStyle(builder) { style ->
                if (accepting) {
                    for (kind in RouteKind.values()) for (complete in listOf(false, true)) {
                        val source = routeSource(kind, complete)
                        style.addSource(GeoJsonSource(source, FeatureCollection.fromFeatures(emptyArray<Feature>())))
                        val layer = LineLayer("$source-lines", source).withProperties(
                            lineColor(kind.color), lineWidth(if (complete) 4f else 3f),
                            lineOpacity(if (complete) 0.9f else 0.75f)
                        )
                        if (!complete) layer.setProperties(lineDasharray(arrayOf(2f, 1.5f)))
                        style.addLayer(layer)
                    }
                    renderedBasemapId = desiredBasemapId
                    styleRevision++
                    styleReady = true
                }
            }
            onDispose {
                accepting = false
                mapView.removeOnDidFailLoadingMapListener(fail)
            }
        }
    }

    // Even if a non-responsive network never reports a style error, markers
    // and routes should be reachable without waiting indefinitely.
    LaunchedEffect(map, desiredBasemapId, styleAttempt, styleReady) {
        if (map != null && !styleReady && desiredBasemapId != BASEMAP_RADIO_ONLY) {
            delay(12_000)
            if (!styleReady) basemapFallback = "Basemap load timed out. Using radio-only map; choose Basemap to retry."
        }
    }

    DisposableEffect(map, styleReady, styleRevision, simulation, receiverMarker?.key) {
        val activeMap = map
        if (activeMap == null || !styleReady) {
            onDispose { }
        } else {
            activeMap.setOnMarkerClickListener { marker ->
                val key = markerKeys[marker.id]
                if (key != null) {
                    if (!simulation && key != receiverMarker?.key) selectedKey = key
                    true
                } else {
                    false
                }
            }
            onDispose { activeMap.setOnMarkerClickListener(null) }
        }
    }

    val nodeSignature = remember(mapNodes) {
        mapNodes.sortedBy { it.key }.joinToString("|") { "${it.key}:${it.latitude}:${it.longitude}" }
    }

    // A new timestamp/source alone does not require a native annotation refresh.
    val markerNodes = remember(visibleNodes) {
        visibleNodes.map { it.copy(locationAt = 0L, origin = "") }
    }
    LaunchedEffect(map, styleReady, styleRevision, markerNodes, markerIcons) {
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

    DisposableEffect(map, styleReady, styleRevision, mapView, nodeUpdates, diagnosticsVisible) {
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
                    if (diagnosticsVisible) {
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

    LaunchedEffect(map, styleReady, styleRevision, paths) {
        if (!styleReady) return@LaunchedEffect
        val style = map?.style ?: return@LaunchedEffect
        for (kind in RouteKind.values()) for (complete in listOf(false, true)) {
            val features = paths.filter { it.kind == kind && it.complete == complete }
                .flatMap { path ->
                    path.segments.map { segment ->
                        Feature.fromGeometry(LineString.fromLngLats(segment.map {
                            Point.fromLngLat(it.longitude, it.latitude)
                        })).apply { addNumberProperty("packet_id", path.packetId) }
                    }
                }
            style.getSourceAs<GeoJsonSource>(routeSource(kind, complete))
                ?.setGeoJson(FeatureCollection.fromFeatures(features))
        }
    }

    LaunchedEffect(map, styleReady, styleRevision, desiredPack?.id) {
        val activeMap = map ?: return@LaunchedEffect
        val pack = desiredPack ?: return@LaunchedEffect
        if (styleReady && renderedBasemapId == pack.id && fittedPackId != pack.id) {
            searchFocused = true
            framedSignature = nodeSignature
            fitOfflinePack(activeMap, mapView, pack)
            fittedPackId = pack.id
        }
    }

    // Filter changes, labels and favorites do not move the camera. Once a search
    // result has been focused, new geometry will not pull the camera away either.
    LaunchedEffect(map, styleReady, styleRevision, nodeSignature) {
        val activeMap = map ?: return@LaunchedEffect
        if (!styleReady) return@LaunchedEffect
        if (desiredPack != null && renderedBasemapId == desiredPack.id && fittedPackId != desiredPack.id) return@LaunchedEffect
        if (mapNodes.isEmpty()) {
            framedSignature = ""
            if (desiredPack == null) searchFocused = false
        } else if (!searchFocused && nodeSignature != framedSignature) {
            fitMapNodes(activeMap, mapView, mapNodes)
            framedSignature = nodeSignature
        }
    }

    val basemapLabel = when {
        basemapFallback != null -> "Radio-only (fallback)"
        desiredBasemapId == BASEMAP_ONLINE -> "Online"
        desiredPack != null -> "Offline: ${desiredPack.name}"
        else -> "Radio-only"
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())

        if (styleReady && paths.isNotEmpty()) {
            map?.let { activeMap ->
                MapRouteDirections(activeMap, paths, Modifier.fillMaxSize())
            }
        }

        if ((showNames || simulation) && styleReady && map != null) {
            // A non-interactive overlay: the original native icons remain untouched and
            // all marker taps/pan/zoom gestures still go to MapLibre.
            map?.let { activeMap ->
                MapNodeNameOverlay(activeMap, visibleNodes, modifier = Modifier.fillMaxSize())
            }
        }


        // Compact status only. Controls and the marker legend live in the
        // edge menus; no part of the navigation changes the MapView bounds.
        Surface(
            color = MapPanel,
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.align(Alignment.TopStart)
                .padding(start = 8.dp, top = 8.dp, end = MapMenuReservedWidth)
                .widthIn(max = 280.dp)
        ) {
            Column(Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    "${visibleNodes.size}/${mapNodes.size} markers · ${paths.size} routes · ${if (simulation) RouteDemo.packets.size else sessionPackets.size} packets",
                    color = Color.White, fontSize = 11.sp
                )
                Text(
                    if (simulation) "SIMULATION · fictional fixtures (no radio/storage actions)"
                    else if (snapshot.stateName == "Connected") "RADIO CONNECTED" else "RADIO DISCONNECTED",
                    color = if (simulation) Color(0xFFFFB45C) else MapTeal, fontSize = 9.sp
                )
                if (basemapFallback != null) {
                    Text("Radio-only fallback · Map options", color = Color(0xFFFFB4AB), fontSize = 10.sp)
                }
                if (selectedGroupIds.isNotEmpty()) {
                    Text(if (visibleNodes.none { it.role != NodeRole.RECEIVER }) "No contact markers match group filters"
                        else "${selectedGroupIds.size} favorite group filter(s)", color = MapTeal, fontSize = 10.sp)
                }
                if (!simulation && favoriteState.error != null) {
                    Text("Favorite groups unavailable · Filters", color = Color(0xFFFFB4AB), fontSize = 10.sp)
                }
                if (!simulation && archive.error != null) {
                    Text("Stored nodes error · Tools", color = Color(0xFFFFB4AB), fontSize = 10.sp)
                }
            }
        }

        // Keep offline data attribution visible even while every menu is closed.
        // The native attribution control remains enabled for the online style.
        if (desiredPack != null && renderedBasemapId == desiredPack.id) {
            Surface(
                color = MapPanel,
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier.align(Alignment.BottomStart)
                    .padding(start = 8.dp, end = 8.dp, bottom = 30.dp)
                    .widthIn(max = 480.dp)
            ) {
                Text(desiredPack.attribution, color = MapMuted, fontSize = 9.sp,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp))
            }
        }

        if (mapNodes.isEmpty() && desiredPack == null) {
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
        } else if (mapNodes.isNotEmpty() && visibleNodes.isEmpty()) {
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
        // Last sibling above the native view and its route/label overlays.
        // A transparent outside-tap target is installed only while expanded.
        MapSideMenu(
            section = menuSection,
            expanded = menuExpanded,
            onSelect = { section ->
                if (menuExpanded && menuSection == section) menuExpanded = false
                else {
                    menuSection = section
                    menuExpanded = true
                }
            },
            onDismiss = { menuExpanded = false }
        ) { section ->
            when (section) {
                MapMenuSection.FILTERS -> {
                    MapFilter("Nodes / other", NodeRole.NODE.glyph, NodeRole.NODE.color, showNodes) { updateOptions { it.copy(nodes = !it.nodes) } }
                    MapFilter("Repeaters", NodeRole.REPEATER.glyph, NodeRole.REPEATER.color, showRepeaters) { updateOptions { it.copy(repeaters = !it.repeaters) } }
                    MapFilter("Room servers", NodeRole.ROOM.glyph, NodeRole.ROOM.color, showRooms) { updateOptions { it.copy(rooms = !it.rooms) } }
                    MapFilter("Favorites only", "★", FAVORITE_COLOR, favoritesOnly) { updateOptions { it.copy(favoritesOnly = !it.favoritesOnly) } }
                    if (!simulation) {
                        HorizontalDivider(color = MapMuted.copy(alpha = 0.25f))
                        Text("Favorite groups", color = MapTeal, fontSize = 12.sp)
                        TextButton(onClick = {
                            menuExpanded = false
                            groupNodeKey = null
                            groupsOpen = true
                        }, modifier = Modifier.fillMaxWidth()) { Text("Manage groups", color = MapTeal) }
                        favoriteState.error?.let { Text(it, color = Color(0xFFFFB4AB), fontSize = 11.sp) }
                        if (favoriteGroups.isNotEmpty()) {
                            Text(if (selectedGroupIds.isEmpty()) "No group restriction" else "Showing any selected group",
                                color = MapMuted, fontSize = 11.sp)
                            if (selectedGroupIds.isNotEmpty()) {
                                TextButton(onClick = { updateOptions { it.copy(favoriteGroupIds = emptySet()) } },
                                    modifier = Modifier.fillMaxWidth()) { Text("Clear group filters", color = MapTeal) }
                            }
                            for (group in favoriteGroups) {
                                MapFilter("${group.name} (${group.members.size})", "★", FAVORITE_COLOR, group.id in selectedGroupIds) {
                                    updateOptions { options ->
                                        val current = options.favoriteGroupIds.intersect(existingGroupIds)
                                        options.copy(favoriteGroupIds = if (group.id in current) current - group.id else current + group.id)
                                    }
                                }
                            }
                        }
                    }
                    Text("Receiver stays visible when its location is available.", color = MapMuted, fontSize = 11.sp)
                    Text("${visibleNodes.size} of ${mapNodes.size} markers visible", color = MapMuted, fontSize = 11.sp)
                }

                MapMenuSection.MAP_OPTIONS -> {
                    Text("Basemap: $basemapLabel", color = MapMuted, fontSize = 12.sp)
                    TextButton(onClick = { menuExpanded = false; basemapOpen = true },
                        modifier = Modifier.fillMaxWidth()) {
                        Text("Change basemap / offline packs", color = MapTeal)
                    }
                    basemapFallback?.let { Text(it, color = Color(0xFFFFB4AB), fontSize = 11.sp) }
                    HorizontalDivider(color = MapMuted.copy(alpha = 0.25f))
                    FilterChip(
                        selected = simulation || showNames,
                        enabled = !simulation,
                        onClick = {
                            updateOptions { it.copy(labels = !it.labels) }
                        },
                        label = { Text("Node labels") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    FilterChip(selected = routesEnabled, onClick = { updateOptions { it.copy(routes = !it.routes) } },
                        label = { Text("Show packet routes") }, modifier = Modifier.fillMaxWidth())
                    TextButton(onClick = { menuExpanded = false; routeOptionsOpen = true },
                        modifier = Modifier.fillMaxWidth()) { Text(if (BuildConfig.DEBUG) "Route categories & simulation" else "Route categories", color = MapTeal) }
                    TextButton(
                        enabled = styleReady && visibleNodes.isNotEmpty(),
                        onClick = {
                            map?.let { activeMap ->
                                fitMapNodes(activeMap, mapView, visibleNodes)
                                searchFocused = false
                                framedSignature = nodeSignature
                            }
                            menuExpanded = false
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Fit visible nodes", color = if (styleReady && visibleNodes.isNotEmpty()) MapTeal else MapMuted) }
                }

                MapMenuSection.TOOLS -> {
                    TextButton(
                        enabled = styleReady && mapNodes.isNotEmpty(),
                        onClick = { menuExpanded = false; searchOpen = true },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Search nodes", color = if (styleReady && mapNodes.isNotEmpty()) MapTeal else MapMuted) }
                    if (!simulation) {
                        TextButton(onClick = { menuExpanded = false; storageOpen = true },
                            modifier = Modifier.fillMaxWidth()) { Text("Stored map nodes", color = MapTeal) }
                        if (archive.loading) Text("Loading saved nodes…", color = MapMuted, fontSize = 10.sp)
                        archive.error?.let { Text(it, color = Color(0xFFFFB4AB), fontSize = 10.sp) }
                    }
                    HorizontalDivider(color = MapMuted.copy(alpha = 0.25f))
                    TextButton(onClick = { updateOptions { it.copy(legend = !it.legend) } }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (showLegend) "Hide legend" else "Show map legend", color = MapTeal)
                    }
                    if (showLegend) {
                        for (role in NodeRole.values()) {
                            Row(verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                Surface(color = Color(AndroidColor.parseColor(role.color)), shape = RoundedCornerShape(4.dp)) {
                                    Text(role.glyph, color = Color.White, fontSize = 12.sp,
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp))
                                }
                                Text(role.title, color = MapMuted, fontSize = 11.sp)
                            }
                        }
                        Text("★ Favorite · C Cached location", color = MapMuted, fontSize = 11.sp)
                        Text("Solid route = complete · dashed = partial · arrows show direction", color = MapMuted, fontSize = 11.sp)
                    }
                    TextButton(onClick = { updateOptions { it.copy(diagnostics = !it.diagnostics) } }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (showDiagnostics) "Hide diagnostics" else "Show diagnostics", color = MapTeal)
                    }
                    if (showDiagnostics) {
                        Text("MeshHalla ${BuildConfig.VERSION_NAME}", color = MapTeal, fontSize = 11.sp)
                        Text(if (styleReady) "Map style loaded" else "Waiting for map style…", color = MapMuted, fontSize = 10.sp)
                        Text("Basemap: $basemapLabel · style revision $styleRevision", color = MapMuted, fontSize = 10.sp)
                        desiredPack?.let { Text("Pack zoom: ${it.header.minZoom}–${it.header.maxZoom} · ${it.attribution}", color = MapMuted, fontSize = 10.sp) }
                        basemapFallback?.let { Text(it, color = Color(0xFFFFB4AB), fontSize = 10.sp) }
                        Text("${nodes.count { !it.cached }} current radio · ${nodes.count { it.cached }} cached · ${archive.nodes.size} saved", color = MapMuted, fontSize = 10.sp)
                        Text("Native markers expected: ${visibleNodes.size} · refreshes: $nodeUpdates", color = MapMuted, fontSize = 10.sp)
                        Text(renderDiagnostics, color = MapMuted, fontSize = 10.sp)
                        Text("Receiver: ${if (receiver != null) "reported location" else "location unavailable"}", color = MapMuted, fontSize = 10.sp)
                        Text("${result.routes.count { it.complete }} complete · ${result.routes.count { !it.complete }} partial · ${result.unresolved} unresolved",
                            color = MapMuted, fontSize = 10.sp)
                        Text("${result.ambiguousHops} ambiguous hops · ${result.missingHops} missing hops · ${result.unsupported} direct-routed (history unavailable) · ${result.expired} expired",
                            color = MapMuted, fontSize = 10.sp)
                    }
                }
            }
        }

    }

    if (basemapOpen) {
        OfflineMapPacksDialog(
            state = offlineState,
            styleReady = styleReady,
            renderedId = renderedBasemapId,
            fallbackMessage = basemapFallback,
            onSelect = { id ->
                offlineVm.select(id)
                basemapFallback = null
                fittedPackId = null
                styleAttempt++
                if (id != BASEMAP_ONLINE && id != BASEMAP_RADIO_ONLY) searchFocused = true
                else { searchFocused = false; framedSignature = "" }
                basemapOpen = false
            },
            onFit = { pack ->
                map?.let {
                    searchFocused = true
                    framedSignature = nodeSignature
                    fitOfflinePack(it, mapView, pack)
                    basemapOpen = false
                }
            },
            onImport = { importLauncher.launch(arrayOf("*/*")) },
            onCancel = offlineVm::cancelImport,
            onDelete = offlineVm::delete,
            onCopyRegion = {
                val bounds = map?.projection?.visibleRegion?.latLngBounds
                val command = bounds?.let {
                    visibleRegionPackCommand(it.longitudeWest, it.latitudeSouth, it.longitudeEast, it.latitudeNorth)
                }
                if (command == null) {
                    Toast.makeText(context, "Zoom into a smaller region first.", Toast.LENGTH_LONG).show()
                } else {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("MeshHalla offline pack command", command))
                    Toast.makeText(context, "Pack command copied. Run it in tools/mappack on your computer.", Toast.LENGTH_LONG).show()
                }
            },
            onDismiss = { basemapOpen = false }
        )
    }

    if (routeOptionsOpen) {
        RouteOptionsDialog(
            enabled = routesEnabled,
            kindMask = routeKindMask,
            result = result,
            receiverKnown = receiver != null,
            simulation = simulation,
            onToggleEnabled = { updateOptions { it.copy(routes = !it.routes) } },
            onToggleKind = { kind -> updateOptions { it.copy(routeKindMask = it.routeKindMask xor (1 shl kind.ordinal)) } },
            onToggleSimulation = toggleSimulation,
            onDismiss = { routeOptionsOpen = false }
        )
    }

    if (storageOpen && !simulation) {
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
                        "Clearing deletes saved locations and signal history. Nodes currently reported by the connected radio remain on the map. New or changed observations can be saved again. Map favorites, favorite groups and chat history are kept.",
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
            locatedCount = mapNodes.size,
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
    LaunchedEffect(nodes, activityKey, forgetKey, groupNodeKey, unfavoriteKey) {
        if (activityKey != null && nodes.none { it.key == activityKey }) activityKey = null
        if (forgetKey != null && nodes.none { it.key == forgetKey }) forgetKey = null
        if (groupNodeKey != null && nodes.none { it.key == groupNodeKey }) groupNodeKey = null
        if (unfavoriteKey != null && nodes.none { it.key == unfavoriteKey }) unfavoriteKey = null
    }
    if (groupsOpen && !simulation) {
        val nodeNames = remember(nodes, snapshot.contacts) {
            snapshot.contacts.mapNotNull { contact ->
                watchKey(contact.key)?.let { it to contact.name }
            }.toMap() + nodes.associate { it.key to it.name }
        }
        FavoriteGroupsDialog(favoriteState, nodeNames, favoriteStore, ::refreshFavorites,
            onDismiss = { groupsOpen = false })
    }
    nodes.firstOrNull { !simulation && !groupsOpen && it.key == groupNodeKey }?.let { node ->
        NodeFavoriteGroupsDialog(
            nodeKey = node.key,
            nodeName = node.name,
            state = favoriteState,
            onSave = { ids ->
                val saved = favoriteStore.setMembership(node.key, ids)
                if (saved) {
                    refreshFavorites()
                    groupNodeKey = null
                    selectedKey = node.key
                }
                saved
            },
            onManage = { groupsOpen = true },
            onDismiss = { groupNodeKey = null; selectedKey = node.key }
        )
    }
    nodes.firstOrNull { !simulation && it.key == unfavoriteKey }?.let { node ->
        val memberCount = favoriteGroups.count { node.key in it.members }
        AlertDialog(
            onDismissRequest = { unfavoriteKey = null; selectedKey = node.key },
            containerColor = Color(0xFF192328),
            titleContentColor = Color.White,
            textContentColor = Color.White,
            title = { Text("Remove favorite?") },
            text = { Text("Remove ${node.name}'s favorite star and membership in $memberCount group(s)? The node and groups themselves are kept.") },
            confirmButton = { TextButton(onClick = {
                if (favoriteStore.setFavorite(node.key, false)) refreshFavorites()
                else Toast.makeText(context, "Could not remove favorite.", Toast.LENGTH_SHORT).show()
                unfavoriteKey = null
            }) { Text("Remove", color = Color(0xFFFFB4AB)) } },
            dismissButton = { TextButton(onClick = { unfavoriteKey = null; selectedKey = node.key }) { Text("Cancel", color = MapTeal) } }
        )
    }
    nodes.firstOrNull { !simulation && it.key == selectedKey }?.let { node ->
        val latestSignal = archive.signalHistory[node.key]?.firstOrNull()
        val nodeGroups = favoriteGroups.filter { node.key in it.members }
        val distanceMeters = remember(liveReceiver, node.latitude, node.longitude) {
            mapNodeDistanceMeters(liveReceiver, node.latitude, node.longitude)
        }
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
                    val formattedDistance = distanceMeters?.let { formatMapNodeDistance(it) }
                    Text("LOS distance: ${formattedDistance ?: "Unavailable"}",
                        color = if (formattedDistance != null) MapTeal else MapMuted, fontSize = 14.sp)
                    Text(
                        when {
                            formattedDistance != null && node.cached ->
                                "From your radio to the cached node position. Terrain clearance not assessed."
                            formattedDistance != null ->
                                "From your radio's stored position. Terrain clearance not assessed."
                            snapshot.stateName != "Connected" ->
                                "Connect a radio with valid stored coordinates to calculate distance."
                            liveReceiver == null ->
                                "The connected radio has no verified position. Set its coordinates in Radio settings."
                            else -> "The selected node has no valid coordinates."
                        },
                        color = MapMuted, fontSize = 11.sp
                    )
                    if (watchKey(node.key) != null) {
                        TextButton(enabled = favoriteState.error == null, onClick = {
                            selectedKey = null
                            groupNodeKey = node.key
                        }) { Text("Favorite groups (${nodeGroups.size})", color = MapTeal) }
                        if (nodeGroups.isNotEmpty()) Text(nodeGroups.joinToString { it.name }, color = MapMuted,
                            fontSize = 11.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                    favoriteState.error?.let { Text(it, color = Color(0xFFFFB4AB), fontSize = 11.sp) }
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
                TextButton(enabled = favoriteState.error == null, onClick = {
                    if (node.favorite && nodeGroups.isNotEmpty()) {
                        selectedKey = null
                        unfavoriteKey = node.key
                    } else {
                        if (favoriteStore.setFavorite(node.key, !node.favorite)) refreshFavorites()
                        else Toast.makeText(context, "Could not change favorite.", Toast.LENGTH_SHORT).show()
                        selectedKey = null
                    }
                }) {
                    Text(if (node.favorite) "Remove favorite" else "Add favorite", color = MapTeal)
                }
            },
            dismissButton = {
                TextButton(onClick = { selectedKey = null }) { Text("Close", color = MapMuted) }
            }
        )
    }
    nodes.firstOrNull { !simulation && it.key == activityKey }?.let { node ->
        NodeActivityDialog(node, archive.signalHistory[node.key].orEmpty()) { activityKey = null }
    }

    nodes.firstOrNull { !simulation && it.key == forgetKey }?.let { node ->
        AlertDialog(
            onDismissRequest = { forgetKey = null },
            containerColor = Color(0xFF192328),
            titleContentColor = Color.White,
            textContentColor = Color.White,
            title = { Text("Forget cached node?") },
            text = {
                Text("Remove ${node.name}'s saved location and signal history from this device? " +
                    "This does not remove a radio contact, favorite star or favorite group memberships. " +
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

@Composable
private fun RouteOptionsDialog(
    enabled: Boolean,
    kindMask: Int,
    result: RouteResult,
    receiverKnown: Boolean,
    simulation: Boolean,
    onToggleEnabled: () -> Unit,
    onToggleKind: (RouteKind) -> Unit,
    onToggleSimulation: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF192328),
        titleContentColor = Color.White,
        textContentColor = Color.White,
        title = { Text("Packet routes") },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text("Solid = complete · dashed = partial · arrows = receive direction", fontSize = 12.sp)
                Text("Only adjacent known points are joined. Routes expire after 120 seconds. Direct-routed traffic cannot reveal its previous hops.", color = MapMuted, fontSize = 11.sp)
                Text("Receiver: ${if (receiverKnown) "radio-reported location" else "no reported location"}", color = MapMuted, fontSize = 11.sp)
                Text("${result.routes.count { it.complete }} complete · ${result.routes.count { !it.complete }} partial · ${result.unresolved} unresolved", fontSize = 12.sp)
                FilterChip(selected = enabled, onClick = onToggleEnabled,
                    label = { Text("Show packet routes") })
                RouteKind.values().forEach { kind ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("━", color = Color(AndroidColor.parseColor(kind.color)), fontSize = 18.sp)
                        FilterChip(selected = (kindMask and (1 shl kind.ordinal)) != 0,
                            onClick = { onToggleKind(kind) }, label = { Text(kind.title) })
                    }
                }
                Text("Route categories are independent of node marker filters.", color = MapMuted, fontSize = 11.sp)
                if (BuildConfig.DEBUG) {
                    TextButton(onClick = onToggleSimulation) {
                        Text(if (simulation) "Exit simulation" else "Start route simulation", color = MapTeal)
                    }
                    Text("Debug-only fictional markers and routes. No simulated packets are sent, saved or exported; demo routes stay visible while testing.", color = MapMuted, fontSize = 11.sp)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close", color = MapTeal) } }
    )
}

/** Screen-space direction indicators; no touch interception or glyph resources. */
@Composable
private fun MapRouteDirections(map: MapLibreMap, routes: List<ResolvedPacketRoute>, modifier: Modifier) {
    val cameraRevision = remember(map) { mutableIntStateOf(0) }
    DisposableEffect(map) {
        val moving = MapLibreMap.OnCameraMoveListener { cameraRevision.intValue++ }
        val idle = MapLibreMap.OnCameraIdleListener { cameraRevision.intValue++ }
        map.addOnCameraMoveListener(moving)
        map.addOnCameraIdleListener(idle)
        onDispose {
            map.removeOnCameraMoveListener(moving)
            map.removeOnCameraIdleListener(idle)
        }
    }
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    ComposeCanvas(modifier) {
        cameraRevision.intValue
        val projection = map.projection
        val arrowLength = 8.dp.toPx()
        val arrowWidth = 4.dp.toPx()
        drawIntoCanvas { canvas ->
            for (route in routes.asReversed()) for (segment in route.segments) {
                for ((a, b) in segment.zipWithNext()) {
                    val from = projection.toScreenLocation(LatLng(a.latitude, a.longitude))
                    val to = projection.toScreenLocation(LatLng(b.latitude, b.longitude))
                    val dx = to.x - from.x
                    val dy = to.y - from.y
                    val length = hypot(dx, dy)
                    if (!length.isFinite() || length < 35.dp.toPx()) continue
                    val ux = dx / length
                    val uy = dy / length
                    val x = (from.x + to.x) / 2
                    val y = (from.y + to.y) / 2
                    if (x !in 0f..size.width || y !in 0f..size.height) continue
                    val arrow = Path().apply {
                        moveTo(x + ux * arrowLength, y + uy * arrowLength)
                        lineTo(x - ux * arrowLength - uy * arrowWidth, y - uy * arrowLength + ux * arrowWidth)
                        lineTo(x - ux * arrowLength + uy * arrowWidth, y - uy * arrowLength - ux * arrowWidth)
                        close()
                    }
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = 2.dp.toPx()
                    paint.color = AndroidColor.DKGRAY
                    canvas.nativeCanvas.drawPath(arrow, paint)
                    paint.style = Paint.Style.FILL
                    paint.color = AndroidColor.parseColor(route.kind.color)
                    canvas.nativeCanvas.drawPath(arrow, paint)
                }
            }
        }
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

private fun fitOfflinePack(map: MapLibreMap, mapView: MapView, pack: OfflineMapPack) {
    val h = pack.header
    val bounds = LatLngBounds.from(h.north.coerceAtMost(85.051129), h.east, h.south.coerceAtLeast(-85.051129), h.west)
    val padding = if (mapView.width > 0 && mapView.height > 0) {
        (28 * mapView.resources.displayMetrics.density).toInt()
            .coerceAtMost(minOf(mapView.width, mapView.height) / 4)
    } else 40
    map.animateCamera(CameraUpdateFactory.newLatLngBounds(bounds, padding))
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
        label = { Text(label, fontSize = 12.sp) },
        modifier = Modifier.fillMaxWidth(),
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
    paint.textSize = if (role == NodeRole.RECEIVER) 12f else 16f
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

