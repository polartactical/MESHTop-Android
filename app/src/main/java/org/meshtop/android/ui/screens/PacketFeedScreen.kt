package org.meshtop.android.ui.screens

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.FilterChip
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import org.meshtop.android.BuildConfig
import org.meshtop.android.ble.BleDiagnostics
import java.text.DateFormat
import java.util.Date

private val FeedPanel = Color(0xE6192328)
private val FeedTeal = Color(0xFF39C6A5)
private val FeedMuted = Color(0xFFB0C0C4)

@Composable
internal fun PacketFeedScreen(vm: RadioViewModel, openSavedAnalytics: Boolean) {
    var analytics by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = analytics) { analytics = false }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !analytics, onClick = { analytics = false }, label = { Text("Packet feed") })
            FilterChip(selected = analytics, onClick = { analytics = true }, label = { Text("Analytics") })
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (analytics) TrafficAnalyticsScreen(vm, openSavedAnalytics) else PacketFeedContent(vm)
        }
    }
}

@Composable
private fun PacketFeedContent(vm: RadioViewModel) {
    val context = LocalContext.current
    val snapshot by vm.snapshot.collectAsState()
    val transport by vm.transportState.collectAsState()
    val parseError by vm.snapshotParseError.collectAsState()
    val protocolEvents by vm.protocolEvents.collectAsState()
    val pumpStatus by vm.pumpStatus.collectAsState()
    val historyStatus by vm.historyStatus.collectAsState()
    val ble by vm.bleDiagnostics.collectAsState()
    val packets = remember(snapshot.heardPackets) {
        snapshot.heardPackets.sortedByDescending { it.receivedAt }
    }
    val advertPackets = packets.filter { it.type == 0x04 }
    val locatedAdverts = advertPackets.filter { diagnosticLocationAvailable(it.hasLocation, it.latitude, it.longitude) }

    // The feed header, export action and packets share a bounded scroll
    // container. Tall headers must not leave the list with zero height.
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(7.dp),
        contentPadding = PaddingValues(bottom = 8.dp)
    ) {
        item(key = "feed-header") {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("RADIO PACKET FEED", color = FeedTeal, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Text(
                    "${packets.size} recent packets heard by this radio · local receive log",
                    color = FeedMuted,
                    fontSize = 11.sp
                )
                Text(
                    "Adverts: ${advertPackets.size} · with coordinates: ${locatedAdverts.size}",
                    color = if (locatedAdverts.isEmpty() && advertPackets.isNotEmpty()) Color(0xFFFFC078) else FeedMuted,
                    fontSize = 11.sp
                )
                Button(
                    onClick = {
                        try {
                            val export = buildPacketFeedDebugExport(
                                snapshot = snapshot,
                                transport = transport,
                                parseError = parseError,
                                protocolEvents = protocolEvents,
                                pumpStatus = pumpStatus,
                                historyStatus = historyStatus,
                                ble = ble
                            )
                            val intent = Intent(Intent.ACTION_SEND).apply {
                                type = "application/json"
                                putExtra(Intent.EXTRA_SUBJECT, "MeshHalla radio debug export")
                                putExtra(Intent.EXTRA_TEXT, export)
                            }
                            context.startActivity(Intent.createChooser(intent, "Export MeshHalla debug data"))
                        } catch (_: Exception) {
                            Toast.makeText(context, "Could not export debug data", Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF34434A), contentColor = Color.White)
                ) {
                    Text("EXPORT DEBUG DATA", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
                Text("Debug exports include radio and node identifiers and reported coordinates. Share only with intended recipients.",
                    color = FeedMuted, fontSize = 10.sp)
            }
        }
        if (packets.isEmpty()) {
            item(key = "empty-feed") {
                Surface(color = FeedPanel, shape = RoundedCornerShape(10.dp)) {
                    Text(
                        "No packet events have been reported by the connected radio yet. Entries appear when the companion reports received radio traffic.",
                        color = Color.White,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }
        } else {
            items(packets, key = { "${it.radioSession}-${it.receptionSequence}" }) { packet ->
                val kind = when (packet.type) {
                    0x04 -> "ADVERT"
                    0x05 -> "CHANNEL MESSAGE"
                    0x02 -> "DIRECT MESSAGE"
                    0x09 -> "TRACE"
                    else -> "PACKET TYPE ${packet.type}"
                }
                val identity = packet.name.ifBlank { packet.sender }.ifBlank { packet.key.take(10) }
                val hasLocation = diagnosticLocationAvailable(packet.hasLocation, packet.latitude, packet.longitude)
                val hopText = if (packet.hops.isEmpty()) "direct / none reported" else packet.hops.joinToString(" → ")
                val timeText = DateFormat.getTimeInstance().format(Date(packet.receivedAt))
                Surface(color = FeedPanel, shape = RoundedCornerShape(9.dp)) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(kind, modifier = Modifier.weight(1f), color = FeedTeal, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            Text(if (packet.flood) "FLOOD" else "DIRECT ROUTE", color = FeedMuted, fontSize = 9.sp)
                        }
                        if (identity.isNotBlank()) Text(identity, color = Color.White, fontSize = 12.sp)
                        if (packet.type == 0x04) {
                            Text(
                                if (hasLocation) "Location: ${"%.6f".format(packet.latitude)}, ${"%.6f".format(packet.longitude)}"
                                else "Location: not present in decoded advert",
                                color = if (hasLocation) FeedTeal else Color(0xFFFFC078),
                                fontSize = 10.sp
                            )
                            Text("Role: ${packet.role} · Key: ${packet.key.take(12)}", color = FeedMuted, fontSize = 9.sp)
                        }
                        if (packet.channel.isNotBlank()) Text("#${packet.channel}", color = FeedMuted, fontSize = 10.sp)
                        Text("Hops: $hopText", color = FeedMuted, fontSize = 10.sp)
                        Text(
                            "SNR ${"%.1f".format(packet.snr)} dB · RSSI ${packet.rssi} dBm · $timeText",
                            color = FeedMuted,
                            fontSize = 9.sp
                        )
                    }
                }
            }
        }
    }
}

private fun buildPacketFeedDebugExport(
    snapshot: RadioSnapshot,
    transport: String,
    parseError: String,
    protocolEvents: List<String>,
    pumpStatus: String,
    historyStatus: String,
    ble: BleDiagnostics
): String {
    val adverts = snapshot.heardPackets.filter { it.type == 0x04 }
    val packetsJson = JSONArray()
    snapshot.heardPackets.sortedByDescending { it.receivedAt }.forEach { packet ->
        packetsJson.put(JSONObject().apply {
            put("receivedAt", packet.receivedAt)
            put("type", packet.type)
            put("typeName", when (packet.type) {
                0x04 -> "ADVERT"
                0x05 -> "CHANNEL_MESSAGE"
                0x02 -> "DIRECT_MESSAGE"
                0x09 -> "TRACE"
                else -> "UNKNOWN"
            })
            put("flood", packet.flood)
            put("hops", JSONArray(packet.hops))
            put("snr", diagnosticNumber(packet.snr) ?: JSONObject.NULL)
            put("rssi", packet.rssi)
            put("packetId", packet.id)
            put("advertKeyPrefix", packet.key.take(12))
            put("advertName", packet.name)
            put("advertRole", packet.role)
            val hasLocation = diagnosticLocationAvailable(packet.hasLocation, packet.latitude, packet.longitude)
            put("hasLocation", hasLocation)
            if (hasLocation) {
                put("latitude", packet.latitude)
                put("longitude", packet.longitude)
            }
            put("channel", packet.channel)
            put("sender", packet.sender)
            put("sourceHash", packet.sourceHash)
        })
    }
    val contactsJson = JSONArray()
    snapshot.contacts.forEach { contact ->
        contactsJson.put(JSONObject().apply {
            put("keyPrefix", contact.key.take(12))
            put("name", contact.name)
            put("type", contact.type)
            val hasLocation = diagnosticLocationAvailable(contact.hasLocation, contact.latitude, contact.longitude)
            put("hasLocation", hasLocation)
            if (hasLocation) {
                put("latitude", contact.latitude)
                put("longitude", contact.longitude)
            }
            put("pathLength", contact.pathLen)
            put("lastAdvert", contact.lastAdvert)
        })
    }
    return JSONObject().apply {
        put("format", "MESHTop-debug-export")
        put("schemaVersion", 1)
        put("exportedAt", System.currentTimeMillis())
        put("appVersion", BuildConfig.VERSION_NAME)
        put("versionCode", BuildConfig.VERSION_CODE)
        put("protocolPump", pumpStatus)
        put("historyStorage", historyStatus)
        put("ble", JSONObject().apply {
            put("gattState", ble.connectionState)
            put("cccdStatus", ble.cccdStatus)
            put("mtu", ble.mtu)
            put("receivedFrames", ble.receivedFrames)
            put("receivedBytes", ble.receivedBytes)
            put("transmittedFramesQueued", ble.transmittedFramesQueued)
            put("transmittedFramesCompleted", ble.transmittedFramesCompleted)
            put("writeQueueDepth", ble.writeQueueDepth)
            put("writeErrors", ble.writeErrors)
            put("lastRxAt", ble.lastRxAt)
            put("lastTxAt", ble.lastTxAt)
        })
        put("transport", transport)
        put("snapshotParseError", diagnosticParseSummary(parseError))
        put("radio", JSONObject().apply {
            put("state", snapshot.stateName)
            put("status", snapshot.status)
            put("deviceName", snapshot.deviceName)
            put("advertisedName", snapshot.selfName)
            put("firmware", snapshot.firmware)
            put("batteryMv", snapshot.batteryMv)
        })
        put("counts", JSONObject().apply {
            put("packets", snapshot.heardPackets.size)
            put("adverts", adverts.size)
            put("advertsWithCoordinates", adverts.count { diagnosticLocationAvailable(it.hasLocation, it.latitude, it.longitude) })
            put("contacts", snapshot.contacts.size)
            put("contactsWithCoordinates", snapshot.contacts.count { diagnosticLocationAvailable(it.hasLocation, it.latitude, it.longitude) })
            put("channels", snapshot.channels.size)
            put("conversations", snapshot.conversations.size)
        })
        put("packets", packetsJson)
        put("contacts", contactsJson)
        put("protocolEvents", JSONArray(protocolEvents.takeLast(120)))
    }.toString(2)
}
