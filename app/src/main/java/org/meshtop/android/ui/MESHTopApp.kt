package org.meshtop.android.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import org.meshtop.android.ble.NearbyRadio
import org.meshtop.android.ui.screens.RadioViewModel

private val Ink = Color(0xFF101619)
private val Panel = Color(0xFF192328)
private val Teal = Color(0xFF39C6A5)
private val Muted = Color(0xFF91A4AA)
private val Amber = Color(0xFFFFB45C)

private val tabs = listOf("MAP", "FEED", "CHATTER", "MY NODES", "MESH", "STATUS")

@Composable
fun MESHTopApp(vm: RadioViewModel = viewModel()) {
    var selected by remember { mutableStateOf("MAP") }
    val icons = listOf(Icons.Default.Map, Icons.Default.List, Icons.Default.Forum, Icons.Default.Hub, Icons.Default.Message, Icons.Default.MonitorHeart)
    MaterialTheme(colorScheme = darkColorScheme(primary = Teal, background = Ink, surface = Panel, onBackground = Color.White, onSurface = Color.White)) {
        BoxWithConstraints(Modifier.fillMaxSize().background(Ink)) {
            val compact = maxWidth < 600.dp
            if (compact) {
                Scaffold(containerColor = Ink, bottomBar = {
                    NavigationBar(containerColor = Panel) {
                        tabs.forEachIndexed { index, tab ->
                            NavigationBarItem(selected = selected == tab, onClick = { selected = tab }, icon = { Icon(icons[index], tab) }, label = { Text(tab, fontSize = 9.sp) }, alwaysShowLabel = false)
                        }
                    }
                }) { padding ->
                    Column(Modifier.fillMaxSize().padding(padding).padding(14.dp)) {
                        Header()
                        Spacer(Modifier.height(14.dp))
                        MainPage(selected, vm)
                    }
                }
            } else {
                Row(Modifier.fillMaxSize()) {
                    NavigationRail(containerColor = Panel, contentColor = Color.White, header = {
                        Text("M", color = Teal, fontSize = 25.sp, fontWeight = FontWeight.Black, modifier = Modifier.padding(16.dp))
                    }) {
                        tabs.forEachIndexed { index, tab ->
                            NavigationRailItem(selected = selected == tab, onClick = { selected = tab }, icon = { Icon(icons[index], tab) }, label = { Text(tab, fontSize = 9.sp) }, alwaysShowLabel = false)
                        }
                    }
                    Column(Modifier.fillMaxSize().padding(18.dp)) {
                        Header()
                        Spacer(Modifier.height(18.dp))
                        MainPage(selected, vm)
                    }
                }
            }
        }
    }
}

@Composable
private fun Header() {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Column {
            Text("MESHTop", color = Color.White, fontSize = 25.sp, fontWeight = FontWeight.Bold)
            Text("ANDROID  ·  MESHCORE COMPANION", color = Muted, fontSize = 10.sp, letterSpacing = 1.4.sp)
        }
        Surface(color = Panel, shape = RoundedCornerShape(20.dp)) {
            Text("●  COMPANION CLIENT", color = Teal, fontSize = 10.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
        }
    }
}

@Composable
private fun MainPage(page: String, vm: RadioViewModel) {
    when (page) {
        "MESH" -> RadioScreen(vm)
        "STATUS" -> DiagnosticsScreen(vm)
        "MAP" -> PlaceholderScreen("LIVE MESH MAP", "MeshCore packet paths and node positions will appear here. MapLibre and PMTiles are scheduled for the mapping milestone.", Icons.Default.Map)
        "FEED" -> PlaceholderScreen("NETWORK FEED", "Radio packet events and CoreScope traffic will appear here.", Icons.Default.List)
        "CHATTER" -> PlaceholderScreen("CHATTER", "Regional channel activity from CoreScope will appear here.", Icons.Default.Forum)
        "MY NODES" -> PlaceholderScreen("MY NODES", "Saved nodes, activity and quiet-node alerts will appear here.", Icons.Default.Hub)
        else -> PlaceholderScreen("RADIO STATUS", "Companion connection, radio health, packet rate and data-source diagnostics.", Icons.Default.MonitorHeart)
    }
}

@Composable
private fun PlaceholderScreen(title: String, description: String, icon: androidx.compose.ui.graphics.vector.ImageVector) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(title, color = Teal, fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp)
        Surface(color = Panel, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(icon, null, tint = Teal, modifier = Modifier.size(54.dp))
                Spacer(Modifier.height(14.dp))
                Text(description, color = Muted, fontSize = 14.sp)
            }
        }
    }
}

@Composable
private fun DiagnosticsScreen(vm: RadioViewModel) {
    val ble by vm.bleDiagnostics.collectAsState()
    val radio by vm.snapshot.collectAsState()
    val transport by vm.transportState.collectAsState()
    val parseError by vm.snapshotParseError.collectAsState()
    val rawSnapshot by vm.snapshotRaw.collectAsState()
    val protocolEvents by vm.protocolEvents.collectAsState()
    val context = LocalContext.current
    val handshakeStatus = when (radio.stateName) {
        "Connected" -> "R_READY / companion protocol ready"
        "Syncing" -> "Waiting for R_READY / initial synchronization"
        else -> "Not ready (${radio.stateName})"
    }
    val diagnosticReport = remember(ble, radio, transport, handshakeStatus, parseError, rawSnapshot, protocolEvents) {
        buildString {
            appendLine("MESHTop Android diagnostics")
            appendLine("Transport: $transport")
            appendLine("Device: ${ble.deviceName} (${ble.deviceAddress})")
            appendLine("Bond: ${ble.bondState}; GATT: ${ble.connectionState}; status: ${ble.lastGattStatus}; MTU: ${ble.mtu}")
            appendLine("Service discovery: ${ble.serviceDiscovery}; NUS: ${ble.serviceFound}")
            appendLine("TX: ${ble.txProperties}; RX: ${ble.rxProperties}; write mode: ${ble.writeMode}")
            appendLine("Notifications: ${ble.localNotifications}; CCCD: ${ble.cccdStatus}")
            appendLine("Protocol: ${radio.stateName} — ${radio.status}")
            appendLine("Snapshot parse error: $parseError")
            if (parseError != "None") appendLine("Raw native snapshot: $rawSnapshot")
            appendLine("Recent native protocol events:")
            protocolEvents.takeLast(40).forEach { appendLine(it) }
            appendLine("Handshake: $handshakeStatus")
            appendLine("Identity: ${radio.selfName}; firmware: ${radio.firmware}; battery: ${radio.batteryMv}")
            appendLine("Contacts: ${radio.contacts.size}; channels: ${radio.channels.size}; conversations: ${radio.conversations.size}")
            appendLine("RX frames/bytes: ${ble.receivedFrames}/${ble.receivedBytes}; TX queued/completed/bytes: ${ble.transmittedFramesQueued}/${ble.transmittedFramesCompleted}/${ble.transmittedBytes}")
            appendLine("Write queue/errors: ${ble.writeQueueDepth}/${ble.writeErrors}")
            appendLine("Last RX: ${ble.lastRxAt} ${ble.lastRxHex}")
            appendLine("Last TX: ${ble.lastTxAt} ${ble.lastTxHex}")
            appendLine("Last event: ${ble.lastEvent}")
        }
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("BLE / PROTOCOL DIAGNOSTICS", color = Teal, fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
        OutlinedButton(onClick = {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("MESHTop diagnostics", diagnosticReport))
            Toast.makeText(context, "Diagnostics copied", Toast.LENGTH_SHORT).show()
        }) { Text("Copy diagnostic report") }
        DiagnosticCard("CONNECTION", listOf(
            "Transport" to transport,
            "Device" to ble.deviceName,
            "Address" to ble.deviceAddress,
            "Android bond" to ble.bondState,
            "GATT state" to ble.connectionState,
            "Last GATT status" to ble.lastGattStatus,
            "Negotiated MTU" to ble.mtu.toString()
        ))
        DiagnosticCard("GATT SERVICES", listOf(
            "Service discovery" to ble.serviceDiscovery,
            "MeshCore NUS found" to if (ble.serviceFound) "Yes" else "No",
            "TX characteristic" to ble.txProperties,
            "RX characteristic" to ble.rxProperties,
            "Selected write mode" to ble.writeMode,
            "Local notifications" to ble.localNotifications,
            "CCCD subscription" to ble.cccdStatus
        ))
        DiagnosticCard("RADIO COMPANION PROTOCOL", listOf(
            "Protocol state" to radio.stateName,
            "Snapshot parse error" to parseError,
            "Handshake / readiness" to handshakeStatus,
            "Protocol status" to radio.status,
            "Radio identity" to radio.selfName.ifBlank { "Not received" },
            "Firmware" to radio.firmware.ifBlank { "Not received" },
            "Battery" to if (radio.batteryMv > 0) "${radio.batteryMv} mV" else "Not reported",
            "Contacts received" to radio.contacts.size.toString(),
            "Channels received" to radio.channels.size.toString(),
            "Conversations" to radio.conversations.size.toString()
        ))
        DiagnosticCard("FRAME COUNTERS", listOf(
            "Notifications received" to ble.receivedFrames.toString(),
            "Notification bytes" to ble.receivedBytes.toString(),
            "Frames queued for write" to ble.transmittedFramesQueued.toString(),
            "Writes confirmed" to ble.transmittedFramesCompleted.toString(),
            "Bytes queued for write" to ble.transmittedBytes.toString(),
            "Pending write queue" to ble.writeQueueDepth.toString(),
            "Write errors" to ble.writeErrors.toString()
        ))
        DiagnosticCard("LAST FRAME ACTIVITY", listOf(
            "Last RX time" to ble.lastRxAt,
            "Last RX bytes (hex)" to ble.lastRxHex,
            "Last TX time" to ble.lastTxAt,
            "Last TX bytes (hex)" to ble.lastTxHex,
            "Last event" to ble.lastEvent
        ))
        DiagnosticCard("NATIVE PROTOCOL TRACE", listOf(
            "Events captured" to protocolEvents.size.toString(),
            "Latest event" to (protocolEvents.lastOrNull() ?: "No native events yet"),
            "Snapshot parser" to parseError
        ))
        if (parseError != "None") {
            DiagnosticCard("RAW NATIVE SNAPSHOT", listOf("JSON (truncated)" to rawSnapshot))
        }
        if (protocolEvents.isNotEmpty()) {
            DiagnosticCard("RECENT NATIVE EVENTS", protocolEvents.takeLast(24).mapIndexed { index, event ->
                "Event ${protocolEvents.size - minOf(24, protocolEvents.size) + index + 1}" to event
            })
        }
        Text(
            "Diagnostic guidance: if notifications received remains 0, investigate GATT notification subscription or radio output. If RX increases but protocol stays Syncing, the companion frames are arriving but the protocol handshake/synchronization is not completing. If protocol reaches Connected but contacts/channels remain empty, investigate the relevant radio responses.",
            color = Muted, fontSize = 11.sp
        )
    }
}

@Composable
private fun DiagnosticCard(title: String, rows: List<Pair<String, String>>) {
    Surface(color = Panel, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Text(title, color = Teal, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
            rows.forEach { (label, value) ->
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(label, color = Muted, fontSize = 9.sp)
                    Text(value, color = Color.White, fontSize = 11.sp)
                }
            }
        }
    }
}


@Composable
private fun RadioScreen(vm: RadioViewModel) {
    val devices by vm.devices.collectAsState()
    val scanning by vm.scanning.collectAsState()
    val transport by vm.transportState.collectAsState()
    val snapshot by vm.snapshot.collectAsState()
    val permissions = if (Build.VERSION.SDK_INT >= 31) {
        arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.all { it }) vm.startScan()
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("MESHCORE COMPANION", color = Teal, fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.3.sp)
        Surface(color = Panel, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(snapshot.stateName.uppercase(), color = if (snapshot.stateName == "Connected") Teal else Amber, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                Text(transport, color = Color.White, fontSize = 13.sp)
                if (snapshot.deviceName.isNotBlank()) Text(snapshot.deviceName, color = Muted, fontSize = 11.sp)
                if (snapshot.selfName.isNotBlank()) Text("Radio identity: ${snapshot.selfName}", color = Muted, fontSize = 11.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { permissionLauncher.launch(permissions) }, enabled = !scanning) {
                        Icon(Icons.Default.BluetoothSearching, null); Spacer(Modifier.width(6.dp)); Text("Scan radios")
                    }
                    OutlinedButton(onClick = vm::stopScan, enabled = scanning) { Text("Stop") }
                    OutlinedButton(onClick = vm::disconnect) { Text("Disconnect") }
                }
            }
        }
        Text(if (scanning) "SCANNING FOR MESHCORE COMPANIONS…" else "${devices.size} COMPANION CANDIDATES", color = Muted, fontSize = 10.sp, letterSpacing = 1.sp)
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(devices, key = { it.address }) { radio -> RadioRow(radio) { vm.connect(radio.address, radio.name) } }
            if (snapshot.conversations.isNotEmpty()) {
                item { SectionLabel("RADIO CONVERSATIONS") }
                items(snapshot.conversations, key = { it.id }) { conversation ->
                    InfoRow(conversation.title, "${if (conversation.isChannel) "Channel" else "Direct message"} · ${conversation.messageCount} messages · ${conversation.unread} unread", conversation.id)
                }
            }
            if (snapshot.contacts.isNotEmpty()) {
                item { SectionLabel("CONTACTS · ${snapshot.contacts.size}") }
                items(snapshot.contacts, key = { it.key }) { contact ->
                    InfoRow(contact.name.ifBlank { contact.key.take(12) }, "${contact.key.take(16)} · type ${contact.type}${if (contact.favorite) " · favourite" else ""}", null)
                }
            }
            if (snapshot.channels.isNotEmpty()) {
                item { SectionLabel("CHANNELS") }
                items(snapshot.channels, key = { it.index }) { channel -> InfoRow(channel.name, "Radio slot ${channel.index}", null) }
            }
        }
        Text("Pairing is handled by Android's system Bluetooth UI. If prompted, enter the radio's BLE PIN (MeshCore default: 123456 unless changed).", color = Muted, fontSize = 10.sp)
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(text, color = Teal, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.1.sp, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
}

@Composable
private fun RadioRow(radio: NearbyRadio, onClick: () -> Unit) {
    Surface(color = Panel, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(Modifier.padding(13.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Bluetooth, null, tint = Teal)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(radio.name, color = Color.White, fontWeight = FontWeight.SemiBold)
                Text(radio.address, color = Muted, fontSize = 10.sp)
                Text(if (radio.advertisesNus) "Nordic UART service advertised" else "MeshCore name match", color = Teal, fontSize = 9.sp)
            }
            Text("${radio.rssi} dBm", color = Muted, fontSize = 11.sp)
        }
    }
}

@Composable
private fun InfoRow(title: String, detail: String, trailing: String?) {
    Surface(color = Panel, shape = RoundedCornerShape(9.dp), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Text(detail, color = Muted, fontSize = 10.sp)
            }
            if (trailing != null) Text(trailing, color = Muted, fontSize = 9.sp)
        }
    }
}
