package org.meshtop.android.ui.screens

import android.graphics.RectF
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory.circleColor
import org.maplibre.android.style.layers.PropertyFactory.circleRadius
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeColor
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeWidth
import org.maplibre.android.style.layers.PropertyFactory.lineColor
import org.maplibre.android.style.layers.PropertyFactory.lineOpacity
import org.maplibre.android.style.layers.PropertyFactory.lineWidth
import org.maplibre.android.style.layers.PropertyFactory.textColor
import org.maplibre.android.style.layers.PropertyFactory.textField
import org.maplibre.android.style.layers.PropertyFactory.textHaloColor
import org.maplibre.android.style.layers.PropertyFactory.textHaloWidth
import org.maplibre.android.style.layers.PropertyFactory.textSize
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

private const val MAP_STYLE = "https://tiles.openfreemap.org/styles/fiord"
private const val NODE_SOURCE = "meshtop-radio-nodes"
private const val CONTROL_SOURCE = "meshtop-debug-control"
private const val PATH_SOURCE = "meshtop-heard-packet-paths"

private val MapPanel = Color(0xE6192328)
private val MapTeal = Color(0xFF39C6A5)
private val MapMuted = Color(0xFFB0C0C4)

private data class MapNode(
    val key: String,
    val name: String,
    val latitude: Double,
    val longitude: Double,
    val type: Int
)

private data class MapPacketPath(
    val packetId: Long,
    val points: List<LatLng>
)

@Composable
fun LiveMapScreen(vm: RadioViewModel) {
    val snapshot by vm.snapshot.collectAsState()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val nodes = remember(snapshot.contacts, snapshot.heardPackets) {
        val byKey = linkedMapOf<String, MapNode>()
        snapshot.contacts.forEach { contact ->
            if (contact.hasLocation && validCoordinate(contact.latitude, contact.longitude)) {
                byKey[contact.key.lowercase()] = MapNode(
                    contact.key, contact.name.ifBlank { contact.key.take(8) },
                    contact.latitude, contact.longitude, contact.type
                )
            }
        }
        snapshot.heardPackets.forEach { packet ->
            if (packet.type == 0x04 && packet.hasLocation &&
                packet.key.isNotBlank() && validCoordinate(packet.latitude, packet.longitude)
            ) {
                byKey.putIfAbsent(
                    packet.key.lowercase(),
                    MapNode(packet.key, packet.name.ifBlank { packet.key.take(8) },
                        packet.latitude, packet.longitude, packet.role)
                )
            }
        }
        byKey.values.toList()
    }

    // Flood paths store repeater key hashes, sender-side first. A one-hop packet still
    // describes a drawable route when its advertised sender has a known location:
    // sender -> repeater. Never guess when a hop hash is missing or ambiguous.
    val packetsWithHops = remember(snapshot.heardPackets) {
        snapshot.heardPackets.count { it.flood && it.hops.isNotEmpty() }
    }
    val paths = remember(snapshot.heardPackets, nodes) {
        snapshot.heardPackets.mapNotNull { packet ->
            if (!packet.flood || packet.hops.isEmpty()) return@mapNotNull null
            val resolvedHops = packet.hops.map { hop ->
                nodes.filter { it.key.startsWith(hop, ignoreCase = true) }
            }
            if (resolvedHops.any { it.size != 1 }) return@mapNotNull null

            val routePoints = buildList {
                // Advert packets identify the originating node; include it before the
                // sender-side-first repeater hashes when that node is geolocated.
                if (packet.key.isNotBlank()) {
                    nodes.firstOrNull { it.key.equals(packet.key, ignoreCase = true) }?.let { sender ->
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
    var mapDiagnostics by remember { mutableStateOf("Waiting for map style…") }
    var renderDiagnostics by remember { mutableStateOf("Waiting for camera idle…") }
    var showCoordinates by remember { mutableStateOf(false) }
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

    val latestNodes by rememberUpdatedState(nodes)

    LaunchedEffect(mapView) {
        mapView.getMapAsync { readyMap ->
            map = readyMap
            readyMap.uiSettings.isAttributionEnabled = true
            readyMap.setStyle(Style.Builder().fromUri(MAP_STYLE)) { style ->
                style.addSource(GeoJsonSource(NODE_SOURCE, FeatureCollection.fromFeatures(latestNodes.map { node ->
                    Feature.fromGeometry(Point.fromLngLat(node.longitude, node.latitude)).apply {
                        addStringProperty("name", node.name)
                        addNumberProperty("type", node.type)
                    }
                })))
                // Independent static control: central Reykjavik, not a radio contact.
                style.addSource(GeoJsonSource(CONTROL_SOURCE, FeatureCollection.fromFeatures(
                    listOf(Feature.fromGeometry(Point.fromLngLat(-21.94, 64.145)))
                )))
                style.addSource(GeoJsonSource(PATH_SOURCE, FeatureCollection.fromFeatures(emptyArray<Feature>())))
                style.addLayer(
                    LineLayer("meshtop-packet-lines", PATH_SOURCE).withProperties(
                        lineColor("#39C6A5"),
                        lineWidth(2.5f),
                        lineOpacity(0.72f)
                    )
                )
                style.addLayer(
                    CircleLayer("meshtop-node-points", NODE_SOURCE).withProperties(
                        circleRadius(12f),
                        circleColor("#FF3030"),
                        circleStrokeColor("#FFFFFF"),
                        circleStrokeWidth(3f)
                    )
                )
                style.addLayer(
                    SymbolLayer("meshtop-node-labels", NODE_SOURCE).withProperties(
                        textField("{name}"),
                        textSize(10f),
                        textColor("#F2F6F7"),
                        textHaloColor("#101619"),
                        textHaloWidth(1.2f)
                    )
                )
                style.addLayer(
                    CircleLayer("meshtop-control-point", CONTROL_SOURCE).withProperties(
                        circleRadius(16f),
                        circleColor("#FFFF00"),
                        circleStrokeColor("#000000"),
                        circleStrokeWidth(3f)
                    )
                )
                mapDiagnostics = "Style loaded · node source added · control source added"
                styleReady = true
            }
        }
    }

    DisposableEffect(map, styleReady, mapView) {
        val activeMap = map
        if (activeMap == null || !styleReady) {
            onDispose { }
        } else {
            val listener = MapLibreMap.OnCameraIdleListener {
                val camera = activeMap.cameraPosition
                val target = camera.target
                val rendered = activeMap.queryRenderedFeatures(
                    RectF(0f, 0f, mapView.width.toFloat(), mapView.height.toFloat()),
                    "meshtop-node-points"
                ).size
                val controlRendered = activeMap.queryRenderedFeatures(
                    RectF(0f, 0f, mapView.width.toFloat(), mapView.height.toFloat()),
                    "meshtop-control-point"
                ).size
                renderDiagnostics = "Rendered points: $rendered · control: $controlRendered · zoom ${"%.1f".format(camera.zoom)}" +
                    (target?.let { "\nCamera: ${"%.4f".format(it.latitude)}, ${"%.4f".format(it.longitude)}" } ?: "")
            }
            activeMap.addOnCameraIdleListener(listener)
            onDispose { activeMap.removeOnCameraIdleListener(listener) }
        }
    }

    val nodeSignature = remember(nodes) {
        nodes.joinToString("|") { "${it.key}:${it.latitude}:${it.longitude}" }
    }

    LaunchedEffect(map, styleReady, nodes) {
        if (!styleReady) return@LaunchedEffect
        val source = map?.style?.getSourceAs<GeoJsonSource>(NODE_SOURCE) ?: return@LaunchedEffect
        val features = nodes.map { node ->
            Feature.fromGeometry(Point.fromLngLat(node.longitude, node.latitude)).apply {
                addStringProperty("name", node.name)
                addNumberProperty("type", node.type)
            }
        }
        source.setGeoJson(FeatureCollection.fromFeatures(features).toJson())
        nodeUpdates++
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

    LaunchedEffect(map, styleReady, nodes, showCoordinates) {
        if (!styleReady) return@LaunchedEffect
        val currentStyle = map?.style ?: return@LaunchedEffect
        val nodeFeatures = nodes.map { node ->
            Feature.fromGeometry(Point.fromLngLat(node.longitude, node.latitude)).apply {
                addStringProperty("name", node.name)
                addNumberProperty("type", node.type)
            }
        }
        val nodeSource = currentStyle.getSourceAs<GeoJsonSource>(NODE_SOURCE)
        val pointLayerPresent = currentStyle.getLayer("meshtop-node-points") != null
        val labelLayerPresent = currentStyle.getLayer("meshtop-node-labels") != null
        val camera = map?.cameraPosition
        mapDiagnostics = buildString {
            append("Node features: ${nodeFeatures.size} · source: ${if (nodeSource != null) "OK" else "MISSING"}")
            append(" · point layer: ${if (pointLayerPresent) "OK" else "MISSING"}")
            append(" · labels: ${if (labelLayerPresent) "OK" else "MISSING"}")
            if (showCoordinates && nodeFeatures.isNotEmpty()) {
                append("\nFeature coordinates:")
                nodes.forEach { node ->
                    append("\n${node.name}: ${"%.5f".format(node.latitude)}, ${"%.5f".format(node.longitude)}")
                }
            }
            val cameraTarget = camera?.target
            if (camera != null && cameraTarget != null) {
                append("\nCamera at data update: ${"%.4f".format(cameraTarget.latitude)}, ${"%.4f".format(cameraTarget.longitude)} · zoom ${"%.1f".format(camera.zoom)}")
            }
        }

        if (nodes.isNotEmpty() && nodeSignature != framedSignature) {
            val boundsBuilder = LatLngBounds.Builder()
            nodes.forEach { boundsBuilder.include(LatLng(it.latitude, it.longitude)) }
            if (nodes.size == 1) {
                val only = nodes.single()
                map?.animateCamera(
                    CameraUpdateFactory.newCameraPosition(
                        CameraPosition.Builder()
                            .target(LatLng(only.latitude, only.longitude))
                            .zoom(8.5)
                            .build()
                    )
                )
            } else {
                map?.animateCamera(CameraUpdateFactory.newLatLngBounds(boundsBuilder.build(), 72))
            }
            framedSignature = nodeSignature
        }
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())

        Surface(
            color = MapPanel,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.align(Alignment.TopStart).padding(10.dp)
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
                Text("LIVE RADIO MAP", color = MapTeal, fontSize = 11.sp)
                Text(
                    "${nodes.size} located nodes  ·  ${paths.size} resolved packet paths  ·  ${snapshot.heardPackets.size} heard packets",
                    color = Color.White,
                    fontSize = 12.sp
                )
                Text(
                    if (snapshot.stateName == "Connected") "RADIO CONNECTED" else "RADIO DISCONNECTED",
                    color = MapMuted,
                    fontSize = 9.sp
                )
                Text(mapDiagnostics, color = MapMuted, fontSize = 9.sp)
                Text(renderDiagnostics, color = MapMuted, fontSize = 9.sp)
                Text("Node source updates: $nodeUpdates", color = MapMuted, fontSize = 9.sp)
                Text(if (showCoordinates) "Hide coordinates" else "Show coordinates",
                    color = MapTeal, fontSize = 11.sp,
                    modifier = Modifier.clickable { showCoordinates = !showCoordinates }.padding(vertical = 4.dp))
            }
        }

        if (nodes.isEmpty()) {
            Surface(
                color = MapPanel,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.align(Alignment.Center).padding(24.dp)
            ) {
                Text(
                    "No node coordinates received yet. The map will populate as the connected radio reports geolocated contacts or hears adverts containing location data.",
                    color = Color.White,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(16.dp)
                )
            }
        } else if (paths.isEmpty() && showCoordinates) {
            Surface(
                color = MapPanel,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.align(Alignment.BottomCenter).padding(10.dp)
            ) {
                Text(
                    if (packetsWithHops == 0) {
                        "No flooded packets with repeater-hop data have been heard yet. Paths appear when traffic is received through one or more repeaters."
                    } else {
                        "Flooded packets with hop data have been heard, but there is not yet a complete route with at least two uniquely located nodes. Advertised sender locations are included when available."
                    },
                    color = MapMuted,
                    fontSize = 10.sp,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }
    }
}

private fun validCoordinate(latitude: Double, longitude: Double): Boolean =
    latitude.isFinite() && longitude.isFinite() &&
        latitude in -90.0..90.0 && longitude in -180.0..180.0 &&
        !(latitude == 0.0 && longitude == 0.0)
