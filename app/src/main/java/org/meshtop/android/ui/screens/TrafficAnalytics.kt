package org.meshtop.android.ui.screens

/** Metadata only: no messages, keys, node names, channels, coordinates or hop hashes. */
data class TrafficObservation(
    val sequence: Long,
    val receivedAt: Long,
    val type: Int,
    val flood: Boolean,
    val floodHops: Int,
    val rssi: Int,
    val snr: Double
)

internal const val TRAFFIC_HISTORY_LIMIT = 10_000
internal const val TRAFFIC_BUCKETS = 12

data class TrafficHistory(
    val session: Long = 0,
    val startedAt: Long = 0,
    val endedAt: Long? = null,
    val observations: List<TrafficObservation> = emptyList(),
    val sequenceGaps: Long = 0,
    val evicted: Long = 0
)

/**
 * Called under RadioViewModel's native lock. The native RX sequence increases
 * for each accepted receive-log event, independently of its packet hash.
 * Only the newest link is retained, including after disconnect. The old
 * native feed remains intact; previous-session records cannot leak into analytics.
 */
internal class TrafficRecorder(
    private val limit: Int = TRAFFIC_HISTORY_LIMIT,
    private val onReceptions: (Long, List<TrafficObservation>) -> Unit = { _, _ -> }
) {
    init { require(limit > 0) }
    private val samples = ArrayDeque<TrafficObservation>()
    private var session = 0L
    private var startedAt = 0L
    private var endedAt: Long? = null
    private var lastSequence = 0L
    private var gaps = 0L
    private var evicted = 0L

    fun observe(session: Long, active: Boolean, now: Long, packets: List<HeardPacket>): TrafficHistory? {
        if (session <= 0L) return null
        var changed = false
        if (session != this.session) {
            this.session = session
            samples.clear()
            startedAt = minOf(now, packets.asSequence().filter { it.radioSession == session && it.receivedAt > 0L }
                .minOfOrNull { it.receivedAt } ?: now)
            endedAt = if (active) null else now
            lastSequence = 0
            gaps = 0
            evicted = 0
            changed = true
        }
        if (!active && endedAt == null) {
            endedAt = now
            changed = true
        }
        val fresh = mutableListOf<TrafficObservation>()
        // Native records are in reception sequence order, oldest first.
        for (packet in packets) {
            if (packet.radioSession != session || packet.receptionSequence <= lastSequence) continue
            val sequence = packet.receptionSequence
            gaps += sequence - lastSequence - 1
            lastSequence = sequence
            val observation = TrafficObservation(sequence, packet.receivedAt, packet.type, packet.flood,
                if (packet.flood) packet.hops.size else 0, packet.rssi, packet.snr)
            samples.addLast(observation)
            fresh.add(observation)
            if (samples.size > limit) {
                samples.removeFirst()
                evicted++
            }
            changed = true
        }
        if (fresh.isNotEmpty()) onReceptions(session, fresh)
        if (!changed) return null
        return TrafficHistory(session, startedAt, endedAt, samples.toList(), gaps, evicted)
    }
}

internal enum class TrafficPeriod(val label: String, val durationMs: Long?) {
    FIVE_MINUTES("5 min", 5 * 60_000L),
    FIFTEEN_MINUTES("15 min", 15 * 60_000L),
    ONE_HOUR("1 hour", 60 * 60_000L),
    SESSION("Session", null)
}

internal data class SignalSummary(val count: Int, val min: Double, val mean: Double, val max: Double)

internal data class TrafficWindow(
    val start: Long,
    val end: Long,
    val observations: List<TrafficObservation>,
    val buckets: List<Int>,
    val types: Map<Int, Int>,
    val direct: Int,
    val floodNoHops: Int,
    val floodWithHops: Int,
    val rssi: SignalSummary?,
    val snr: SignalSummary?
) {
    val total: Int get() = observations.size
}

private fun signalSummary(values: List<Double>): SignalSummary? {
    val finite = values.filter { it.isFinite() }
    if (finite.isEmpty()) return null
    return SignalSummary(finite.size, finite.min(), finite.average(), finite.max())
}

/** Half-open bins except that the final bin includes the end timestamp. */
internal fun summarizeTraffic(history: TrafficHistory, period: TrafficPeriod, now: Long): TrafficWindow {
    val end = maxOf(history.startedAt, history.endedAt ?: now)
    val requestedStart = maxOf(history.startedAt, period.durationMs?.let { end - it } ?: history.startedAt)
    // When old history has rolled off, avoid plotting the evicted interval as silent traffic.
    val oldest = history.observations.minOfOrNull { it.receivedAt }
    val start = if (history.evicted > 0 && oldest != null) maxOf(requestedStart, oldest.coerceAtMost(end)) else requestedStart
    return summarizeObservations(history.observations.filter { it.receivedAt in start..end }, start, end)
}

/** Caller supplies exactly the observations inside the stated window. */
internal fun summarizeObservations(samples: List<TrafficObservation>, start: Long, end: Long): TrafficWindow {
    val span = (end - start).coerceAtLeast(1)
    val bins = IntArray(TRAFFIC_BUCKETS)
    for (sample in samples) {
        val bin = (((sample.receivedAt - start).toDouble() / span) * TRAFFIC_BUCKETS).toInt()
            .coerceIn(0, TRAFFIC_BUCKETS - 1)
        bins[bin]++
    }
    return TrafficWindow(
        start, end, samples, bins.toList(),
        samples.groupingBy { it.type }.eachCount().toSortedMap(),
        samples.count { !it.flood },
        samples.count { it.flood && it.floodHops == 0 },
        samples.count { it.flood && it.floodHops > 0 },
        signalSummary(samples.map { it.rssi.toDouble() }),
        signalSummary(samples.map { it.snr })
    )
}

internal fun trafficTypeLabel(type: Int): String = when (type) {
    0x04 -> "Advert"
    0x05 -> "Channel message"
    0x02 -> "Direct message"
    0x09 -> "Trace"
    else -> "Type 0x" + type.toString(16).uppercase().padStart(2, '0')
}

/** CSV contains exactly the retained observations visible in the selected window. */
internal fun trafficCsv(session: Long, window: TrafficWindow): String = buildString {
    appendLine("radio_session,reception_sequence,received_at_epoch_ms,packet_type,route,reported_flood_hops,rssi_dbm,snr_db")
    window.observations.forEach { entry ->
        append(session).append(',').append(entry.sequence).append(',').append(entry.receivedAt).append(',')
        append(entry.type).append(',').append(if (entry.flood) "flood" else "direct").append(',')
        if (entry.flood) append(entry.floodHops)
        append(',').append(entry.rssi).append(',')
        if (entry.snr.isFinite()) append(entry.snr)
        appendLine()
    }
}
