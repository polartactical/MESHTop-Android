package org.meshtop.android.ui.screens

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import java.io.Writer

internal const val TRAFFIC_ARCHIVE_LIMIT = 50_000
internal const val DEFAULT_TRAFFIC_RETENTION_DAYS = 7
internal val TRAFFIC_RETENTION_CHOICES = listOf(1, 7, 30)
private const val DAY_MS = 86_400_000L

internal enum class SavedTrafficPeriod(val label: String, val durationMs: Long) {
    FIVE_MINUTES("5 min", 300_000L),
    FIFTEEN_MINUTES("15 min", 900_000L),
    ONE_HOUR("1 hour", 3_600_000L),
    ONE_DAY("24 hours", DAY_MS),
    SEVEN_DAYS("7 days", 7 * DAY_MS),
    THIRTY_DAYS("30 days", 30 * DAY_MS)
}

internal data class SavedReception(val linkId: String, val observation: TrafficObservation)

internal data class SavedTrafficWindow(
    val period: SavedTrafficPeriod,
    val summary: TrafficWindow,
    val rows: List<SavedReception>,
    val links: Int
)

internal data class TrafficArchiveInfo(
    val retentionDays: Int = DEFAULT_TRAFFIC_RETENTION_DAYS,
    val records: Int = 0,
    val oldestAt: Long? = null,
    val newestAt: Long? = null
)

/** Random per-ViewModel run ID + native link number; neither identifies a radio. */
internal fun archiveLinkId(runId: String, session: Long): String = "$runId:$session"

internal fun savedTrafficWindow(rows: List<SavedReception>, period: SavedTrafficPeriod, now: Long): SavedTrafficWindow {
    val start = now - period.durationMs
    val within = rows.filter { it.observation.receivedAt in start..now }
    return SavedTrafficWindow(period, summarizeObservations(within.map { it.observation }, start, now),
        within, within.map { it.linkId }.toSet().size)
}

/** Private app database, owned exclusively by the archive IO worker. */
internal class TrafficArchiveStore(context: Context) :
    SQLiteOpenHelper(context, "traffic_archive.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE traffic (
                row_id INTEGER PRIMARY KEY AUTOINCREMENT,
                link_id TEXT NOT NULL,
                sequence INTEGER NOT NULL,
                received_at INTEGER NOT NULL,
                packet_type INTEGER NOT NULL,
                flood INTEGER NOT NULL,
                flood_hops INTEGER NOT NULL,
                rssi INTEGER NOT NULL,
                snr REAL,
                UNIQUE(link_id, sequence)
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX traffic_time_idx ON traffic(received_at, row_id)")
        db.execSQL("CREATE TABLE settings (id INTEGER PRIMARY KEY CHECK(id = 1), retention_days INTEGER NOT NULL)")
        db.execSQL("INSERT INTO settings(id, retention_days) VALUES(1, $DEFAULT_TRAFFIC_RETENTION_DAYS)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        throw SQLiteException("No migration from traffic archive version $oldVersion to $newVersion")
    }

    private fun retention(db: SQLiteDatabase): Int =
        db.rawQuery("SELECT retention_days FROM settings WHERE id = 1", null).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0).takeIf { it in TRAFFIC_RETENTION_CHOICES }
                ?: DEFAULT_TRAFFIC_RETENTION_DAYS
            else DEFAULT_TRAFFIC_RETENTION_DAYS
        }

    private fun prune(db: SQLiteDatabase, days: Int, now: Long) {
        db.delete("traffic", "received_at < ?", arrayOf((now - days * DAY_MS).toString()))
        // Age alone does not bound storage on a busy network. Keep the newest
        // records by receive time, tie-breaking by insertion order.
        val count = db.rawQuery("SELECT COUNT(*) FROM traffic", null).use { cursor ->
            cursor.moveToFirst()
            cursor.getLong(0)
        }
        val excess = count - TRAFFIC_ARCHIVE_LIMIT
        if (excess > 0L) {
            db.execSQL("DELETE FROM traffic WHERE row_id IN (SELECT row_id FROM traffic ORDER BY received_at ASC, row_id ASC LIMIT ?)",
                arrayOf<Any>(excess))
        }
    }

    private inline fun transaction(block: (SQLiteDatabase) -> Unit) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            block(db)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun append(linkId: String, samples: List<TrafficObservation>, now: Long) {
        transaction { db ->
            for (sample in samples) {
                val values = ContentValues().apply {
                    put("link_id", linkId)
                    put("sequence", sample.sequence)
                    put("received_at", sample.receivedAt)
                    put("packet_type", sample.type)
                    put("flood", if (sample.flood) 1 else 0)
                    put("flood_hops", sample.floodHops)
                    put("rssi", sample.rssi)
                    if (sample.snr.isFinite()) put("snr", sample.snr) else putNull("snr")
                }
                db.insertWithOnConflict("traffic", null, values, SQLiteDatabase.CONFLICT_IGNORE)
            }
            prune(db, retention(db), now)
        }
    }

    fun maintain(now: Long) = transaction { db -> prune(db, retention(db), now) }

    fun setRetention(days: Int, now: Long) {
        require(days in TRAFFIC_RETENTION_CHOICES)
        transaction { db ->
            db.execSQL("UPDATE settings SET retention_days = ? WHERE id = 1", arrayOf<Any>(days))
            prune(db, days, now)
        }
    }

    fun clear() = transaction { db ->
        db.delete("traffic", null, null)
    }

    fun info(): TrafficArchiveInfo {
        val db = readableDatabase
        return db.rawQuery("SELECT COUNT(*), MIN(received_at), MAX(received_at) FROM traffic", null).use { cursor ->
            cursor.moveToFirst()
            TrafficArchiveInfo(retention(db), cursor.getInt(0),
                if (cursor.isNull(1)) null else cursor.getLong(1),
                if (cursor.isNull(2)) null else cursor.getLong(2))
        }
    }

    fun loadWindow(period: SavedTrafficPeriod, now: Long): SavedTrafficWindow {
        val rows = mutableListOf<SavedReception>()
        readableDatabase.rawQuery("""
            SELECT link_id, sequence, received_at, packet_type, flood, flood_hops, rssi, snr
            FROM traffic WHERE received_at >= ? AND received_at <= ?
            ORDER BY received_at ASC, row_id ASC
        """.trimIndent(), arrayOf((now - period.durationMs).toString(), now.toString())).use { cursor ->
            while (cursor.moveToNext()) {
                rows.add(SavedReception(cursor.getString(0), TrafficObservation(
                    cursor.getLong(1), cursor.getLong(2), cursor.getInt(3), cursor.getInt(4) != 0,
                    cursor.getInt(5), cursor.getInt(6), if (cursor.isNull(7)) Double.NaN else cursor.getDouble(7)
                )))
            }
        }
        return savedTrafficWindow(rows, period, now)
    }
}

/** Uses immutable rows from the displayed query, not a second moving query. */
internal fun writeSavedTrafficCsv(out: Writer, window: SavedTrafficWindow) {
    out.write("archive_link,reception_sequence,received_at_epoch_ms,packet_type,route,reported_flood_hops,rssi_dbm,snr_db\n")
    window.rows.forEach { row ->
        val e = row.observation
        out.write(buildString {
            append(row.linkId).append(',').append(e.sequence).append(',').append(e.receivedAt).append(',')
            append(e.type).append(',').append(if (e.flood) "flood" else "direct").append(',')
            if (e.flood) append(e.floodHops)
            append(',').append(e.rssi).append(',')
            if (e.snr.isFinite()) append(e.snr)
            append('\n')
        })
    }
}
