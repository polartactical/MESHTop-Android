package org.meshtop.android.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import org.meshtop.android.ble.NearbyRadio
import org.meshtop.android.ui.screens.RadioViewModel
import org.meshtop.android.ui.screens.RadioConversation
import org.meshtop.android.ui.screens.RadioMessage
import org.meshtop.android.ui.screens.RadioContact
import org.meshtop.android.ui.screens.RadioSnapshot
import org.meshtop.android.ui.screens.AdvertSendState
import org.meshtop.android.ui.screens.LiveMapScreen
import org.meshtop.android.ui.screens.PacketFeedScreen
import org.meshtop.android.ui.screens.MyNodesScreen
import org.meshtop.android.ui.screens.MyNodesViewModel
import org.meshtop.android.ui.screens.AppPreferences
import org.meshtop.android.ui.screens.AppSettingsViewModel
import org.meshtop.android.ui.screens.OfflineMapPackViewModel
import org.meshtop.android.ui.screens.AppSettingsScreen
import org.meshtop.android.BuildConfig
import java.text.DateFormat
import java.util.Date

private val Ink = Color(0xFF101619)
private val Panel = Color(0xFF192328)
private val Teal = Color(0xFF39C6A5)
private val Muted = Color(0xFF91A4AA)
private val Amber = Color(0xFFFFB45C)

private val tabs = listOf("MAP", "FEED", "CHATTER", "MY NODES", "MESH", "STATUS")

@Composable
fun MESHTopApp(vm: RadioViewModel = viewModel()) {
    var selected by rememberSaveable { mutableStateOf("MAP") }
    var settingsFrom by rememberSaveable { mutableStateOf("STATUS") }
    val settings: AppSettingsViewModel = viewModel()
    val offlineMaps: OfflineMapPackViewModel = viewModel()
    val preferences by settings.state.collectAsState()
    val watches: MyNodesViewModel = viewModel()
    val openSettings: () -> Unit = {
        if (selected != "SETTINGS") {
            settingsFrom = selected
            selected = "SETTINGS"
        }
    }
    val closeSettings: () -> Unit = { selected = settingsFrom.takeIf { it in tabs } ?: "STATUS" }
    val screenView = LocalView.current
    // Keep the display on only while the app's view is visible; no wake lock or background service.
    DisposableEffect(screenView, preferences.keepScreenAwake) {
        val previous = screenView.keepScreenOn
        screenView.keepScreenOn = previous || preferences.keepScreenAwake
        onDispose { screenView.keepScreenOn = previous }
    }
    val quietCount by remember(watches) {
        watches.state.map { it.quietCount }.distinctUntilChanged()
    }.collectAsState(initial = 0)
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, watches) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> watches.setForeground(true)
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_DESTROY -> watches.setForeground(false)
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        watches.setForeground(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        onDispose {
            owner.lifecycle.removeObserver(observer)
            watches.setForeground(false)
        }
    }
    LaunchedEffect(vm, watches) {
        combine(vm.snapshot, vm.nodeArchive) { radio, archive -> radio to archive }
            .collect { (radio, archive) -> watches.observe(radio, archive) }
    }
    val icons = listOf(Icons.Default.Map, Icons.Default.List, Icons.Default.Forum, Icons.Default.Hub, Icons.Default.Message, Icons.Default.MonitorHeart)

    // Child handlers (conversation/contact details and simulation) have priority.
    // At the root Map, leave Back to Android rather than trapping the user.
    BackHandler(enabled = selected != "MAP") {
        if (selected == "SETTINGS") closeSettings() else selected = "MAP"
    }

    MaterialTheme(colorScheme = darkColorScheme(primary = Teal, background = Ink, surface = Panel, onBackground = Color.White, onSurface = Color.White)) {
        BoxWithConstraints(Modifier.fillMaxSize().background(Ink)) {
            val shortWindow = maxHeight < 420.dp
            val useRail = maxWidth >= 600.dp || (shortWindow && maxWidth >= 480.dp)
            Scaffold(containerColor = Ink, bottomBar = {
                if (!useRail) {
                    NavigationBar(containerColor = Panel) {
                        tabs.forEachIndexed { index, tab ->
                            NavigationBarItem(selected = selected == tab, onClick = { selected = tab }, icon = { NavigationTabIcon(icons[index], tab, quietCount) }, label = { Text(tab, fontSize = 9.sp) }, alwaysShowLabel = false)
                        }
                    }
                }
            }) { padding ->
                Row(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                    if (useRail) {
                        NavigationRail(containerColor = Panel, contentColor = Color.White) {
                            if (!shortWindow) {
                                Text("M", color = Teal, fontSize = 25.sp, fontWeight = FontWeight.Black, modifier = Modifier.padding(16.dp))
                            }
                            // A short landscape rail may not fit all destinations.
                            // Scroll the rail independently so no tab becomes inaccessible.
                            Column(
                                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                tabs.forEachIndexed { index, tab ->
                                    NavigationRailItem(selected = selected == tab, onClick = { selected = tab }, icon = { NavigationTabIcon(icons[index], tab, quietCount) }, label = { Text(tab, fontSize = 9.sp) }, alwaysShowLabel = false)
                                }
                                if (shortWindow || preferences.compactHeader) {
                                    NavigationRailItem(
                                        selected = selected == "SETTINGS", onClick = openSettings,
                                        icon = { Icon(Icons.Default.Settings, contentDescription = "Application settings") },
                                        label = { Text("SETTINGS", fontSize = 9.sp) }, alwaysShowLabel = false
                                    )
                                }
                            }
                        }
                    }
                    // Keep MainPage at one composition location when changing window size,
                    // so a rotation doesn't swap out the entire screen or its Back handler.
                    Column(Modifier.weight(1f).fillMaxHeight().padding(if (shortWindow) 8.dp else if (useRail) 18.dp else 14.dp)) {
                        if (!shortWindow && !preferences.compactHeader) {
                            Header(onSettings = openSettings, settingsOpen = selected == "SETTINGS")
                            Spacer(Modifier.height(if (useRail) 18.dp else 14.dp))
                        }
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            MainPage(selected, vm, watches, settings, preferences, offlineMaps, openSettings, closeSettings)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NavigationTabIcon(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tab: String,
    quietCount: Int
) {
    if (tab == "MY NODES" && quietCount > 0) {
        BadgedBox(badge = { Badge(containerColor = Amber, contentColor = Ink) {
            Text(if (quietCount > 99) "99+" else quietCount.toString())
        } }) { Icon(icon, "$tab, $quietCount quiet") }
    } else {
        Icon(icon, tab)
    }
}

@Composable
private fun Header(onSettings: () -> Unit, settingsOpen: Boolean) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Column {
            Text("MESHTop", color = Color.White, fontSize = 25.sp, fontWeight = FontWeight.Bold)
            Text("ANDROID  ·  MESHCORE COMPANION", color = Muted, fontSize = 10.sp, letterSpacing = 1.4.sp)
        }
        if (!settingsOpen) IconButton(onClick = onSettings) {
            Icon(Icons.Default.Settings, contentDescription = "Application settings", tint = Teal)
        }
    }
}

@Composable
private fun MainPage(
    page: String,
    vm: RadioViewModel,
    watches: MyNodesViewModel,
    settings: AppSettingsViewModel,
    preferences: AppPreferences,
    offlineMaps: OfflineMapPackViewModel,
    openSettings: () -> Unit,
    closeSettings: () -> Unit
) {
    when (page) {
        "SETTINGS" -> AppSettingsScreen(settings, offlineMaps, watches, vm, closeSettings)
        "MESH" -> RadioScreen(vm, preferences.confirmConnectionActions)
        "STATUS" -> DiagnosticsScreen(vm, preferences.showRecentProtocolEvents, openSettings)
        "MAP" -> LiveMapScreen(vm, settings, offlineMaps)
        "FEED" -> PacketFeedScreen(vm, preferences.openSavedAnalytics)
        "CHATTER" -> PlaceholderScreen("CHATTER", "Regional channel activity from CoreScope will appear here.", Icons.Default.Forum)
        "MY NODES" -> MyNodesScreen(watches)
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
private fun DiagnosticsScreen(vm: RadioViewModel, showRecentEvents: Boolean, openSettings: () -> Unit) {
    val ble by vm.bleDiagnostics.collectAsState()
    val radio by vm.snapshot.collectAsState()
    val transport by vm.transportState.collectAsState()
    val parseError by vm.snapshotParseError.collectAsState()
    val rawSnapshot by vm.snapshotRaw.collectAsState()
    val pumpStatus by vm.pumpStatus.collectAsState()
    val historyStatus by vm.historyStatus.collectAsState()
    val protocolEvents by vm.protocolEvents.collectAsState()
    val context = LocalContext.current
    val handshakeStatus = when (radio.stateName) {
        "Connected" -> "R_READY / companion protocol ready"
        "Syncing" -> "Waiting for R_READY / initial synchronization"
        else -> "Not ready (${radio.stateName})"
    }
    val diagnosticReport = remember(ble, radio, transport, handshakeStatus, parseError, rawSnapshot, protocolEvents, pumpStatus, historyStatus) {
        buildString {
            appendLine("MESHTop Android diagnostics")
            appendLine("App version: ${BuildConfig.VERSION_NAME} (versionCode ${BuildConfig.VERSION_CODE})")
            appendLine("Build type: ${BuildConfig.BUILD_TYPE}; Git commit: ${BuildConfig.GIT_COMMIT}")
            appendLine("Transport: $transport")
            appendLine("Protocol pump: $pumpStatus")
            appendLine("History storage: $historyStatus")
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
            appendLine("Advert command: ${radio.advertState} · mode=${if (radio.advertFlood) "flood" else "direct"} · radioError=${radio.advertErrorCode}")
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
        OutlinedButton(onClick = openSettings, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Default.Settings, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Application settings")
        }
        Text("BLE / PROTOCOL DIAGNOSTICS", color = Teal, fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
        OutlinedButton(onClick = {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("MESHTop diagnostics", diagnosticReport))
            Toast.makeText(context, "Diagnostics copied", Toast.LENGTH_SHORT).show()
        }) { Text("Copy diagnostic report") }
        DiagnosticCard("APPLICATION BUILD", listOf(
            "MESHTop version" to BuildConfig.VERSION_NAME,
            "Version code" to BuildConfig.VERSION_CODE.toString(),
            "Build type" to BuildConfig.BUILD_TYPE,
            "Git commit" to BuildConfig.GIT_COMMIT
        ))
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
            "Protocol pump" to pumpStatus,
            "History storage" to historyStatus,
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
        if (showRecentEvents && protocolEvents.isNotEmpty()) {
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


@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RadioScreen(vm: RadioViewModel, confirmConnectionActions: Boolean) {
    val devices by vm.devices.collectAsState()
    val scanning by vm.scanning.collectAsState()
    val transport by vm.transportState.collectAsState()
    val snapshot by vm.snapshot.collectAsState()
    val ble by vm.bleDiagnostics.collectAsState()
    val pumpStatus by vm.pumpStatus.collectAsState()
    var selectedConversationId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedContactKey by rememberSaveable { mutableStateOf<String?>(null) }
    val menuListState = rememberLazyListState()
    var connectionAction by rememberSaveable { mutableStateOf<String?>(null) }
    fun requestConnectionAction(action: String) {
        if (confirmConnectionActions) connectionAction = action
        else if (action == "Reconnect") vm.reconnect() else vm.disconnect()
    }
    val selectedConversation = snapshot.conversations.firstOrNull { it.id == selectedConversationId }
    val selectedContact = snapshot.contacts.firstOrNull { it.key == selectedContactKey }

    // System edge swipe / Back button follows the same path as the visible
    // in-screen arrows, without leaving MESH or disconnecting the companion.
    BackHandler(enabled = selectedContact != null || selectedConversation != null) {
        if (selectedContact != null) selectedContactKey = null
        else selectedConversationId = null
    }

    if (selectedContact != null) {
        ContactDetailsScreen(
            contact = selectedContact,
            connected = snapshot.stateName == "Connected",
            vm = vm,
            onBack = { selectedContactKey = null },
            onChat = {
                val id = vm.openDirectMessage(selectedContact.key)
                if (id.isNotBlank()) {
                    selectedContactKey = null
                    selectedConversationId = id
                }
            }
        )
        return
    }
    if (selectedContactKey != null && selectedContact == null) selectedContactKey = null

    if (selectedConversation != null) {
        ConversationScreen(
            conversation = selectedConversation,
            connected = snapshot.stateName == "Connected",
            onBack = { selectedConversationId = null },
            onSend = { message -> vm.sendText(selectedConversation.id, message) }
        )
        return
    }
    if (selectedConversationId != null && snapshot.conversations.none { it.id == selectedConversationId }) {
        selectedConversationId = null
    }

    val permissions = if (Build.VERSION.SDK_INT >= 31) {
        arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.all { it }) vm.startScan()
    }
    // One bounded LazyColumn for everything, including connection controls.
    // They scroll away rather than permanently consuming the list's height.
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        state = menuListState,
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(bottom = 8.dp)
    ) {
        item(key = "mesh-heading") {
            Text("MESHCORE COMPANION", color = Teal, fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.3.sp)
        }
        item(key = "mesh-connection") {
            Surface(color = Panel, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(snapshot.stateName.uppercase(), color = if (snapshot.stateName == "Connected") Teal else Amber, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    Text(transport, color = Color.White, fontSize = 13.sp)
                    Text(pumpStatus, color = if (pumpStatus.contains("recommended") || pumpStatus.contains("recovering")) Amber else Muted, fontSize = 10.sp)
                    if (snapshot.deviceName.isNotBlank()) Text(snapshot.deviceName, color = Muted, fontSize = 11.sp)
                    if (snapshot.selfName.isNotBlank()) Text("Radio identity: ${snapshot.selfName}", color = Muted, fontSize = 11.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Button(onClick = { permissionLauncher.launch(permissions) }, enabled = !scanning) {
                            Icon(Icons.Default.BluetoothSearching, null); Spacer(Modifier.width(6.dp)); Text("Scan radios")
                        }
                        OutlinedButton(onClick = vm::stopScan, enabled = scanning) { Text("Stop") }
                        OutlinedButton(onClick = { requestConnectionAction("Disconnect") }) { Text("Disconnect") }
                        OutlinedButton(onClick = { requestConnectionAction("Reconnect") }, enabled = ble.deviceAddress != "—" && ble.deviceAddress.isNotBlank()) { Text("Reconnect") }
                    }
                    HorizontalDivider(color = Muted.copy(alpha = 0.25f), modifier = Modifier.padding(vertical = 4.dp))
                    AdvertControls(snapshot, vm)
                }
            }
        }
        item(key = "mesh-candidates") {
            Text(if (scanning) "SCANNING FOR MESHCORE COMPANIONS…" else "${devices.size} COMPANION CANDIDATES", color = Muted, fontSize = 10.sp, letterSpacing = 1.sp)
        }
        items(devices, key = { "device:${it.address}" }) { radio -> RadioRow(radio) { vm.connect(radio.address, radio.name) } }
        if (snapshot.conversations.isNotEmpty()) {
            item(key = "mesh-conversations-heading") { SectionLabel("CONVERSATIONS · ${snapshot.conversations.size}") }
            items(snapshot.conversations, key = { "conversation:${it.id}" }) { conversation ->
                Surface(
                    color = Panel, shape = RoundedCornerShape(9.dp), modifier = Modifier.fillMaxWidth().clickable {
                        vm.markRead(conversation.id)
                        selectedConversationId = conversation.id
                    }
                ) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (conversation.isChannel) Icons.Default.Tag else Icons.Default.Person, null, tint = Teal)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(conversation.title, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                            Text("${if (conversation.isChannel) "Channel" else "Direct message"} · ${conversation.messageCount} messages", color = Muted, fontSize = 10.sp)
                        }
                        if (conversation.unread > 0) {
                            Surface(color = Teal, shape = RoundedCornerShape(12.dp)) {
                                Text(conversation.unread.toString(), color = Ink, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                            }
                        }
                        Icon(Icons.Default.ChevronRight, null, tint = Muted)
                    }
                }
            }
        }
        if (snapshot.contacts.isNotEmpty()) {
            item(key = "mesh-contacts-heading") { SectionLabel("CONTACTS · ${snapshot.contacts.size}") }
            items(snapshot.contacts, key = { "contact:${it.key}" }) { contact ->
                val canChat = contact.type == 1 && snapshot.stateName == "Connected"
                Surface(
                    color = Panel, shape = RoundedCornerShape(9.dp), modifier = Modifier.fillMaxWidth()
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // Preserve the existing one-tap chat action for companion nodes.
                        // Other roles open their contact details rather than a conversation.
                        Row(
                            Modifier.weight(1f).clickable {
                                if (canChat) {
                                    val id = vm.openDirectMessage(contact.key)
                                    if (id.isNotBlank()) selectedConversationId = id
                                } else {
                                    selectedContactKey = contact.key
                                }
                            }.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(contactRoleIcon(contact.type), null, tint = Teal)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(contact.name.ifBlank { contact.key.take(12) }, color = Color.White,
                                    fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                Text("${contactRoleLabel(contact.type)} · ${contact.key.take(12)}${if (contact.favorite) " · favourite" else ""}",
                                    color = Muted, fontSize = 10.sp)
                            }
                            if (canChat) Icon(Icons.Default.Chat, "Open direct message", tint = Teal)
                        }
                        // A separate, visible affordance for all contact roles, including
                        // companion nodes that normally open the conversation when tapped.
                        TextButton(onClick = { selectedContactKey = contact.key }) {
                            Text("Manage", color = Teal, fontSize = 11.sp)
                        }
                    }
                }
            }
        }
        if (snapshot.channels.isNotEmpty()) {
            item(key = "mesh-channels-heading") { SectionLabel("CHANNELS") }
            items(snapshot.channels, key = { "channel:${it.index}" }) { channel -> InfoRow(channel.name, "Radio slot ${channel.index}", null) }
        }
        item(key = "mesh-pairing-help") {
            Text("Pairing is handled by Android's system Bluetooth UI. If prompted, enter the radio's BLE PIN (MeshCore default: 123456 unless changed).", color = Muted, fontSize = 10.sp)
        }
    }
    connectionAction?.let { action ->
        AlertDialog(
            onDismissRequest = { connectionAction = null },
            title = { Text("$action radio?") },
            text = { Text(if (action == "Reconnect") "This replaces the current Bluetooth link and starts a new live session."
                else "This ends the current Bluetooth listening session.") },
            confirmButton = { TextButton(onClick = {
                connectionAction = null
                if (action == "Reconnect") vm.reconnect() else vm.disconnect()
            }) { Text(action) } },
            dismissButton = { TextButton(onClick = { connectionAction = null }) { Text("Cancel") } }
        )
    }
}

/** One manual advert, with the mode selected explicitly on each request. */
@Composable
private fun AdvertControls(snapshot: RadioSnapshot, vm: RadioViewModel) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    var requestError by remember { mutableStateOf("") }
    val enabled = snapshot.stateName == "Connected" && snapshot.advertState != AdvertSendState.PENDING
    val mode = if (snapshot.advertFlood) "Flood" else "Direct"
    val status = when (snapshot.advertState) {
        AdvertSendState.IDLE -> null
        AdvertSendState.PENDING -> "$mode advert queued · waiting for radio"
        AdvertSendState.ACCEPTED -> "$mode advert accepted by radio (no delivery receipt)"
        AdvertSendState.REJECTED -> "$mode advert rejected by radio" +
            (if (snapshot.advertErrorCode >= 0) " (error ${snapshot.advertErrorCode})" else "")
        AdvertSendState.TIMEOUT -> "$mode advert timed out · transmission unknown"
        AdvertSendState.DISCONNECTED -> "$mode advert interrupted by disconnect · transmission unknown"
        AdvertSendState.UNEXPECTED -> "$mode advert received an unexpected response · transmission unknown"
    }
    Button(
        enabled = enabled,
        onClick = { requestError = ""; choosing = true },
        modifier = Modifier.fillMaxWidth()
    ) {
        Icon(Icons.Default.Router, contentDescription = null)
        Spacer(Modifier.width(6.dp))
        Text("Send advert")
    }
    status?.let {
        Text(it, fontSize = 11.sp, color = when (snapshot.advertState) {
            AdvertSendState.ACCEPTED -> Teal
            AdvertSendState.PENDING -> Muted
            else -> Amber
        })
    }
    if (!enabled && snapshot.stateName != "Connected") {
        Text("Connect a radio to send an advert.", color = Muted, fontSize = 10.sp)
    }
    if (choosing) {
        fun send(flood: Boolean) {
            if (vm.sendAdvert(flood)) choosing = false
            else requestError = "Radio is not ready or another advert is pending."
        }
        AlertDialog(
            onDismissRequest = { choosing = false },
            title = { Text("Send advert") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Announce the connected radio using its configured identity and location-sharing settings.")
                    Text("Other radios can receive the advert. Check the radio's location-sharing settings before broadcasting.", color = Muted, fontSize = 12.sp)
                    if (snapshot.selfName.isNotBlank()) {
                        Text("Radio: ${snapshot.selfName}", color = Teal, fontSize = 12.sp)
                    }
                    OutlinedButton(onClick = { send(false) }, enabled = enabled,
                        modifier = Modifier.fillMaxWidth()) { Text("Direct advert") }
                    Text("For radios in direct RF range.", color = Muted, fontSize = 11.sp)
                    Button(onClick = { send(true) }, enabled = enabled,
                        modifier = Modifier.fillMaxWidth()) { Text("Flood advert") }
                    Text("May be forwarded through repeaters and reach radios farther away.", color = Muted, fontSize = 11.sp)
                    if (requestError.isNotBlank()) Text(requestError, color = Amber, fontSize = 11.sp)
                }
            },
            confirmButton = { TextButton(onClick = { choosing = false }) { Text("Cancel") } }
        )
    }
}

private fun contactRoleLabel(type: Int): String = when (type) {
    1 -> "Node"
    2 -> "Repeater"
    3 -> "Room server"
    4 -> "Sensor"
    else -> "Contact (type $type)"
}

private fun contactRoleIcon(type: Int): androidx.compose.ui.graphics.vector.ImageVector = when (type) {
    1 -> Icons.Default.Person
    2 -> Icons.Default.Router
    3 -> Icons.Default.Forum
    4 -> Icons.Default.MonitorHeart
    else -> Icons.Default.Person
}

@Composable
private fun ContactDetailsScreen(
    contact: RadioContact,
    connected: Boolean,
    vm: RadioViewModel,
    onBack: () -> Unit,
    onChat: () -> Unit
) {
    val role = contactRoleLabel(contact.type)
    var confirmRemove by remember(contact.key) { mutableStateOf(false) }
    var traceMessage by remember(contact.key) { mutableStateOf("") }
    val lastAdvert = remember(contact.lastAdvert) {
        if (contact.lastAdvert > 0) DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(contact.lastAdvert))
        else "Not reported"
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Back", tint = Teal) }
            Column(Modifier.weight(1f)) {
                Text(contact.name.ifBlank { role }, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Text(role.uppercase(), color = Teal, fontSize = 9.sp, letterSpacing = 1.sp)
            }
            Icon(contactRoleIcon(contact.type), null, tint = Teal, modifier = Modifier.size(26.dp))
        }
        DiagnosticCard("${role.uppercase()} DETAILS", listOf(
            "Public key" to contact.key,
            "Known route" to if (contact.pathLen < 0) "No saved route" else "${contact.pathLen} hop(s)",
            "Last advertisement" to lastAdvert,
            "Location" to if (contact.hasLocation) "${contact.latitude}, ${contact.longitude}" else "Not reported"
        ))
        Text("CONTACT MANAGEMENT", color = Teal, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
        if (contact.type == 1) {
            Button(enabled = connected, onClick = onChat, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Chat, null); Spacer(Modifier.width(7.dp)); Text("Open direct message")
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = connected, onClick = { vm.setFavorite(contact.key, !contact.favorite) }, modifier = Modifier.weight(1f)) {
                Icon(if (contact.favorite) Icons.Default.Star else Icons.Default.StarBorder, null)
                Spacer(Modifier.width(5.dp))
                Text(if (contact.favorite) "Unfavorite" else "Favorite")
            }
            OutlinedButton(enabled = connected, onClick = { vm.shareContact(contact.key) }, modifier = Modifier.weight(1f)) {
                Icon(Icons.Default.Share, null); Spacer(Modifier.width(5.dp)); Text("Share")
            }
        }
        // Keep the existing repeater diagnostics scoped to repeaters.
        if (contact.type == 2) {
            OutlinedButton(enabled = connected, onClick = { vm.resetPath(contact.key) }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Route, null); Spacer(Modifier.width(7.dp)); Text("Forget saved route")
            }
            Button(enabled = connected, onClick = {
                traceMessage = if (vm.traceRoute(contact.key)) "Route trace requested. Check STATUS for protocol activity." else "Could not start route trace."
            }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Timeline, null); Spacer(Modifier.width(7.dp)); Text("Trace route")
            }
            if (traceMessage.isNotBlank()) Text(traceMessage, color = Muted, fontSize = 11.sp)
        }
        OutlinedButton(enabled = connected, onClick = { confirmRemove = true }, modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = Amber)) {
            Icon(Icons.Default.DeleteOutline, null); Spacer(Modifier.width(7.dp)); Text("Remove from contacts")
        }
        Text(
            if (!connected) "Connect the radio to manage this contact."
            else if (contact.type == 2) "These actions update the connected radio's contact list. Route tracing may not receive a reply if the repeater is offline or out of range."
            else "These actions update the connected radio's contact list.",
            color = Muted, fontSize = 10.sp
        )
    }
    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Remove contact?") },
            text = {
                Text("Remove ${contact.name.ifBlank { contact.key.take(12) }} ($role) from this radio's contacts and forget its saved map location and signal history? A new valid advert can rediscover it.")
            },
            confirmButton = {
                TextButton(enabled = connected, onClick = {
                    confirmRemove = false
                    vm.removeContact(contact.key)
                    onBack()
                }) { Text("Remove", color = Amber) }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun ConversationScreen(
    conversation: RadioConversation,
    connected: Boolean,
    onBack: () -> Unit,
    onSend: (String) -> Boolean
) {
    var draft by rememberSaveable(conversation.id) { mutableStateOf("") }
    var sendError by remember(conversation.id) { mutableStateOf(false) }
    val listState = rememberLazyListState()
    LaunchedEffect(conversation.id, conversation.messages.size) {
        if (conversation.messages.isNotEmpty()) listState.animateScrollToItem(conversation.messages.lastIndex)
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Back", tint = Teal) }
            Column(Modifier.weight(1f)) {
                Text(conversation.title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text(if (conversation.isChannel) "CHANNEL · SLOT ${conversation.id.removePrefix("c:")}" else "DIRECT MESSAGE", color = Muted, fontSize = 9.sp, letterSpacing = 1.sp)
            }
            Text("${conversation.messages.size}", color = Muted, fontSize = 10.sp)
        }
        HorizontalDivider(color = Panel)
        if (conversation.messages.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text("No messages in this conversation yet.", color = Muted, fontSize = 13.sp)
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                state = listState,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 6.dp)
            ) {
                items(conversation.messages) { message -> MessageBubble(message, conversation.isChannel) }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = draft,
                onValueChange = { if (it.length <= 300) { draft = it; sendError = false } },
                modifier = Modifier.weight(1f),
                enabled = connected,
                placeholder = { Text(if (connected) "Message (150 UTF-8 bytes max)" else "Connect to the radio to send") },
                maxLines = 3,
                shape = RoundedCornerShape(14.dp)
            )
            IconButton(
                enabled = connected && draft.isNotBlank(),
                onClick = {
                    if (onSend(draft.trim())) {
                        draft = ""
                        sendError = false
                    } else sendError = true
                }
            ) {
                Icon(Icons.Default.Send, "Send message", tint = if (connected && draft.isNotBlank()) Teal else Muted)
            }
        }
        if (sendError) {
            Text("Could not queue message. Check the radio connection and contact, then try Reconnect in MESH.", color = Amber, fontSize = 11.sp)
        }
        // Avoid crowding the message list in landscape or when the keyboard is open.
        Text(if (conversation.isChannel) "Channel: no individual delivery receipt."
            else "Delivery confirmed only by a radio receipt.", color = Muted, fontSize = 9.sp)
    }
}

@Composable
private fun MessageBubble(message: RadioMessage, isChannel: Boolean) {
    val time = remember(message.timestamp) {
        if (message.timestamp > 0) DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(message.timestamp)) else ""
    }
    val status = when (message.status) {
        1 -> "Sending"
        2 -> "Sent"
        3 -> "Delivered"
        4 -> "Failed"
        5 -> "No delivery receipt"
        else -> if (message.mine) "Sent" else ""
    }
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = if (message.mine) Arrangement.End else Arrangement.Start
    ) {
        Surface(
            color = if (message.mine) Color(0xFF16483F) else Panel,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.widthIn(max = 320.dp)
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (!message.mine) Text(message.who, color = Teal, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                Text(message.text, color = Color.White, fontSize = 14.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(time, color = Muted, fontSize = 9.sp)
                    if (message.mine && isChannel && message.heardByCount > 0) {
                        Text("Relayed by ${message.heardByCount} repeater(s)", color = Teal, fontSize = 9.sp)
                    } else if (status.isNotBlank()) {
                        Text(status, color = if (message.status == 4 || message.status == 5) Amber else Teal, fontSize = 9.sp)
                    }
                    if (message.hops >= 0 && !message.mine) Text("${message.hops} hops", color = Muted, fontSize = 9.sp)
                }
            }
        }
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
