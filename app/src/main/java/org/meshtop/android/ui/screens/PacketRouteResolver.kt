package org.meshtop.android.ui.screens

// Geometry is derived only from uniquely identified current-session radio data.
// No phone GPS, persisted coordinates, proximity guesses or sender-name matching.
internal const val ROUTE_LIFETIME_MS = 120_000L
private const val MAX_ROUTES = 60

internal enum class RouteKind(val title: String, val color: String) {
    ADVERT("Advert", "#21C999"),
    CHANNEL("Channel", "#28A9F5"),
    DIRECT("Direct message", "#F9AC39"),
    TRACE("Trace", "#D69CFF"),
    OTHER("Other / control", "#E7E7E7");

    companion object {
        fun fromPacket(type: Int): RouteKind = when (type) {
            0x04 -> ADVERT
            0x05 -> CHANNEL
            0x02 -> DIRECT
            0x09 -> TRACE
            else -> OTHER
        }
    }
}

internal data class RoutePoint(val key: String, val latitude: Double, val longitude: Double)
internal data class ResolvedPacketRoute(
    val packetId: Long,
    val receivedAt: Long,
    val kind: RouteKind,
    val complete: Boolean,
    val segments: List<List<RoutePoint>>
)
internal data class RouteResult(
    val routes: List<ResolvedPacketRoute> = emptyList(),
    val unresolved: Int = 0,
    val unsupported: Int = 0,
    val expired: Int = 0,
    val ambiguousHops: Int = 0,
    val missingHops: Int = 0
)

internal fun fullRouteKey(key: String): Boolean =
    key.length == 64 && key.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

internal fun receiverFromSnapshot(snapshot: RadioSnapshot): RoutePoint? {
    if (snapshot.stateName != "Connected" || !snapshot.hasSelfLocation ||
        !fullRouteKey(snapshot.selfKey) ||
        !validNodeCoordinate(snapshot.selfLatitude, snapshot.selfLongitude)) return null
    return RoutePoint(snapshot.selfKey.lowercase(), snapshot.selfLatitude, snapshot.selfLongitude)
}

internal fun currentSessionPackets(snapshot: RadioSnapshot): List<HeardPacket> =
    if (snapshot.stateName == "Connected" && snapshot.radioSession > 0L)
        snapshot.heardPackets.filter { it.radioSession == snapshot.radioSession }
    else emptyList()

internal fun resolvePacketRoutes(
    packets: List<HeardPacket>,
    locations: List<LocatedNodeRecord>,
    knownKeys: Set<String>,
    receiver: RoutePoint?,
    now: Long,
    removalCutoffs: Map<String, Long> = emptyMap()
): RouteResult {
    val validLocations = locations.filter {
        fullRouteKey(it.key) && validNodeCoordinate(it.latitude, it.longitude)
    }.associateBy { it.key.lowercase() }
    // Include unlocated identities: one located match plus one unlocated match is
    // still ambiguous. A prefix is not a full public key.
    val identities = (knownKeys + validLocations.keys + listOfNotNull(receiver?.key))
        .filter(::fullRouteKey).map { it.lowercase() }.toSet()
    val routes = mutableListOf<ResolvedPacketRoute>()
    var unresolved = 0
    var unsupported = 0
    var expired = 0
    var ambiguous = 0
    var missing = 0
    val recent = packets.sortedByDescending { it.receivedAt }
        .distinctBy { listOf(it.id, it.type, it.flood, it.key.lowercase(), it.hops.map { hop -> hop.lowercase() }) }
    for (packet in recent) {
        if (packet.receivedAt <= 0L || packet.receivedAt > now ||
            now - packet.receivedAt >= ROUTE_LIFETIME_MS) {
            expired++
            continue
        }
        // A direct-routed copy strips hops as it travels; an empty non-flood
        // path is NOT evidence of a single RF hop.
        if (!packet.flood) {
            unsupported++
            continue
        }
        fun pointFor(key: String): RoutePoint? {
            if (!afterForget(key, packet.receivedAt, removalCutoffs)) return null
            if (key == receiver?.key) return receiver
            val node = validLocations[key] ?: return null
            return RoutePoint(key, node.latitude, node.longitude)
        }
        val sender = if (packet.type == 0x04 && fullRouteKey(packet.key))
            pointFor(packet.key.lowercase()) else null
        val chain = mutableListOf<RoutePoint?>(sender)
        for (hop in packet.hops) {
            val prefix = hop.lowercase()
            val matches = if (prefix.length in setOf(2, 4, 6) &&
                prefix.all { it in '0'..'9' || it in 'a'..'f' })
                identities.filter { it.startsWith(prefix) } else emptyList()
            if (matches.size > 1) ambiguous++
            val key = matches.singleOrNull()
            val point = if (key != null && key != receiver?.key &&
                validLocations[key]?.role == 2) pointFor(key) else null
            if (matches.size <= 1 && point == null) missing++
            chain.add(point)
        }
        // If the sender is the receiver itself, a logged relayed copy may be
        // heard back. The ordered evidence is still a path returning to RX.
        chain.add(receiver)
        val segments = mutableListOf<List<RoutePoint>>()
        var run = mutableListOf<RoutePoint>()
        fun flush() {
            if (run.size >= 2) segments.add(run.toList())
            run = mutableListOf()
        }
        for (point in chain) {
            if (point == null) {
                flush()
            } else if (run.lastOrNull()?.let {
                    it.latitude == point.latitude && it.longitude == point.longitude
                } != true) {
                run.add(point)
            }
        }
        flush()
        if (segments.isEmpty()) {
            unresolved++
        } else {
            routes.add(ResolvedPacketRoute(packet.id, packet.receivedAt,
                RouteKind.fromPacket(packet.type), chain.all { it != null }, segments))
        }
    }
    return RouteResult(routes.take(MAX_ROUTES), unresolved, unsupported, expired, ambiguous, missing)
}

/** Fictional map-only data. Never passed to the radio, ViewModel, archive or feed. */
internal object RouteDemo {
    private fun key(prefix: String) = prefix.padEnd(64, '0')
    private fun node(prefix: String, name: String, role: Int, lat: Double, lon: Double) =
        LocatedNodeRecord(key(prefix), name, role, false, lat, lon, 0L, "Simulation")

    val nodes = listOf(
        node("a101", "Demo node", 1, 40.025, -105.12),
        node("b201", "Demo repeater A", 2, 40.08, -105.05),
        node("c301", "Demo repeater B", 2, 39.98, -104.99),
        node("d401", "Demo room", 3, 40.055, -104.89),
        node("b202", "Demo collision", 2, 39.94, -105.13),
        node("d501", "Demo repeater C", 2, 40.12, -104.92)
    )
    val receiver = RoutePoint(key("e501"), 39.965, -104.86)
    const val now = 1_000_000L
    private fun packet(id: Long, type: Int, sender: String, hops: List<String>, flood: Boolean = true) =
        HeardPacket(now - id * 1000L, type, flood, hops, 8.0, -75, id,
            sender, "", 0, false, 0.0, 0.0, "", "", -1)
    val packets = listOf(
        packet(1, 4, nodes[0].key, listOf("b201", "c301")),
        packet(2, 5, "", listOf("b201", "c301")),
        packet(3, 2, "", listOf("b202")),
        packet(4, 4, nodes[3].key, emptyList()),
        packet(5, 9, "", listOf("ff", "d501")),
        packet(6, 4, nodes[0].key, listOf("b2")), // ambiguous
        packet(7, 4, nodes[0].key, emptyList(), false),
        packet(8, 3, "", listOf("b201"))
    )
}
