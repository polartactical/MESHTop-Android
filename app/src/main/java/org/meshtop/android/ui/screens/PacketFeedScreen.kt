package org.meshtop.android.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.DateFormat
import java.util.Date

private val FeedPanel = Color(0xE6192328)
private val FeedTeal = Color(0xFF39C6A5)
private val FeedMuted = Color(0xFFB0C0C4)

@Composable
fun PacketFeedScreen(vm: RadioViewModel) {
    val snapshot by vm.snapshot.collectAsState()
    val packets = remember(snapshot.heardPackets) {
        snapshot.heardPackets.sortedByDescending { it.receivedAt }
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("RADIO PACKET FEED", color = FeedTeal, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        Text(
            "${packets.size} recent packets heard by this radio · local receive log",
            color = FeedMuted,
            fontSize = 11.sp
        )
        if (packets.isEmpty()) {
            Surface(color = FeedPanel, shape = RoundedCornerShape(10.dp)) {
                Text(
                    "No packet events have been reported by the connected radio yet. Entries appear when the companion reports received radio traffic.",
                    color = Color.White,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(16.dp)
                )
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                items(packets, key = { "${it.id}-${it.receivedAt}" }) { packet ->
                    val kind = when (packet.type) {
                        0x04 -> "ADVERT"
                        0x05 -> "CHANNEL MESSAGE"
                        0x02 -> "DIRECT MESSAGE"
                        0x09 -> "TRACE"
                        else -> "PACKET TYPE ${packet.type}"
                    }
                    val identity = packet.name.ifBlank { packet.sender }.ifBlank { packet.key.take(10) }
                    val hopText = if (packet.hops.isEmpty()) "direct / none reported" else packet.hops.joinToString(" → ")
                    val timeText = DateFormat.getTimeInstance().format(Date(packet.receivedAt))
                    Surface(color = FeedPanel, shape = RoundedCornerShape(9.dp)) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(kind, color = FeedTeal, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                Text(if (packet.flood) "FLOOD" else "DIRECT ROUTE", color = FeedMuted, fontSize = 9.sp)
                            }
                            if (identity.isNotBlank()) Text(identity, color = Color.White, fontSize = 12.sp)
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
}
