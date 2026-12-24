package org.meshtop.android.ui.screens

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray

/**
 * Versioned, identity-keyed store. The previous name-keyed meshtop_chat_history.db
 * is intentionally left untouched: legacy rows cannot prove their radio identity.
 * All calls run on the serialized history IO worker.
 */
internal class PersistentChatStore(context: Context) : SQLiteOpenHelper(
    context.applicationContext, "meshtop_chat_history_v2.db", null, 1
) {
    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE radios (radio_key TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL)")
        db.execSQL("""
            CREATE TABLE conversations (
                radio_key TEXT NOT NULL, history_id TEXT NOT NULL, native_id TEXT NOT NULL,
                title TEXT NOT NULL, is_channel INTEGER NOT NULL, peer_key TEXT NOT NULL,
                draft TEXT NOT NULL, suppressed TEXT NOT NULL,
                PRIMARY KEY(radio_key,history_id),
                FOREIGN KEY(radio_key) REFERENCES radios(radio_key) ON DELETE CASCADE
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE messages (
                radio_key TEXT NOT NULL, history_id TEXT NOT NULL, archive_id TEXT NOT NULL,
                ordinal INTEGER NOT NULL, timestamp INTEGER NOT NULL, who TEXT NOT NULL,
                body TEXT NOT NULL, mine INTEGER NOT NULL, status INTEGER NOT NULL,
                hops INTEGER NOT NULL, heard_count INTEGER NOT NULL, unread INTEGER NOT NULL,
                PRIMARY KEY(radio_key,history_id,archive_id),
                FOREIGN KEY(radio_key,history_id) REFERENCES conversations(radio_key,history_id) ON DELETE CASCADE
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX messages_order ON messages(radio_key,history_id,ordinal)")
        db.execSQL("CREATE TABLE recent_radio (id INTEGER PRIMARY KEY CHECK(id=1), radio_key TEXT NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        error("Unsupported history schema upgrade: $oldVersion to $newVersion")
    }

    fun selectRadio(radioKey: String) {
        require(watchKey(radioKey) == radioKey)
        writableDatabase.insertWithOnConflict("recent_radio", null, ContentValues().apply {
            put("id", 1); put("radio_key", radioKey)
        }, SQLiteDatabase.CONFLICT_REPLACE).also { check(it != -1L) }
    }

    fun loadLast(): RadioChatArchive? {
        val key = readableDatabase.rawQuery("SELECT radio_key FROM recent_radio WHERE id=1", null).use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: return null
        return load(key)
    }

    /** Replace one radio's complete snapshot atomically; clearing a chat cannot leave old rows. */
    fun save(archive: RadioChatArchive, previous: RadioChatArchive?) {
        val key = archive.radioKey
        require(watchKey(key) == key && (previous == null || previous.radioKey == key))
        val db = writableDatabase
        db.beginTransaction()
        try {
            // Do not REPLACE the parent: deleting it could cascade other rows.
            val radio = ContentValues().apply { put("radio_key", key); put("name", archive.radioName) }
            if (db.update("radios", radio, "radio_key=?", arrayOf(key)) == 0)
                db.insertOrThrow("radios", null, radio)
            val prior = previous?.conversations.orEmpty().associateBy { it.historyId }
            val retained = archive.conversations.map { it.historyId }.toSet()
            // The complete archive is authoritative even if the last write
            // acknowledgement was lost during teardown (previous == null).
            val storedIds = db.query("conversations", arrayOf("history_id"),
                "radio_key=?", arrayOf(key), null, null, null).use { rows ->
                buildSet { while (rows.moveToNext()) add(rows.getString(0)) }
            }
            for (removed in storedIds - retained) {
                db.delete("conversations", "radio_key=? AND history_id=?", arrayOf(key, removed))
            }
            for (conversation in archive.conversations) {
                val before = prior[conversation.historyId]
                if (before == conversation) continue
                val metadata = ContentValues().apply {
                    put("radio_key", key); put("history_id", conversation.historyId); put("native_id", conversation.id)
                    put("title", conversation.title); put("is_channel", if (conversation.isChannel) 1 else 0)
                    put("peer_key", conversation.peerKey); put("draft", conversation.draft)
                    put("suppressed", JSONArray().apply { conversation.clearedIds.forEach { put(it) } }.toString())
                }
                val args = arrayOf(key, conversation.historyId)
                if (db.update("conversations", metadata, "radio_key=? AND history_id=?", args) == 0)
                    db.insertOrThrow("conversations", null, metadata)
                if (before?.messages == conversation.messages) continue
                db.delete("messages", "radio_key=? AND history_id=?", args)
                conversation.messages.forEachIndexed { index, message ->
                    db.insertOrThrow("messages", null, ContentValues().apply {
                        put("radio_key", key); put("history_id", conversation.historyId); put("archive_id", message.archiveId)
                        put("ordinal", index); put("timestamp", message.timestamp); put("who", message.who)
                        put("body", message.text); put("mine", if (message.mine) 1 else 0); put("status", message.status)
                        put("hops", message.hops); put("heard_count", message.heardByCount)
                        put("unread", if (message.unread) 1 else 0)
                    })
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun load(key: String): RadioChatArchive {
        require(watchKey(key) == key)
        val db = readableDatabase
        val name = db.rawQuery("SELECT name FROM radios WHERE radio_key=?", arrayOf(key)).use {
            if (it.moveToFirst()) it.getString(0) else ""
        }
        val conversations = mutableListOf<RadioConversation>()
        db.rawQuery("""
            SELECT history_id,native_id,title,is_channel,peer_key,draft,suppressed
            FROM conversations WHERE radio_key=? ORDER BY is_channel DESC,native_id,history_id
        """.trimIndent(), arrayOf(key)).use { rows ->
            while (rows.moveToNext()) {
                val historyId = rows.getString(0)
                val messages = mutableListOf<RadioMessage>()
                db.rawQuery("""
                    SELECT archive_id,timestamp,who,body,mine,status,hops,heard_count,unread
                    FROM messages WHERE radio_key=? AND history_id=? ORDER BY ordinal
                """.trimIndent(), arrayOf(key, historyId)).use { items ->
                    while (items.moveToNext()) messages += restoredMessage(RadioMessage(
                        who = items.getString(2), text = items.getString(3), timestamp = items.getLong(1),
                        mine = items.getInt(4) != 0, status = items.getInt(5), hops = items.getInt(6),
                        heardByCount = items.getInt(7), archiveId = items.getString(0), unread = items.getInt(8) != 0
                    ))
                }
                val suppressed = JSONArray(rows.getString(6))
                val suppressedIds = (maxOf(0, suppressed.length() - MAX_HISTORY_SUPPRESSED) until suppressed.length())
                    .map { suppressed.getString(it) }
                conversations += RadioConversation(
                    id = rows.getString(1), title = rows.getString(2), isChannel = rows.getInt(3) != 0,
                    unread = messages.count { it.unread && !it.mine }, messageCount = messages.size,
                    messages = messages, peerKey = rows.getString(4), historyId = historyId,
                    draft = rows.getString(5), clearedIds = suppressedIds
                )
            }
        }
        return RadioChatArchive(key, name, conversations)
    }

    fun closeStore() = close()
}
