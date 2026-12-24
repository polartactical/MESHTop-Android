package org.meshtop.android.ui.screens

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper

/**
 * Latest valid location only, not a movement history. Timestamps are
 * Unix milliseconds from the radio contact or the received advert.
 * A null radioFavorite means the node has not supplied a contact favorite flag.
 */
data class LocatedNodeRecord(
    val key: String,
    val name: String,
    val role: Int,
    val radioFavorite: Boolean?,
    val latitude: Double,
    val longitude: Double,
    val locationAt: Long,
    val source: String
)

data class NodeRemoval(val key: String, val at: Long)

data class NodeSignalSample(
    val key: String,
    val receivedAt: Long,
    val packetId: Long,
    val rssi: Int,
    val snr: Double,
    val flood: Boolean
)

private const val SIGNALS_PER_NODE = 100
private const val SIGNALS_TOTAL = 4096

data class NodeArchiveState(
    val nodes: List<LocatedNodeRecord> = emptyList(),
    val signalHistory: Map<String, List<NodeSignalSample>> = emptyMap(),
    val forgottenAt: Map<String, Long> = emptyMap(),
    val loading: Boolean = true,
    val clearing: Boolean = false,
    val error: String? = null
)

/** Exact full-key adverts only. RSSI/SNR describe the receiving radio's last RF hop. */
internal fun advertSignalSamples(packets: List<HeardPacket>): Set<NodeSignalSample> =
    packets.asSequence().filter { packet ->
        packet.type == 0x04 && packet.key.length == 64 &&
            packet.key.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' } &&
            packet.receivedAt > 0L && packet.snr.isFinite()
    }.map { packet ->
        NodeSignalSample(packet.key.lowercase(), packet.receivedAt, packet.id,
            packet.rssi, packet.snr, packet.flood)
    }.toSet()

internal fun afterForget(key: String, at: Long, forgottenAt: Map<String, Long>): Boolean =
    forgottenAt[key]?.let { at > it } ?: true

internal fun mergeRemovalCutoffs(
    existing: Map<String, Long>, removals: List<NodeRemoval>
): Map<String, Long> {
    val result = existing.toMutableMap()
    removals.forEach { removal ->
        val key = removal.key.trim().lowercase()
        if (key.isNotBlank() && removal.at > (result[key] ?: 0L)) result[key] = removal.at
    }
    return result
}

internal fun validNodeCoordinate(latitude: Double, longitude: Double): Boolean =
    latitude.isFinite() && longitude.isFinite() &&
        latitude in -90.0..90.0 && longitude in -180.0..180.0 &&
        !(latitude == 0.0 && longitude == 0.0)

/** A newer advert may supersede the radio's older contact-table location. */
internal fun prefersIncomingLocation(previous: LocatedNodeRecord, incoming: LocatedNodeRecord): Boolean =
    incoming.locationAt > previous.locationAt ||
        (incoming.locationAt == previous.locationAt &&
            (incoming.source == "Advert" || previous.source != "Advert"))

internal fun mergeLocatedNode(previous: LocatedNodeRecord, incoming: LocatedNodeRecord): LocatedNodeRecord {
    require(previous.key == incoming.key)
    val preferred = if (prefersIncomingLocation(previous, incoming)) incoming else previous
    val fallback = if (preferred === incoming) previous else incoming
    return preferred.copy(
        name = preferred.name.ifBlank { fallback.name },
        role = if (preferred.role in 1..3) preferred.role else fallback.role,
        radioFavorite = incoming.radioFavorite ?: previous.radioFavorite
    )
}

/**
 * One location per normalized public key. Contacts can be old even when the
 * radio is connected, so preserve their actual advert timestamp instead of
 * replacing it with the time of every snapshot poll.
 */
internal fun locatedNodesFromSnapshot(
    snapshot: RadioSnapshot,
    forgottenAt: Map<String, Long> = emptyMap()
): List<LocatedNodeRecord> {
    if (snapshot.stateName != "Connected") return emptyList()
    val contactsByKey = snapshot.contacts.associateBy { it.key.trim().lowercase() }
    val byKey = linkedMapOf<String, LocatedNodeRecord>()

    fun add(record: LocatedNodeRecord) {
        if (!afterForget(record.key, record.locationAt, forgottenAt)) return
        val previous = byKey[record.key]
        byKey[record.key] = if (previous == null) record else mergeLocatedNode(previous, record)
    }

    snapshot.contacts.forEach { contact ->
        val key = contact.key.trim().lowercase()
        if (key.isNotBlank() && contact.hasLocation &&
            validNodeCoordinate(contact.latitude, contact.longitude)
        ) {
            add(LocatedNodeRecord(
                key, contact.name, contact.type, contact.favorite,
                contact.latitude, contact.longitude, contact.lastAdvert.coerceAtLeast(0L), "Contact"
            ))
        }
    }

    snapshot.heardPackets.asSequence().filter { packet ->
        packet.type == 0x04 && packet.hasLocation && packet.key.isNotBlank() &&
            validNodeCoordinate(packet.latitude, packet.longitude)
    }.sortedBy { it.receivedAt }.forEach { packet ->
        val key = packet.key.trim().lowercase()
        val contact = contactsByKey[key]
        add(LocatedNodeRecord(
            key, packet.name.ifBlank { contact?.name.orEmpty() },
            if (packet.role in 1..3) packet.role else contact?.type ?: packet.role,
            contact?.favorite,
            packet.latitude, packet.longitude, packet.receivedAt.coerceAtLeast(0L), "Advert"
        ))
    }
    return byKey.values.sortedBy { it.key }
}

/**
 * Local, application-private SQLite store. Call from Dispatchers.IO only.
 * Helpers are scoped to each transaction/read, so no open handle outlives the
 * ViewModel and no database I/O is performed under the native radio lock.
 */
internal class NodeArchiveStore(context: Context) {
    private val appContext = context.applicationContext

    private class Helper(context: Context) : SQLiteOpenHelper(context, "meshtop_nodes.db", null, 2) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE located_nodes (
                    public_key TEXT PRIMARY KEY NOT NULL,
                    name TEXT NOT NULL,
                    role INTEGER NOT NULL,
                    radio_favorite INTEGER,
                    latitude REAL NOT NULL,
                    longitude REAL NOT NULL,
                    location_at INTEGER NOT NULL,
                    source TEXT NOT NULL
                )
                """.trimIndent()
            )
            createActivityTables(db)
        }

        private fun createActivityTables(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE node_signal_samples (
                    public_key TEXT NOT NULL,
                    received_at INTEGER NOT NULL,
                    packet_id INTEGER NOT NULL,
                    rssi INTEGER NOT NULL,
                    snr REAL NOT NULL,
                    flood INTEGER NOT NULL,
                    PRIMARY KEY (public_key, received_at, packet_id, flood)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX node_signals_time ON node_signal_samples(received_at DESC)")
            db.execSQL(
                """
                CREATE TABLE forgotten_nodes (
                    public_key TEXT PRIMARY KEY NOT NULL,
                    forgotten_at INTEGER NOT NULL
                )
                """.trimIndent()
            )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion == 1 && newVersion == 2) {
                // Keep every PR #18 location, adding history and deletion cutoffs.
                createActivityTables(db)
            } else {
                throw SQLiteException("No node database migration from $oldVersion to $newVersion")
            }
        }
    }

    private fun <T> withHelper(block: (Helper) -> T): T {
        val helper = Helper(appContext)
        try {
            return block(helper)
        } finally {
            helper.close()
        }
    }

    fun load(): NodeArchiveState = withHelper { readArchive(it.readableDatabase) }

    /**
     * Apply confirmed removals before new observations in the same transaction.
     * Old packets still visible in the feed cannot resurrect a forgotten pin.
     */
    fun record(
        observations: List<LocatedNodeRecord>,
        samples: Collection<NodeSignalSample> = emptyList(),
        removals: List<NodeRemoval> = emptyList()
    ): NodeArchiveState = withHelper { helper ->
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val byKey = readRows(db).associateBy { it.key }.toMutableMap()
            val cutoffs = readForgotten(db).toMutableMap()
            val mergedCutoffs = mergeRemovalCutoffs(cutoffs, removals)
            mergedCutoffs.forEach { (key, at) ->
                if (at > (cutoffs[key] ?: 0L)) {
                    val values = ContentValues().apply {
                        put("public_key", key)
                        put("forgotten_at", at)
                    }
                    if (db.insertWithOnConflict("forgotten_nodes", null, values,
                            SQLiteDatabase.CONFLICT_REPLACE) == -1L
                    ) throw SQLiteException("Could not store removal cutoff")
                    // A delayed confirmed removal must suppress only observations
                    // at/before its cutoff, not a newer location already committed.
                    db.delete("located_nodes", "public_key = ? AND location_at <= ?", arrayOf(key, at.toString()))
                    db.delete("node_signal_samples", "public_key = ? AND received_at <= ?",
                        arrayOf(key, at.toString()))
                    if (byKey[key]?.let { it.locationAt <= at } == true) byKey.remove(key)
                    cutoffs[key] = at
                }
            }
            observations.forEach { observation ->
                if (afterForget(observation.key, observation.locationAt, cutoffs)) {
                    val previous = byKey[observation.key]
                    val merged = if (previous == null) observation else mergeLocatedNode(previous, observation)
                    if (merged != previous) {
                        val result = db.insertWithOnConflict(
                            "located_nodes", null, toValues(merged), SQLiteDatabase.CONFLICT_REPLACE
                        )
                        if (result == -1L) throw SQLiteException("Could not store node")
                        byKey[merged.key] = merged
                    }
                }
            }
            val touchedKeys = mutableSetOf<String>()
            samples.forEach { sample ->
                // Only record signal history for nodes with a known saved location.
                if (sample.key in byKey && afterForget(sample.key, sample.receivedAt, cutoffs)) {
                    val values = ContentValues().apply {
                        put("public_key", sample.key)
                        put("received_at", sample.receivedAt)
                        put("packet_id", sample.packetId)
                        put("rssi", sample.rssi)
                        put("snr", sample.snr)
                        put("flood", if (sample.flood) 1 else 0)
                    }
                    db.insertWithOnConflict("node_signal_samples", null, values,
                        SQLiteDatabase.CONFLICT_IGNORE)
                    touchedKeys.add(sample.key)
                }
            }
            // Bounded local diagnostic history; no location history is recorded.
            touchedKeys.forEach { key ->
                db.execSQL(
                    "DELETE FROM node_signal_samples WHERE public_key = ? AND rowid NOT IN " +
                        "(SELECT rowid FROM node_signal_samples WHERE public_key = ? " +
                        "ORDER BY received_at DESC, packet_id DESC, rowid DESC LIMIT $SIGNALS_PER_NODE)",
                    arrayOf(key, key)
                )
            }
            if (touchedKeys.isNotEmpty()) {
                db.execSQL(
                    "DELETE FROM node_signal_samples WHERE rowid NOT IN " +
                        "(SELECT rowid FROM node_signal_samples " +
                        "ORDER BY received_at DESC, packet_id DESC, rowid DESC LIMIT $SIGNALS_TOTAL)"
                )
            }
            // Any post-removal reception without a valid node location has no map activity to show.
            db.execSQL("DELETE FROM node_signal_samples WHERE public_key NOT IN (SELECT public_key FROM located_nodes)")
            val result = readArchive(db)
            db.setTransactionSuccessful()
            result
        } finally {
            db.endTransaction()
        }
    }

    fun forget(removal: NodeRemoval): NodeArchiveState = record(emptyList(), removals = listOf(removal))

    fun clear(): NodeArchiveState = withHelper { helper ->
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            db.delete("located_nodes", null, null)
            db.delete("node_signal_samples", null, null)
            // Keep deletion cutoffs so a previously forgotten node is not resurrected
            // by a historical advert still in the radio's current feed.
            val result = readArchive(db)
            db.setTransactionSuccessful()
            result
        } finally {
            db.endTransaction()
        }
    }

    private fun readArchive(db: SQLiteDatabase): NodeArchiveState = NodeArchiveState(
        nodes = readRows(db),
        signalHistory = readSignals(db).groupBy { it.key },
        forgottenAt = readForgotten(db),
        loading = false
    )

    private fun readForgotten(db: SQLiteDatabase): Map<String, Long> =
        db.query("forgotten_nodes", arrayOf("public_key", "forgotten_at"), null, null, null, null, null)
            .use { cursor ->
                buildMap {
                    while (cursor.moveToNext()) put(cursor.getString(0), cursor.getLong(1))
                }
            }

    private fun readSignals(db: SQLiteDatabase): List<NodeSignalSample> {
        val columns = arrayOf("public_key", "received_at", "packet_id", "rssi", "snr", "flood")
        return db.query("node_signal_samples", columns, null, null, null, null,
            "received_at DESC, packet_id DESC, rowid DESC").use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(NodeSignalSample(cursor.getString(0), cursor.getLong(1),
                        cursor.getLong(2), cursor.getInt(3), cursor.getDouble(4), cursor.getInt(5) != 0))
                }
            }
        }
    }

    private fun readRows(db: SQLiteDatabase): List<LocatedNodeRecord> {
        val columns = arrayOf("public_key", "name", "role", "radio_favorite",
            "latitude", "longitude", "location_at", "source")
        return db.query("located_nodes", columns, null, null, null, null, "public_key ASC").use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val latitude = cursor.getDouble(4)
                    val longitude = cursor.getDouble(5)
                    val key = cursor.getString(0)
                    if (key.isNotBlank() && validNodeCoordinate(latitude, longitude)) {
                        add(LocatedNodeRecord(
                            key, cursor.getString(1), cursor.getInt(2),
                            if (cursor.isNull(3)) null else cursor.getInt(3) != 0,
                            latitude, longitude, cursor.getLong(6), cursor.getString(7)
                        ))
                    }
                }
            }
        }
    }

    private fun toValues(node: LocatedNodeRecord): ContentValues = ContentValues().apply {
        put("public_key", node.key)
        put("name", node.name)
        put("role", node.role)
        if (node.radioFavorite == null) putNull("radio_favorite")
        else put("radio_favorite", if (node.radioFavorite) 1 else 0)
        put("latitude", node.latitude)
        put("longitude", node.longitude)
        put("location_at", node.locationAt)
        put("source", node.source)
    }
}
