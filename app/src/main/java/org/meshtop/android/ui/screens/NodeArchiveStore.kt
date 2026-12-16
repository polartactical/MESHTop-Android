package org.meshtop.android.ui.screens

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper

/**
 * Latest valid location only, not a movement or signal history. Timestamps are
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

data class NodeArchiveState(
    val nodes: List<LocatedNodeRecord> = emptyList(),
    val loading: Boolean = true,
    val clearing: Boolean = false,
    val error: String? = null
)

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
internal fun locatedNodesFromSnapshot(snapshot: RadioSnapshot): List<LocatedNodeRecord> {
    if (snapshot.stateName != "Connected") return emptyList()
    val contactsByKey = snapshot.contacts.associateBy { it.key.trim().lowercase() }
    val byKey = linkedMapOf<String, LocatedNodeRecord>()

    fun add(record: LocatedNodeRecord) {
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

    private class Helper(context: Context) : SQLiteOpenHelper(context, "meshtop_nodes.db", null, 1) {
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
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            // Do not silently discard stored nodes on a future schema change.
            throw SQLiteException("No node database migration from $oldVersion to $newVersion")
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

    fun load(): List<LocatedNodeRecord> = withHelper { readRows(it.readableDatabase) }

    /** Merge in a single transaction, consulting DB rows so a stale snapshot cannot regress them. */
    fun record(observations: List<LocatedNodeRecord>): List<LocatedNodeRecord> = withHelper { helper ->
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val byKey = readRows(db).associateBy { it.key }.toMutableMap()
            observations.forEach { observation ->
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
            db.setTransactionSuccessful()
            byKey.values.sortedBy { it.key }
        } finally {
            db.endTransaction()
        }
    }

    fun clear() = withHelper { helper ->
        helper.writableDatabase.delete("located_nodes", null, null)
        Unit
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
