package org.meshtop.android.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date
import java.util.Locale

private data class PendingConfirmation(
    val request: RadioConfigRequest,
    val expected: RadioSnapshot,
    val title: String,
    val description: String,
    val requiresBackup: Boolean = false
)

private data class SaveTarget(val operation: RadioConfigOperation, val slot: Int? = null)

private fun RadioConfigRequest.target() = SaveTarget(operation,
    if (operation == RadioConfigOperation.REMOVE_CHANNEL || operation == RadioConfigOperation.RENAME_CHANNEL) first else null)

private fun coordinateText(value: Double) = String.format(Locale.ROOT, "%.6f", value)
private fun channelKind(kind: Int) = when (kind) {
    0 -> "Public"
    1 -> "Hashtag"
    2 -> "Private"
    else -> "Unknown"
}

private fun RadioConfigSnapshot.resultText(): String = when (state) {
    RadioConfigState.IDLE -> ""
    RadioConfigState.PENDING -> if (operation == RadioConfigOperation.CLOCK) "Checking radio clock…" else "Saving to radio…"
    RadioConfigState.ACCEPTED -> "Radio accepted the setting. Reconnect to verify persistence."
    RadioConfigState.VERIFIED -> if (operation == RadioConfigOperation.CLOCK) "Clock synchronized and read back." else "Saved and verified on radio."
    RadioConfigState.REJECTED -> if (operation == RadioConfigOperation.CLOCK && errorCode == 6)
        "Clock write rejected (error 6). Check the sampled clock difference."
    else "Radio rejected the command" + if (errorCode >= 0) " (error $errorCode)." else "."
    RadioConfigState.CLOCK_CURRENT -> "Clocks agree within 2 seconds. No further clock adjustment needed."
    RadioConfigState.CLOCK_AHEAD -> "Radio clock is ahead of the phone. MeshCore does not allow setting it backwards."
    RadioConfigState.CLOCK_DIFFERENT -> "Read-back shows the clocks still differ. No further adjustment was attempted."
    RadioConfigState.TIMEOUT -> "No reply. Result uncertain; reconnect."
    RadioConfigState.DISCONNECTED -> "Connection lost before confirmation. Reconnect to check."
    RadioConfigState.UNEXPECTED -> "Unexpected reply. Result uncertain; reconnect."
    RadioConfigState.MISMATCH -> "Channel read-back did not match. Reconnect."
}

@Composable
internal fun RadioConfigurationScreen(snapshot: RadioSnapshot, vm: RadioViewModel, onBack: () -> Unit) {
    // Recreating the whole editor on a new verified link prevents a draft or
    // confirmation for one radio from being carried into a different connection.
    key(snapshot.radioSession, snapshot.selfKey) {
        RadioConfigurationForm(snapshot, vm, onBack)
    }
}

@Composable
private fun RadioConfigurationForm(snapshot: RadioSnapshot, vm: RadioViewModel, onBack: () -> Unit) {
    val cfg = snapshot.radioConfig
    val connected = snapshot.stateName == "Connected" && cfg.valid && snapshot.selfKey.length == 64
    val editable = connected && !cfg.locked && cfg.state != RadioConfigState.PENDING
    var confirmation by remember { mutableStateOf<PendingConfirmation?>(null) }
    // Never persist an authorization to edit RF across a new verified link or activity recreation.
    var rfUnlocked by remember { mutableStateOf(false) }
    var confirmRfEdit by remember { mutableStateOf(false) }
    var lastTarget by remember { mutableStateOf<SaveTarget?>(null) }
    var localErrorTarget by remember { mutableStateOf<SaveTarget?>(null) }

    fun submit(request: RadioConfigRequest, expected: RadioSnapshot = snapshot): Boolean {
        // Use the existing VM's synchronized identity/configuration recheck;
        // never write a setting merely because its input value changed.
        if (vm.configureRadio(request, expected)) {
            lastTarget = request.target()
            localErrorTarget = null
            return true
        } else {
            localErrorTarget = request.target()
            return false
        }
    }

    fun confirm(request: RadioConfigRequest, title: String, description: String, requiresBackup: Boolean = false) {
        confirmation = PendingConfirmation(request, snapshot, title, description, requiresBackup)
    }

    // The status belongs to the field/action that initiated it (including the
    // particular channel slot). Keep the last result visible at the top too.
    val feedback: @Composable (SaveTarget) -> Unit = { target ->
        if (localErrorTarget == target) {
            Text("Not saved. The radio may be busy, the configuration changed, or the value conflicts. Review and retry.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        } else if (lastTarget == target && cfg.operation == target.operation) {
            ResultText(cfg)
        }
    }

    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Let the editor header scroll away while typing in a
            // short landscape window; system Back remains available.
            item(key = "radio-settings-heading") {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, contentDescription = "Back to MESH") }
                    Text("Radio settings", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                }
            }
            item(key = "connection") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(if (connected) snapshot.selfName.ifBlank { snapshot.deviceName } else "No verified connected radio",
                        style = MaterialTheme.typography.titleMedium)
                    Text("Save writes the selected setting to this radio.", style = MaterialTheme.typography.bodySmall)
                    if (!connected) Text("Connect or reconnect from MESH to read current settings.")
                    if (cfg.locked) Text("Settings locked until reconnect. A previous command may have taken effect.",
                        color = MaterialTheme.colorScheme.error)
                    if (connected && !cfg.available && !cfg.locked && cfg.state != RadioConfigState.PENDING)
                        Text("Radio busy; wait for the current command.", style = MaterialTheme.typography.bodySmall)
                    if (cfg.state != RadioConfigState.IDLE) {
                        cfg.operation?.let { Text(it.label, style = MaterialTheme.typography.labelMedium) }
                        ResultText(cfg)
                    }
                    if (localErrorTarget != null) Text("Last save was not queued. Review the field and try again.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
            if (connected) {
                item(key = "identity") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        HorizontalDivider()
                        Text("Identity", style = MaterialTheme.typography.titleMedium)
                        // The key changes only when this reported value changes,
                        // not on every live snapshot or unrelated setting result.
                        key(snapshot.selfName) {
                            var name by rememberSaveable { mutableStateOf(snapshot.selfName) }
                            val request = RadioConfigRequest(RadioConfigOperation.NAME, text = name.trim())
                            NameField("Advertised name", name, { name = it }, editable)
                            Text("No advert is sent automatically.", style = MaterialTheme.typography.bodySmall)
                            SaveButton(
                                label = "Save name",
                                enabled = name.trim() != snapshot.selfName && request.validFor(snapshot),
                                onClick = { submit(request) }
                            )
                            feedback(request.target())
                        }
                        Text("Bluetooth: ${snapshot.deviceName.ifBlank { "—" }}")
                        Text("Model: ${cfg.model.ifBlank { "Not reported" }}")
                        Text("Firmware: ${snapshot.firmware.ifBlank { "Not reported" }} (protocol ${cfg.firmwareCode})")
                        Text(if (snapshot.batteryMv > 0) "Battery: ${snapshot.batteryMv} mV" else "Battery: Not reported")
                    }
                }
                item(key = "position") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        HorizontalDivider()
                        Text("Radio position", style = MaterialTheme.typography.titleMedium)
                        key(snapshot.hasSelfLocation, snapshot.selfLatitude, snapshot.selfLongitude, cfg.locationPolicy) {
                            val storedLat = if (snapshot.hasSelfLocation) coordinateText(snapshot.selfLatitude) else ""
                            val storedLon = if (snapshot.hasSelfLocation) coordinateText(snapshot.selfLongitude) else ""
                            var latitude by rememberSaveable { mutableStateOf(storedLat) }
                            var longitude by rememberSaveable { mutableStateOf(storedLon) }
                            val lat = radioCoordinate(latitude, 90)
                            val lon = radioCoordinate(longitude, 180)
                            val canEditPosition = editable && cfg.locationPolicy == 0
                            val emptyPosition = lat == 0 && lon == 0
                            val request = if (lat != null && lon != null && !emptyPosition)
                                RadioConfigRequest(RadioConfigOperation.POSITION, first = lat, second = lon) else null
                            val positionChanged = request != null && (!snapshot.hasSelfLocation ||
                                lat != radioCoordinate(storedLat, 90) || lon != radioCoordinate(storedLon, 180))
                            Text("Stored coordinates, not phone GPS.", style = MaterialTheme.typography.bodySmall)
                            OutlinedTextField(latitude, { latitude = it }, modifier = Modifier.fillMaxWidth(),
                                label = { Text("Latitude (decimal degrees)") }, singleLine = true, enabled = canEditPosition,
                                isError = latitude.isNotBlank() && lat == null)
                            OutlinedTextField(longitude, { longitude = it }, modifier = Modifier.fillMaxWidth(),
                                label = { Text("Longitude (decimal degrees)") }, singleLine = true, enabled = canEditPosition,
                                isError = longitude.isNotBlank() && lon == null)
                            if (cfg.locationPolicy != 0)
                                Text("Save location sharing as Off before editing coordinates.", style = MaterialTheme.typography.bodySmall)
                            else if (emptyPosition)
                                Text("0, 0 is the empty-position value. Use Clear stored coordinates.", style = MaterialTheme.typography.bodySmall)
                            SaveButton(label = "Save coordinates", enabled = positionChanged && request?.validFor(snapshot) == true,
                                onClick = { request?.let { submit(it) } })
                            feedback(SaveTarget(RadioConfigOperation.POSITION))
                            if (snapshot.hasSelfLocation) {
                                val clear = RadioConfigRequest(RadioConfigOperation.POSITION)
                                TextButton(onClick = { confirm(clear, "Clear stored coordinates?",
                                    "Write the radio's empty-position value (0, 0). Advert sharing remains off.") },
                                    enabled = clear.validFor(snapshot)) { Text("Clear stored coordinates") }
                            }
                        }
                        HorizontalDivider()
                        key(cfg.locationPolicy) {
                            if (cfg.locationPolicy in 0..1) {
                                var policy by rememberSaveable { mutableStateOf(cfg.locationPolicy) }
                                val request = RadioConfigRequest(RadioConfigOperation.LOCATION_POLICY, first = policy)
                                ChoiceField("Advert location sharing", policy,
                                    listOf(0 to "Off", 1 to "Stored position"), editable) { policy = it }
                                if (policy == 1 && !snapshot.hasSelfLocation)
                                    Text("Save a valid position first.", style = MaterialTheme.typography.bodySmall)
                                else if (policy == 0 && cfg.locationPolicy == 1)
                                    Text("Previously shared positions may remain on other radios.", style = MaterialTheme.typography.bodySmall)
                                SaveButton(label = "Save sharing policy", enabled = policy != cfg.locationPolicy && request.validFor(snapshot),
                                    onClick = {
                                        if (policy == 1) confirm(request, "Enable location sharing?",
                                            "Future adverts may disclose the stored coordinates to other radios. This does not send an advert.")
                                        else submit(request)
                                    })
                                feedback(request.target())
                            } else Text("Advert location sharing: unsupported mode (${cfg.locationPolicy})")
                        }
                    }
                }
                item(key = "behavior") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        HorizontalDivider()
                        Text("Radio behavior", style = MaterialTheme.typography.titleMedium)
                        key(cfg.manualAdd) {
                            if (cfg.manualAdd in 0..1) {
                                var autoAdd by rememberSaveable { mutableStateOf(cfg.manualAdd) }
                                val request = RadioConfigRequest(RadioConfigOperation.AUTO_ADD, first = autoAdd)
                                ChoiceField("Auto-add contacts", autoAdd, listOf(0 to "On", 1 to "Off"), editable) { autoAdd = it }
                                SaveButton(label = "Save auto-add", enabled = autoAdd != cfg.manualAdd && request.validFor(snapshot),
                                    onClick = { submit(request) })
                                feedback(request.target())
                            } else Text("Auto-add contacts: unsupported mode (${cfg.manualAdd})")
                        }
                        key(cfg.pathHashMode) {
                            if (cfg.pathHashMode in 0..2) {
                                var pathSize by rememberSaveable { mutableStateOf(cfg.pathHashMode + 1) }
                                val request = RadioConfigRequest(RadioConfigOperation.PATH_HASH, first = pathSize)
                                ChoiceField("Path hash size", pathSize,
                                    listOf(1 to "1 byte", 2 to "2 bytes", 3 to "3 bytes"), editable) { pathSize = it }
                                Text("Use a network-compatible size for outgoing paths.", style = MaterialTheme.typography.bodySmall)
                                SaveButton(label = "Save path hash size", enabled = pathSize != cfg.pathHashMode + 1 && request.validFor(snapshot),
                                    onClick = { submit(request) })
                                feedback(request.target())
                            } else Text("Path hash size: not reported / unsupported")
                        }
                        key(cfg.multiAcks) {
                            if (cfg.firmwareCode >= 7 && cfg.multiAcks in 0..1) {
                                var extraAck by rememberSaveable { mutableStateOf(cfg.multiAcks) }
                                val request = RadioConfigRequest(RadioConfigOperation.MULTI_ACKS, first = extraAck)
                                ChoiceField("Extra acknowledgments", extraAck, listOf(0 to "Off", 1 to "On"), editable) { extraAck = it }
                                Text("An extra acknowledgment adds radio traffic.", style = MaterialTheme.typography.bodySmall)
                                SaveButton(label = "Save acknowledgments", enabled = extraAck != cfg.multiAcks && request.validFor(snapshot),
                                    onClick = { submit(request) })
                                feedback(request.target())
                            }
                        }
                        val clock = RadioConfigRequest(RadioConfigOperation.CLOCK)
                        Text("Radio clock", style = MaterialTheme.typography.titleSmall)
                        val offset = cfg.clockOffsetSeconds
                        if (offset != null) {
                            val radioAtCheck = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM)
                                .format(Date(cfg.clockRadioSeconds * 1000L))
                            Text("Radio time at last check: $radioAtCheck", style = MaterialTheme.typography.bodySmall)
                            Text(when {
                                offset > 0 -> "At last check: radio ${offset}s ahead of phone."
                                offset < 0 -> "At last check: radio ${-offset}s behind phone."
                                else -> "At last check: radio and phone matched."
                            }, style = MaterialTheme.typography.bodySmall)
                        } else Text("Not checked yet.", style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(onClick = { confirm(clock, "Check and sync radio clock?",
                            "Read and compare the clocks. The radio is advanced only if it is more than two seconds behind the phone; no backward time change is attempted.") },
                            enabled = clock.validFor(snapshot)) { Text("Check / sync radio clock") }
                        feedback(clock.target())
                    }
                }
                item(key = "rf") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        HorizontalDivider()
                        Text("RF configuration", style = MaterialTheme.typography.titleMedium)
                        if (!rfUnlocked) {
                            Text("RF fields are locked. Unlock to edit.", style = MaterialTheme.typography.bodySmall)
                            OutlinedButton(onClick = { confirmRfEdit = true },
                                enabled = editable && (cfg.rfParametersEditable || cfg.txPowerEditable)) { Text("Edit RF") }
                        } else {
                            TextButton(onClick = { rfUnlocked = false }) { Text("Discard changes / lock RF") }
                        }
                        if (cfg.firmwareCode >= 9) Text(
                            when (cfg.clientRepeatMode) {
                                0 -> "Client repeat: off (preserved)"
                                1 -> "Client repeat: on (preserved)"
                                else -> "Client repeat: not reported; RF parameters cannot be changed safely."
                            }, style = MaterialTheme.typography.bodySmall
                        )
                        key(cfg.frequencyMHz, cfg.bandwidthKHz, cfg.spreadingFactor, cfg.codingRate, cfg.txPower, rfUnlocked) {
                            val frequencySaved = String.format(Locale.ROOT, "%.3f", cfg.frequencyMHz)
                            val bandwidthSaved = String.format(Locale.ROOT, "%.3f", cfg.bandwidthKHz)
                            var frequency by rememberSaveable { mutableStateOf(frequencySaved) }
                            var bandwidth by rememberSaveable { mutableStateOf(bandwidthSaved) }
                            var spreading by rememberSaveable { mutableIntStateOf(cfg.spreadingFactor) }
                            var coding by rememberSaveable { mutableIntStateOf(cfg.codingRate) }
                            var power by rememberSaveable { mutableStateOf(cfg.txPower.toString()) }
                            val savedFrequency = rfWireUnits(frequencySaved, 150_000, 2_500_000)
                            val savedBandwidth = rfWireUnits(bandwidthSaved, 7_000, 500_000)
                            val matchIndex = rfPresets.indexOfFirst { it.frequencyKHz == savedFrequency &&
                                it.bandwidthHz == savedBandwidth && it.sf == cfg.spreadingFactor && it.cr == cfg.codingRate }
                            var presetChoice by rememberSaveable { mutableIntStateOf(matchIndex + 1) }
                            val freq = rfWireUnits(frequency, 150_000, 2_500_000)
                            val bw = rfWireUnits(bandwidth, 7_000, 500_000)
                            val powerValue = power.trim().toIntOrNull()?.takeIf { it in -9..cfg.maxTxPower }
                            val canEditParams = editable && rfUnlocked && cfg.rfParametersEditable
                            val canEditPower = editable && rfUnlocked && cfg.txPowerEditable
                            ChoiceField("Reference preset", presetChoice,
                                listOf(0 to "Custom / current") + rfPresets.mapIndexed { index, preset -> index + 1 to preset.label },
                                canEditParams) { index ->
                                presetChoice = index
                                rfPresets.getOrNull(index - 1)?.let { preset ->
                                    frequency = String.format(Locale.ROOT, "%.3f", preset.frequencyKHz / 1000.0)
                                    bandwidth = String.format(Locale.ROOT, "%.3f", preset.bandwidthHz / 1000.0)
                                    spreading = preset.sf
                                    coding = preset.cr
                                }
                            }
                            Text("Offline reference presets fill fields only. They do not select a region, change power, or confirm local radio compliance.",
                                style = MaterialTheme.typography.bodySmall)
                            OutlinedTextField(frequency, { frequency = it; presetChoice = 0 }, Modifier.fillMaxWidth(),
                                label = { Text("Frequency (MHz)") }, enabled = canEditParams, singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), isError = rfUnlocked && freq == null)
                            OutlinedTextField(bandwidth, { bandwidth = it; presetChoice = 0 }, Modifier.fillMaxWidth(),
                                label = { Text("Bandwidth (kHz)") }, enabled = canEditParams, singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), isError = rfUnlocked && bw == null)
                            ChoiceField("Spreading factor", spreading, (5..12).map { it to "SF$it" }, canEditParams) {
                                spreading = it; presetChoice = 0
                            }
                            ChoiceField("Coding rate", coding, (5..8).map { it to "4/$it" }, canEditParams) {
                                coding = it; presetChoice = 0
                            }
                            val rf = if (freq != null && bw != null)
                                RadioConfigRequest(RadioConfigOperation.RF_PARAMETERS, first = freq, second = bw,
                                    third = spreading, fourth = coding) else null
                            val changed = freq != savedFrequency || bw != savedBandwidth ||
                                spreading != cfg.spreadingFactor || coding != cfg.codingRate
                            SaveButton("Save RF parameters", enabled = canEditParams && changed && rf?.validFor(snapshot) == true,
                                onClick = {
                                    rf?.let { request ->
                                        confirm(request, "Save RF settings?",
                                            "Change $frequencySaved MHz / $bandwidthSaved kHz / SF${cfg.spreadingFactor} / 4/${cfg.codingRate} " +
                                                "to $frequency MHz / $bandwidth kHz / SF$spreading / 4/$coding? " +
                                                "Other radios may stop receiving messages. Use only settings supported by your hardware and permitted where you operate. " +
                                                "This preserves transmit power and client repeat mode.")
                                    }
                                })
                            feedback(SaveTarget(RadioConfigOperation.RF_PARAMETERS))
                            OutlinedTextField(power, { power = it }, Modifier.fillMaxWidth(),
                                label = { Text("Transmit power (dBm)") }, enabled = canEditPower, singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text), isError = rfUnlocked && powerValue == null,
                                supportingText = { Text("Radio-reported maximum: ${cfg.maxTxPower} dBm (not a regulatory limit).") })
                            val tx = powerValue?.let { RadioConfigRequest(RadioConfigOperation.TX_POWER, first = it) }
                            SaveButton("Save transmit power", enabled = canEditPower && powerValue != cfg.txPower && tx?.validFor(snapshot) == true,
                                onClick = {
                                    tx?.let { confirm(it, "Save transmit power?",
                                        "Change power from ${cfg.txPower} dBm to ${it.first} dBm? This may affect signal coverage. " +
                                            "Check the allowed limits for your hardware, antenna and location.") }
                                })
                            feedback(SaveTarget(RadioConfigOperation.TX_POWER))
                        }
                        Text("RF parameters and power are separate radio commands. Reconnect to verify saved values. No advert is sent automatically.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
                item(key = "channel-add") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        HorizontalDivider()
                        Text("Channels · ${snapshot.channels.size}/${cfg.maxChannels}", style = MaterialTheme.typography.titleMedium)
                        if (!cfg.channelsReady) Text("Channel list is incomplete. Reconnect before making changes.")
                        val free = snapshot.channels.size < cfg.maxChannels
                        val public = RadioConfigRequest(RadioConfigOperation.JOIN_PUBLIC)
                        if (snapshot.channels.none { it.kind == 0 || it.name.equals("Public", ignoreCase = true) }) {
                            OutlinedButton(onClick = { confirm(public, "Join Public?",
                                "Add the standard Public channel to a free slot.") },
                                enabled = public.validFor(snapshot)) { Text("Join Public") }
                        }
                        feedback(public.target())

                        var hashtag by rememberSaveable { mutableStateOf("") }
                        val normalized = normalizedHashtag(hashtag)
                        val hashtagRequest = normalized?.let { RadioConfigRequest(RadioConfigOperation.JOIN_HASHTAG, text = it) }
                        OutlinedTextField(hashtag, { hashtag = it }, Modifier.fillMaxWidth(), singleLine = true,
                            label = { Text("Hashtag channel") },
                            placeholder = { Text("#channel") },
                            enabled = editable && cfg.channelsReady && free,
                            isError = hashtag.isNotBlank() && normalized == null,
                            supportingText = { Text("1–30 letters, numbers, hyphens or underscores.") })
                        if (normalized != null && snapshot.channels.any { it.name.equals(normalized, ignoreCase = true) })
                            Text("This channel name is already configured.", style = MaterialTheme.typography.bodySmall)
                        SaveButton(label = "Save hashtag channel", enabled = hashtagRequest?.validFor(snapshot) == true,
                            onClick = { hashtagRequest?.let { submit(it) } })
                        feedback(SaveTarget(RadioConfigOperation.JOIN_HASHTAG))
                        if (!free) Text("All reported channel slots are occupied.")
                        Text("Public and hashtag channels use publicly known or derivable keys.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
                items(snapshot.channels, key = { "channel:${it.index}" }) { channel ->
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        HorizontalDivider()
                        Text("Slot ${channel.index} · ${channelKind(channel.kind)}", style = MaterialTheme.typography.titleSmall)
                        // Include the opaque identity token AND current name. Slot
                        // reuse or successful rename cannot restore a stale draft.
                        key(channel.historyToken, channel.name, channel.kind) {
                            if (channel.kind == 2) {
                                var name by rememberSaveable { mutableStateOf(channel.name) }
                                val rename = RadioConfigRequest(RadioConfigOperation.RENAME_CHANNEL, text = name.trim(), first = channel.index)
                                NameField("Channel name", name, { name = it },
                                    enabled = editable && cfg.channelsReady, privateChannel = true)
                                Text("Renaming keeps the radio key; previous local chat history stays separate.",
                                    style = MaterialTheme.typography.bodySmall)
                                SaveButton(label = "Save channel name", enabled = name.trim() != channel.name && rename.validFor(snapshot),
                                    onClick = { submit(rename) })
                                feedback(rename.target())
                            } else Text(channel.name)
                        }
                        val remove = RadioConfigRequest(RadioConfigOperation.REMOVE_CHANNEL, first = channel.index)
                        TextButton(onClick = { confirm(remove, "Remove channel?",
                            "Remove ${channel.name} from slot ${channel.index}? Its configuration and key will be removed from the radio. Local archived chat is retained. Private keys cannot be recovered here.",
                            requiresBackup = channel.kind == 2) },
                            enabled = remove.validFor(snapshot)) { Text("Remove from radio") }
                        feedback(remove.target())
                    }
                }
            }
        }
    }

    if (confirmRfEdit) {
        AlertDialog(
            onDismissRequest = { confirmRfEdit = false },
            title = { Text("Edit RF settings?") },
            text = { Text("Changing RF settings could cause loss of signal with other nodes. Check the current network settings and your radio's supported band before editing. Nothing is written until you confirm Save.") },
            confirmButton = {
                TextButton(enabled = editable && (cfg.rfParametersEditable || cfg.txPowerEditable),
                    onClick = { confirmRfEdit = false; rfUnlocked = true }) { Text("Edit RF") }
            },
            dismissButton = { TextButton(onClick = { confirmRfEdit = false }) { Text("Cancel") } }
        )
    }

    confirmation?.let { pending ->
        ConfigConfirmation(pending, snapshot, onDismiss = { confirmation = null }) {
            val saved = submit(pending.request, pending.expected)
            if (saved && (pending.request.operation == RadioConfigOperation.RF_PARAMETERS ||
                pending.request.operation == RadioConfigOperation.TX_POWER)) rfUnlocked = false
            confirmation = null
        }
    }
}

@Composable
private fun NameField(label: String, value: String, onChange: (String) -> Unit, enabled: Boolean,
                      privateChannel: Boolean = false) {
    val trimmed = value.trim()
    val valid = validRadioConfigName(trimmed) && (!privateChannel || !trimmed.startsWith("#"))
    OutlinedTextField(value, onChange, modifier = Modifier.fillMaxWidth(), label = { Text(label) },
        singleLine = true, enabled = enabled, isError = !valid,
        supportingText = {
            Text(if (privateChannel && trimmed.startsWith("#")) "Private channel names cannot start with #."
                else "${trimmed.toByteArray(Charsets.UTF_8).size}/31 UTF-8 bytes")
        })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChoiceField(label: String, value: Int, choices: List<Pair<Int, String>>, enabled: Boolean,
                        onChange: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded && enabled, onExpandedChange = { if (enabled) expanded = it }) {
        OutlinedTextField(value = choices.firstOrNull { it.first == value }?.second.orEmpty(),
            onValueChange = {}, readOnly = true, enabled = enabled, singleLine = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded && enabled) },
            modifier = Modifier.menuAnchor().fillMaxWidth())
        ExposedDropdownMenu(expanded = expanded && enabled, onDismissRequest = { expanded = false }) {
            choices.forEach { (key, text) ->
                DropdownMenuItem(text = { Text(text) }, onClick = {
                    onChange(key)
                    expanded = false
                })
            }
        }
    }
}

@Composable
private fun SaveButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth()) { Text(label) }
}

@Composable
private fun ResultText(cfg: RadioConfigSnapshot) {
    val result = cfg.resultText()
    if (result.isNotBlank()) Text(result, style = MaterialTheme.typography.bodySmall,
        color = when (cfg.state) {
            RadioConfigState.PENDING, RadioConfigState.ACCEPTED, RadioConfigState.VERIFIED, RadioConfigState.CLOCK_CURRENT ->
                MaterialTheme.colorScheme.primary
            RadioConfigState.CLOCK_AHEAD -> MaterialTheme.colorScheme.tertiary
            else -> MaterialTheme.colorScheme.error
        })
}

@Composable
private fun ConfigConfirmation(pending: PendingConfirmation, live: RadioSnapshot, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    var backupConfirmed by remember(pending) { mutableStateOf(false) }
    val sameTarget = sameRadioConfigTarget(pending.expected, live) && live.stateName == "Connected"
    val canConfirm = sameTarget && pending.request.validFor(live) && (!pending.requiresBackup || backupConfirmed)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(pending.title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Radio: ${pending.expected.selfName.ifBlank { pending.expected.deviceName }}",
                    style = MaterialTheme.typography.labelMedium)
                Text(pending.description)
                if (pending.requiresBackup) Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = backupConfirmed, onCheckedChange = { backupConfirmed = it })
                    Text("I have a separate backup of this private channel or no longer need it.")
                }
                if (!sameTarget) Text("Radio or settings changed. Cancel and review the current values.",
                    color = MaterialTheme.colorScheme.error)
                else if (!live.radioConfig.available) Text("Waiting for the radio to become ready.")
            }
        },
        confirmButton = { TextButton(onClick = onConfirm, enabled = canConfirm) { Text("Confirm") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
