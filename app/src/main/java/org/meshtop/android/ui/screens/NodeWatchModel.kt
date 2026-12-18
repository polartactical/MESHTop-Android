package org.meshtop.android.ui.screens

internal fun watchKey(value: String): String? = value.trim().lowercase().takeIf {
    it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' }
}

internal data class WatchedNode(
    val key: String,
    val name: String,
    val role: Int,
    val addedAt: Long,
    val lastHeardAt: Long = 0,
    val lastContactAdvertAt: Long = 0,
    val latestSignal: NodeSignalSample? = null
)

internal data class WatchCandidate(
    val key: String,
    val name: String,
    val role: Int,
    val lastHeardAt: Long = 0,
    val lastContactAdvertAt: Long = 0,
    val latestSignal: NodeSignalSample? = null,
    val radioFavorite: Boolean? = null,
    val currentContact: Boolean = false,
    val hasLocation: Boolean = false
) {
    fun asWatch(addedAt: Long) = WatchedNode(
        key, name, role, addedAt, lastHeardAt, lastContactAdvertAt, latestSignal
    )
}

internal data class WatchObservation(
    val candidates: List<WatchCandidate>,
    val cutoffs: Map<String, Long>
)

private fun newerSignal(a: NodeSignalSample?, b: NodeSignalSample?): NodeSignalSample? =
    when {
        a == null -> b
        b == null -> a
        b.receivedAt > a.receivedAt -> b
        b.receivedAt == a.receivedAt && b.packetId > a.packetId -> b
        else -> a
    }

internal fun mergeWatch(node: WatchedNode, candidate: WatchCandidate): WatchedNode {
    require(node.key == candidate.key)
    return node.copy(
        name = candidate.name.ifBlank { node.name },
        role = if (candidate.role in 1..3) candidate.role else node.role,
        lastHeardAt = maxOf(node.lastHeardAt, candidate.lastHeardAt),
        lastContactAdvertAt = maxOf(node.lastContactAdvertAt, candidate.lastContactAdvertAt),
        latestSignal = newerSignal(node.latestSignal, candidate.latestSignal)
    )
}

/**
 * Only an advert with an exact full public key is attributable to a node.
 * A contact timestamp is separate from a reception timestamp. Route hops,
 * short hashes, name matching and message contents are deliberately excluded.
 */
internal fun watchObservation(snapshot: RadioSnapshot, archive: NodeArchiveState): WatchObservation {
    val cutoffs = mergeRemovalCutoffs(archive.forgottenAt, snapshot.contactRemovals)
    val self = watchKey(snapshot.selfKey)
    val candidates = linkedMapOf<String, WatchCandidate>()

    fun add(candidate: WatchCandidate) {
        if (candidate.key == self) return
        val old = candidates[candidate.key]
        candidates[candidate.key] = if (old == null) candidate else old.copy(
            name = candidate.name.ifBlank { old.name },
            role = if (candidate.role in 1..3) candidate.role else old.role,
            lastHeardAt = maxOf(old.lastHeardAt, candidate.lastHeardAt),
            lastContactAdvertAt = maxOf(old.lastContactAdvertAt, candidate.lastContactAdvertAt),
            latestSignal = newerSignal(old.latestSignal, candidate.latestSignal),
            radioFavorite = candidate.radioFavorite ?: old.radioFavorite,
            currentContact = old.currentContact || candidate.currentContact,
            hasLocation = old.hasLocation || candidate.hasLocation
        )
    }

    archive.nodes.forEach { record ->
        val key = watchKey(record.key) ?: return@forEach
        if (!afterForget(key, record.locationAt, cutoffs)) return@forEach
        add(WatchCandidate(key, record.name, record.role,
            lastHeardAt = if (record.source == "Advert") record.locationAt.coerceAtLeast(0L) else 0,
            lastContactAdvertAt = if (record.source == "Contact") record.locationAt.coerceAtLeast(0L) else 0,
            radioFavorite = record.radioFavorite, hasLocation = true))
    }
    archive.signalHistory.forEach { (rawKey, samples) ->
        val key = watchKey(rawKey) ?: return@forEach
        val latest = samples.asSequence().filter {
            watchKey(it.key) == key && it.snr.isFinite() && it.receivedAt > 0 &&
                afterForget(key, it.receivedAt, cutoffs)
        }.maxByOrNull { it.receivedAt } ?: return@forEach
        add(WatchCandidate(key, "", 0, lastHeardAt = latest.receivedAt, latestSignal = latest))
    }

    snapshot.heardPackets.asSequence().filter { it.type == 0x04 && it.receivedAt > 0 }
        .sortedBy { it.receivedAt }.forEach { packet ->
            val key = watchKey(packet.key) ?: return@forEach
            if (!afterForget(key, packet.receivedAt, cutoffs)) return@forEach
            val signal = if (packet.snr.isFinite()) NodeSignalSample(
                key, packet.receivedAt, packet.id, packet.rssi, packet.snr, packet.flood
            ) else null
            add(WatchCandidate(key, packet.name, packet.role, lastHeardAt = packet.receivedAt,
                latestSignal = signal, hasLocation = packet.hasLocation &&
                    validNodeCoordinate(packet.latitude, packet.longitude)))
        }

    if (snapshot.stateName == "Connected") snapshot.contacts.forEach { contact ->
        val key = watchKey(contact.key) ?: return@forEach
        if (!afterForget(key, contact.lastAdvert, cutoffs)) return@forEach
        // A connected contact can be listed even if the radio has no location or advert time.
        add(WatchCandidate(key, contact.name, contact.type,
            lastContactAdvertAt = contact.lastAdvert.coerceAtLeast(0L),
            radioFavorite = contact.favorite, currentContact = true,
            hasLocation = contact.hasLocation && validNodeCoordinate(contact.latitude, contact.longitude)))
    }
    return WatchObservation(candidates.values.toList(), cutoffs)
}

internal enum class WatchActivity { PAUSED, LISTENING, RECENT, QUIET }

internal data class WatchWindow(
    val startedElapsed: Long,
    val lastReceivedElapsed: Long? = null
)

internal data class WatchMonitorState(
    val windows: Map<String, WatchWindow> = emptyMap()
) {
    fun activity(key: String, elapsed: Long, thresholdMinutes: Int): WatchActivity {
        val window = windows[key] ?: return WatchActivity.PAUSED
        val anchor = window.lastReceivedElapsed ?: window.startedElapsed
        if ((elapsed - anchor).coerceAtLeast(0L) >= thresholdMinutes * 60_000L) {
            return WatchActivity.QUIET
        }
        return if (window.lastReceivedElapsed != null) WatchActivity.RECENT else WatchActivity.LISTENING
    }
}

private data class WatchPacketId(
    val session: Long,
    val key: String,
    val receivedAt: Long,
    val id: Long,
    val flood: Boolean
)

/** In-process monotonic listening windows, never inferred across an app/connection gap. */
internal class WatchMonitor {
    private var session: Pair<Long, String>? = null
    private var previousPackets = emptySet<WatchPacketId>()
    private var windows = emptyMap<String, WatchWindow>()

    fun update(
        foreground: Boolean,
        snapshot: RadioSnapshot,
        watchedKeys: Set<String>,
        cutoffs: Map<String, Long>,
        elapsed: Long
    ): WatchMonitorState {
        if (!foreground || snapshot.stateName != "Connected") {
            session = null
            previousPackets = emptySet()
            windows = emptyMap()
            return WatchMonitorState()
        }
        val incomingSession = snapshot.radioSession to snapshot.selfKey
        val packets = snapshot.heardPackets.mapNotNull { packet ->
            if (packet.type != 0x04 || packet.radioSession != snapshot.radioSession ||
                packet.receivedAt <= 0L) return@mapNotNull null
            val key = watchKey(packet.key) ?: return@mapNotNull null
            if (!afterForget(key, packet.receivedAt, cutoffs)) return@mapNotNull null
            WatchPacketId(packet.radioSession, key, packet.receivedAt, packet.id, packet.flood)
        }.toSet()
        if (incomingSession != session) {
            // The feed survives reconnects; baseline existing records instead of
            // treating them as just received when entering a new listening window.
            session = incomingSession
            previousPackets = packets
            windows = watchedKeys.associateWith { WatchWindow(elapsed) }
            return WatchMonitorState(windows)
        }
        val existing = windows
        val newlyHeard = (packets - previousPackets).map { it.key }.toSet()
        windows = watchedKeys.associateWith { key ->
            val old = existing[key] ?: return@associateWith WatchWindow(elapsed)
            if (key in newlyHeard) old.copy(lastReceivedElapsed = elapsed) else old
        }
        previousPackets = packets
        return WatchMonitorState(windows)
    }
}
