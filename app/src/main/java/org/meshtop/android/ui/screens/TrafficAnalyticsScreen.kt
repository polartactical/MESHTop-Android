package org.meshtop.android.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date
import java.util.Locale

private val AnalyticsPanel = Color(0xFF192328)
private val AnalyticsTeal = Color(0xFF39C6A5)
private val AnalyticsMuted = Color(0xFFB0C0C4)
private val AnalyticsAmber = Color(0xFFFFB45C)
private val AnalyticsBlue = Color(0xFF659CDE)
private val AnalyticsPurple = Color(0xFFAA8EE2)

@Composable
internal fun TrafficAnalyticsScreen(vm: RadioViewModel) {
    val history by vm.trafficHistory.collectAsState()
    val exportStatus by vm.trafficExportStatus.collectAsState()
    var period by rememberSaveable { mutableStateOf(TrafficPeriod.FIFTEEN_MINUTES) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(history.session, history.endedAt) {
        now = System.currentTimeMillis()
        if (history.session > 0 && history.endedAt == null) {
            while (true) {
                delay(1_000)
                now = System.currentTimeMillis()
            }
        }
    }
    // A reception can arrive between clock ticks. Don't exclude the latest one until the next tick.
    val through = if (history.endedAt == null) maxOf(now, history.observations.lastOrNull()?.receivedAt ?: now) else now
    val window = remember(history, period, through) { summarizeTraffic(history, period, through) }
    val saveCsv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) {
        vm.finishTrafficExport(it)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        item {
            Text("RADIO TRAFFIC ANALYTICS", color = AnalyticsTeal, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Text(
                if (history.session == 0L) "Connect a radio to start a listening session."
                else if (history.endedAt == null) "Session ${history.session} · companion link open"
                else "Session ${history.session} · disconnected; final window retained",
                color = AnalyticsMuted, fontSize = 11.sp
            )
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TrafficPeriod.entries.forEach { choice ->
                    FilterChip(selected = period == choice, onClick = { period = choice }, label = { Text(choice.label) })
                }
            }
        }
        if (history.session > 0) {
            item {
                AnalyticsCard("Packet activity") {
                    Text(window.total.toString(), color = AnalyticsTeal, fontSize = 32.sp, fontWeight = FontWeight.Bold)
                    Text("Heard receptions · ${window.types.size} packet types", color = AnalyticsMuted, fontSize = 12.sp)
                    Text("${dateTime(window.start)} – ${dateTime(window.end)}", color = AnalyticsMuted, fontSize = 10.sp)
                    ActivityBars(window.buckets)
                    Text("${window.buckets.size} equal time bins · peak ${window.buckets.maxOrNull() ?: 0} receptions/bin",
                        color = AnalyticsMuted, fontSize = 10.sp)
                    if (window.total == 0) {
                        Text("No receptions in this period.", color = AnalyticsMuted, fontSize = 12.sp)
                    }
                }
            }
            item {
                AnalyticsCard("Packet types") {
                    if (window.types.isEmpty()) Text("No samples", color = AnalyticsMuted, fontSize = 12.sp)
                    window.types.entries.sortedWith(compareByDescending<Map.Entry<Int, Int>> { it.value }.thenBy { it.key })
                        .forEach { (type, count) ->
                            val color = when (type) {
                                0x04 -> AnalyticsTeal
                                0x02 -> AnalyticsBlue
                                0x05 -> AnalyticsPurple
                                0x09 -> AnalyticsAmber
                                else -> AnalyticsMuted
                            }
                            BreakdownRow(trafficTypeLabel(type), count, window.total, color)
                        }
                }
            }
            item {
                AnalyticsCard("Routing") {
                    BreakdownRow("Direct-routed", window.direct, window.total, AnalyticsBlue)
                    BreakdownRow("Flood · no reported hops", window.floodNoHops, window.total, AnalyticsTeal)
                    BreakdownRow("Flood · with reported hops", window.floodWithHops, window.total, AnalyticsAmber)
                    Text("Direct routing does not prove a direct RF link. Hop counts are only available for flooded packets.",
                        color = AnalyticsMuted, fontSize = 10.sp)
                }
            }
            item {
                AnalyticsCard("Signal statistics") {
                    SignalRow("RSSI", "dBm", window.rssi)
                    SignalRow("SNR", "dB", window.snr)
                    Text("Signal values describe the received RF hop, not necessarily the originating node.",
                        color = AnalyticsMuted, fontSize = 10.sp)
                }
            }
            item {
                AnalyticsCard("Observation and export") {
                    Text("${history.observations.size} / ${TRAFFIC_HISTORY_LIMIT} reception records retained",
                        color = AnalyticsMuted, fontSize = 11.sp)
                    if (history.evicted > 0) Text("${history.evicted} oldest records evicted; chart begins at retained coverage.",
                        color = AnalyticsAmber, fontSize = 11.sp)
                    if (history.sequenceGaps > 0) Text("${history.sequenceGaps} reception sequence gaps in this session; counts are incomplete.",
                        color = AnalyticsAmber, fontSize = 11.sp)
                    Text("Counts include separate receptions of the same packet. They are not unique messages, network-wide totals, airtime, or delivery rates. Reconnecting or restarting replaces this in-memory history.",
                        color = AnalyticsMuted, fontSize = 11.sp)
                    Button(
                        onClick = {
                            vm.stageTrafficExport(trafficCsv(history.session, window))
                            saveCsv.launch("meshtop-traffic-${System.currentTimeMillis()}.csv")
                        },
                        enabled = window.total > 0 && exportStatus != "Saving CSV…",
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Export selected period (CSV)") }
                    Text("CSV contains timestamps, packet types, routing flags and signal values; no names, coordinates, keys or message text.",
                        color = AnalyticsMuted, fontSize = 10.sp)
                    if (exportStatus.isNotBlank()) Text(exportStatus, color = AnalyticsTeal, fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
private fun AnalyticsCard(title: String, content: @Composable () -> Unit) {
    Surface(color = AnalyticsPanel, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

@Composable
private fun ActivityBars(buckets: List<Int>) {
    val peak = (buckets.maxOrNull() ?: 0).coerceAtLeast(1)
    Canvas(
        Modifier.fillMaxWidth().height(92.dp).semantics {
            contentDescription = "Reception counts, oldest to newest: ${buckets.joinToString(", ")}"
        }
    ) {
        val slot = size.width / buckets.size.coerceAtLeast(1)
        drawLine(AnalyticsMuted.copy(alpha = 0.4f), Offset(0f, size.height - 1f), Offset(size.width, size.height - 1f))
        buckets.forEachIndexed { index, count ->
            if (count > 0) {
                val height = size.height * count / peak
                drawRect(AnalyticsTeal, topLeft = Offset(slot * index + slot * 0.1f, size.height - height),
                    size = Size(slot * 0.8f, height))
            }
        }
    }
}

@Composable
private fun BreakdownRow(label: String, count: Int, total: Int, color: Color) {
    val fraction = if (total > 0) count.toFloat() / total else 0f
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Color.White, modifier = Modifier.weight(1f), fontSize = 12.sp)
        Text("$count · ${String.format(Locale.getDefault(), "%.0f", fraction * 100)}%", color = AnalyticsMuted, fontSize = 11.sp)
    }
    Box(Modifier.fillMaxWidth().height(6.dp).background(Color(0xFF34434A), RoundedCornerShape(4.dp))) {
        Box(Modifier.fillMaxWidth(fraction).height(6.dp).background(color, RoundedCornerShape(4.dp)))
    }
}

@Composable
private fun SignalRow(label: String, unit: String, stats: SignalSummary?) {
    Text("$label ($unit)", color = AnalyticsTeal, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    if (stats == null) {
        Text("No samples", color = AnalyticsMuted, fontSize = 11.sp)
    } else {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Min" to stats.min, "Mean" to stats.mean, "Max" to stats.max).forEach { (name, value) ->
                Column(Modifier.weight(1f)) {
                    Text(name, color = AnalyticsMuted, fontSize = 10.sp)
                    Text(String.format(Locale.getDefault(), "%.1f", value), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        Text("${stats.count} samples", color = AnalyticsMuted, fontSize = 10.sp)
    }
}

private fun dateTime(at: Long): String = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(at))
