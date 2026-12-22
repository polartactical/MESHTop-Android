package org.meshtop.android.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.util.Locale

private data class ConfigEditor(
    val operation: RadioConfigOperation,
    val expected: RadioSnapshot,
    val first: Int = 0,
    val initialText: String = "",
    val initialSecond: String = "",
    val clearPosition: Boolean = false,
    val channelName: String = ""
)

private fun coordinateText(value: Double) = String.format(Locale.ROOT, "%.6f", value)
private fun modeText(value: Int, zero: String, one: String) = when (value) {
    0 -> zero
    1 -> one
    else -> "Unknown ($value)"
}
private fun channelKind(kind: Int) = when (kind) {
    0 -> "Public"
    1 -> "Hashtag"
    2 -> "Private"
    else -> "Unknown"
}

@Composable
internal fun RadioConfigurationScreen(snapshot: RadioSnapshot, vm: RadioViewModel, onBack: () -> Unit) {
    val cfg = snapshot.radioConfig
    val connected = snapshot.stateName == "Connected" && cfg.valid && snapshot.selfKey.length == 64
    val editable = connected && !cfg.locked && cfg.state != RadioConfigState.PENDING
    val ready = editable && cfg.available
    var editor by remember(snapshot.radioSession, snapshot.selfKey) { mutableStateOf<ConfigEditor?>(null) }
    var error by remember(snapshot.radioSession, snapshot.selfKey) { mutableStateOf("") }

    fun edit(operation: RadioConfigOperation, first: Int = 0, value: String = "", second: String = "",
             clearPosition: Boolean = false, channelName: String = "") {
        error = ""
        editor = ConfigEditor(operation, snapshot, first, value, second, clearPosition, channelName)
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, contentDescription = "Back to MESH") }
            Text("Radio settings", style = MaterialTheme.typography.titleLarge)
        }
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                Text("Connected companion", style = MaterialTheme.typography.titleMedium)
                Text(if (connected) snapshot.selfName.ifBlank { snapshot.deviceName } else "No verified connected radio")
                Text("Changes are written to this radio, not Android app preferences.",
                    style = MaterialTheme.typography.bodySmall)
                if (!connected) Text("Connect or reconnect from MESH to read the current settings.")
                if (cfg.locked) Text("Settings are locked until you reconnect. A previous command may have taken effect.",
                    color = MaterialTheme.colorScheme.error)
                if (connected && !cfg.available && !cfg.locked && cfg.state != RadioConfigState.PENDING)
                    Text("Radio busy; wait for the current command.", style = MaterialTheme.typography.bodySmall)
                val status = when (cfg.state) {
                    RadioConfigState.IDLE -> ""
                    RadioConfigState.PENDING -> "Waiting for the radio…"
                    RadioConfigState.ACCEPTED -> "Radio accepted the command. Reconnect to verify persisted values."
                    RadioConfigState.VERIFIED -> "Radio returned the matching channel configuration."
                    RadioConfigState.REJECTED -> "Radio rejected the command" +
                        if (cfg.errorCode >= 0) " (error ${cfg.errorCode})." else "."
                    RadioConfigState.TIMEOUT -> "No reply. Result is uncertain; reconnect."
                    RadioConfigState.DISCONNECTED -> "Connection lost before confirmation. Reconnect to check."
                    RadioConfigState.UNEXPECTED -> "Unexpected reply. Result is uncertain; reconnect."
                    RadioConfigState.MISMATCH -> "Channel read-back did not match. Reconnect before making more changes."
                }
                if (status.isNotBlank()) Text("${cfg.operation?.label ?: "Settings"}: $status",
                    color = if (cfg.state in listOf(RadioConfigState.ACCEPTED, RadioConfigState.VERIFIED, RadioConfigState.PENDING))
                        MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
            }
            if (connected) {
                item {
                    HorizontalDivider()
                    Text("Identity", style = MaterialTheme.typography.titleMedium)
                    Text("Bluetooth: ${snapshot.deviceName.ifBlank { "—" }}")
                    Text("Model: ${cfg.model.ifBlank { "Not reported" }}")
                    Text("Firmware: ${snapshot.firmware.ifBlank { "Not reported" }} (protocol ${cfg.firmwareCode})")
                    Text("Advertised name: ${snapshot.selfName.ifBlank { "—" }}")
                    OutlinedButton(onClick = { edit(RadioConfigOperation.NAME, value = snapshot.selfName) }, enabled = ready) {
                        Text("Change advertised name")
                    }
                    Text(if (snapshot.batteryMv > 0) "Battery: ${snapshot.batteryMv} mV" else "Battery: Not reported")
                }
                item {
                    HorizontalDivider()
                    Text("Radio position", style = MaterialTheme.typography.titleMedium)
                    Text(if (snapshot.hasSelfLocation) "Stored: ${coordinateText(snapshot.selfLatitude)}, ${coordinateText(snapshot.selfLongitude)}"
                        else "No position stored")
                    Text("Advert sharing: ${modeText(cfg.locationPolicy, "Off", "Stored position")}")
                    Text("These are radio-configured coordinates, not phone GPS. A later advert may disclose them to other radios.",
                        style = MaterialTheme.typography.bodySmall)
                    if (cfg.locationPolicy == 0) {
                        OutlinedButton(
                            onClick = { edit(RadioConfigOperation.POSITION,
                                value = if (snapshot.hasSelfLocation) coordinateText(snapshot.selfLatitude) else "",
                                second = if (snapshot.hasSelfLocation) coordinateText(snapshot.selfLongitude) else "") },
                            enabled = ready
                        ) { Text("Edit stored coordinates") }
                        if (snapshot.hasSelfLocation) TextButton(
                            onClick = { edit(RadioConfigOperation.POSITION, clearPosition = true) },
                            enabled = ready
                        ) { Text("Clear stored coordinates") }
                    } else Text("Disable sharing before editing coordinates.", style = MaterialTheme.typography.bodySmall)
                    if (cfg.locationPolicy in 0..1) OutlinedButton(
                        onClick = { edit(RadioConfigOperation.LOCATION_POLICY, first = if (cfg.locationPolicy == 0) 1 else 0) },
                        enabled = ready && (cfg.locationPolicy == 1 || snapshot.hasSelfLocation)
                    ) { Text(if (cfg.locationPolicy == 0) "Enable advert sharing" else "Disable advert sharing") }
                    else Text("This firmware's sharing mode is not editable here.")
                }
                item {
                    HorizontalDivider()
                    Text("Radio behavior", style = MaterialTheme.typography.titleMedium)
                    Text("Auto-add contacts: ${modeText(cfg.manualAdd, "On", "Off")}")
                    if (cfg.manualAdd in 0..1) OutlinedButton(
                        onClick = { edit(RadioConfigOperation.AUTO_ADD, first = 1 - cfg.manualAdd) }, enabled = ready
                    ) { Text(if (cfg.manualAdd == 0) "Disable auto-add" else "Enable auto-add") }
                    Text("Path hash size: ${if (cfg.pathHashMode in 0..2) "${cfg.pathHashMode + 1} byte(s)" else "Not reported / unsupported"}")
                    if (cfg.pathHashMode in 0..2) OutlinedButton(
                        onClick = { edit(RadioConfigOperation.PATH_HASH, first = cfg.pathHashMode + 1) }, enabled = ready
                    ) { Text("Change path hash size") }
                    OutlinedButton(onClick = { edit(RadioConfigOperation.CLOCK) }, enabled = ready) { Text("Sync radio clock") }
                }
                item {
                    HorizontalDivider()
                    Text("RF configuration (read-only)", style = MaterialTheme.typography.titleMedium)
                    Text("Frequency: ${cfg.frequencyMHz} MHz")
                    Text("Bandwidth: ${cfg.bandwidthKHz} kHz")
                    Text("Spreading factor: SF${cfg.spreadingFactor} · coding rate: ${cfg.codingRate}")
                    Text("Transmit power: ${cfg.txPower} dBm · reported maximum: ${cfg.maxTxPower} dBm")
                }
                item {
                    HorizontalDivider()
                    Text("Channels · ${snapshot.channels.size}/${cfg.maxChannels}", style = MaterialTheme.typography.titleMedium)
                    if (!cfg.channelsReady) Text("Channel list is incomplete. Reconnect before making changes.")
                    val free = snapshot.channels.size < cfg.maxChannels
                    if (snapshot.channels.none { it.kind == 0 || it.name.equals("Public", ignoreCase = true) })
                        OutlinedButton(onClick = { edit(RadioConfigOperation.JOIN_PUBLIC) },
                            enabled = ready && cfg.channelsReady && free) { Text("Join Public") }
                    OutlinedButton(onClick = { edit(RadioConfigOperation.JOIN_HASHTAG) },
                        enabled = ready && cfg.channelsReady && free) { Text("Join hashtag") }
                    if (!free) Text("All reported channel slots are occupied.")
                    Text("Public and hashtag channels are not private. Keys are not displayed.", style = MaterialTheme.typography.bodySmall)
                }
                items(snapshot.channels, key = { it.index }) { channel ->
                    Column(Modifier.fillMaxWidth()) {
                        Text(channel.name, style = MaterialTheme.typography.titleSmall)
                        Text("Slot ${channel.index} · ${channelKind(channel.kind)}", style = MaterialTheme.typography.bodySmall)
                        if (channel.kind == 2) TextButton(
                            onClick = { edit(RadioConfigOperation.RENAME_CHANNEL, channel.index, channel.name, channelName = channel.name) },
                            enabled = ready && cfg.channelsReady
                        ) { Text("Rename") }
                        TextButton(onClick = { edit(RadioConfigOperation.REMOVE_CHANNEL, channel.index, channelName = channel.name) },
                            enabled = ready && cfg.channelsReady) { Text("Remove from radio") }
                    }
                }
            }
        }
    }

    val opened = editor
    if (opened != null) {
        ConfigConfirmation(opened, snapshot, onDismiss = { editor = null }) { request ->
            if (vm.configureRadio(request, opened.expected)) {
                error = ""
                editor = null
            } else {
                error = "No command queued. The radio may be busy, the settings changed, or the requested value conflicts. Verify and try again."
                editor = null
            }
        }
    }
}

@Composable
private fun ConfigConfirmation(editor: ConfigEditor, live: RadioSnapshot,
                               onDismiss: () -> Unit, onApply: (RadioConfigRequest) -> Unit) {
    var value by remember(editor) { mutableStateOf(editor.initialText) }
    var secondValue by remember(editor) { mutableStateOf(editor.initialSecond) }
    var selection by remember(editor) { mutableIntStateOf(editor.first) }
    val operation = editor.operation
    val lat = radioCoordinate(value, 90)
    val lon = radioCoordinate(secondValue, 180)
    val request = when (operation) {
        RadioConfigOperation.NAME, RadioConfigOperation.RENAME_CHANNEL ->
            RadioConfigRequest(operation, text = value.trim(), first = editor.first)
        RadioConfigOperation.POSITION -> if (editor.clearPosition) RadioConfigRequest(operation)
            else if (lat != null && lon != null && (lat != 0 || lon != 0))
                RadioConfigRequest(operation, first = lat, second = lon) else null
        RadioConfigOperation.JOIN_HASHTAG -> normalizedHashtag(value)?.let { RadioConfigRequest(operation, text = it) }
        else -> RadioConfigRequest(operation, first = selection)
    }
    val sameTarget = sameRadioConfigTarget(editor.expected, live) && live.stateName == "Connected"
    val removingPrivate = operation == RadioConfigOperation.REMOVE_CHANNEL &&
        editor.expected.channels.any { it.index == editor.first && it.kind == 2 }
    var backupConfirmed by remember(editor) { mutableStateOf(false) }
    val canApply = sameTarget && request?.validFor(live) == true && (!removingPrivate || backupConfirmed)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (editor.clearPosition) "Clear stored coordinates?" else operation.label) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Radio: ${editor.expected.selfName.ifBlank { editor.expected.deviceName }}",
                    style = MaterialTheme.typography.labelMedium)
                when (operation) {
                    RadioConfigOperation.NAME, RadioConfigOperation.RENAME_CHANNEL -> {
                        OutlinedTextField(value, { value = it }, label = { Text("Name") }, singleLine = true,
                            supportingText = { Text("${value.trim().toByteArray(Charsets.UTF_8).size}/31 UTF-8 bytes") },
                            isError = !validRadioConfigName(value.trim()) ||
                                (operation == RadioConfigOperation.RENAME_CHANNEL && value.trim().startsWith("#")))
                        Text(if (operation == RadioConfigOperation.NAME)
                            "Changes the radio's advertised name. No advert is sent automatically."
                            else "Renames ${editor.channelName} in slot ${editor.first} without changing its key. Existing local history stays separate.")
                    }
                    RadioConfigOperation.POSITION -> if (editor.clearPosition) {
                        Text("Write the radio's empty-position value (0, 0). Sharing remains off.")
                    } else {
                        OutlinedTextField(value, { value = it }, label = { Text("Latitude (decimal degrees)") }, singleLine = true)
                        OutlinedTextField(secondValue, { secondValue = it }, label = { Text("Longitude (decimal degrees)") }, singleLine = true)
                        Text("Enter coordinates you are authorized to share. Sharing remains off. Use Clear for 0, 0.")
                    }
                    RadioConfigOperation.LOCATION_POLICY -> Text(if (selection == 0)
                        "Future adverts will omit the stored position. Previously shared positions may remain on other radios."
                        else "Future adverts may disclose the stored position to other radios. Enable only if you want to share it. This does not send an advert.")
                    RadioConfigOperation.CLOCK -> Text("Set the connected radio's clock to this phone's current time.")
                    RadioConfigOperation.AUTO_ADD -> Text(if (selection == 0)
                        "Allow the companion to add newly heard contacts automatically."
                        else "Stop automatically adding newly heard contacts. Existing contacts remain.")
                    RadioConfigOperation.PATH_HASH -> {
                        Text("Changes the path hash size the radio uses for outgoing paths. Choose the network-compatible size.")
                        for (bytes in 1..3) Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = selection == bytes, onClick = { selection = bytes })
                            Text("$bytes byte(s)")
                        }
                    }
                    RadioConfigOperation.JOIN_PUBLIC -> Text("Add the standard Public channel to a free slot. Traffic is readable by other users of the standard Public channel key.")
                    RadioConfigOperation.JOIN_HASHTAG -> {
                        OutlinedTextField(value, { value = it }, label = { Text("#channel") }, singleLine = true,
                            isError = value.isNotBlank() && normalizedHashtag(value) == null)
                        Text("Use 1–30 letters, numbers, hyphens or underscores. The normalized hashtag determines its publicly derivable key.")
                        normalizedHashtag(value)?.let { Text("Channel: $it") }
                    }
                    RadioConfigOperation.REMOVE_CHANNEL -> {
                        Text("Remove ${editor.channelName} from slot ${editor.first} on this radio? This removes its configuration and key. Local archived chat is retained; private channels cannot be rejoined here.")
                        if (removingPrivate) Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = backupConfirmed, onCheckedChange = { backupConfirmed = it })
                            Text("I have a separate backup of this private channel or no longer need it.")
                        }
                    }
                }
                if (!sameTarget) Text("Radio or settings changed. Cancel and open this editor again.", color = MaterialTheme.colorScheme.error)
                else if (!live.radioConfig.available) Text("Waiting for the radio to become ready.")
                else if (request == null || !request.validFor(live)) Text("Enter valid, non-conflicting settings.", color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { TextButton(onClick = { request?.let(onApply) }, enabled = canApply) { Text("Apply") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
