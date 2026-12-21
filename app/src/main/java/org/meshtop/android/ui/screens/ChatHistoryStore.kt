package org.meshtop.android.ui.screens

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Local cache of companion conversations. The radio remains authoritative for live state;
 * this database preserves the transcript on this Android device between app launches.
 */
class ChatHistoryStore(context: Context) : SQLiteOpenHelper(
    context.applicationContext, "meshtop_chat_history.db", null, 1
) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE conversations (
                radio_key TEXT NOT NULL,
                conversation_id TEXT NOT NULL,
                title TEXT NOT NULL,
                is_channel INTEGER NOT NULL,
                unread INTEGER NOT NULL DEFAULT 0,
                last_seen INTEGER NOT NULL,
                PRIMARY KEY (radio_key, conversation_id)
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE messages (
                radio_key TEXT NOT NULL,
                conversation_id TEXT NOT NULL,
                timestamp INTEGER NOT NULL,
                who TEXT NOT NULL,
                body TEXT NOT NULL,
                mine INTEGER NOT NULL,
                status INTEGER NOT NULL,
                hops INTEGER NOT NULL,
                PRIMARY KEY (radio_key, conversation_id, timestamp, who, body)
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX messages_order ON messages(radio_key, conversation_id, timestamp)")
        db.execSQL("CREATE TABLE recent_radio (id INTEGER PRIMARY KEY CHECK(id=1), radio_key TEXT NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun save(radioKey: String, conversations: List<RadioConversation>) {
        if (radioKey.isBlank()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.insertWithOnConflict(
                "recent_radio", null,
                ContentValues().apply { put("id", 1); put("radio_key", radioKey) },
                SQLiteDatabase.CONFLICT_REPLACE
            )
            val now = System.currentTimeMillis()
            conversations.forEach { conversation ->
                db.insertWithOnConflict(
                    "conversations", null,
                    ContentValues().apply {
                        put("radio_key", radioKey)
                        put("conversation_id", conversation.id)
                        put("title", conversation.title)
                        put("is_channel", if (conversation.isChannel) 1 else 0)
                        put("unread", conversation.unread)
                        put("last_seen", now)
                    },
                    SQLiteDatabase.CONFLICT_REPLACE
                )
                conversation.messages.forEach { message ->
                    db.insertWithOnConflict(
                        "messages", null,
                        ContentValues().apply {
                            put("radio_key", radioKey)
                            put("conversation_id", conversation.id)
                            put("timestamp", message.timestamp)
                            put("who", message.who)
                            put("body", message.text)
                            put("mine", if (message.mine) 1 else 0)
                            put("status", message.status)
                            put("hops", message.hops)
                        },
                        SQLiteDatabase.CONFLICT_REPLACE
                    )
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun legacyRadioKeys(): List<String> = readableDatabase.rawQuery(
        "SELECT DISTINCT radio_key FROM conversations ORDER BY radio_key", null
    ).use { rows ->
        buildList { while (rows.moveToNext()) add(rows.getString(0)) }
    }

    fun loadLast(): List<RadioConversation> {
        val db = readableDatabase
        val radioKey = db.rawQuery("SELECT radio_key FROM recent_radio WHERE id=1", null).use { c ->
            if (c.moveToFirst()) c.getString(0) else return emptyList()
        }
        return load(radioKey)
    }

    fun load(radioKey: String): List<RadioConversation> {
        if (radioKey.isBlank()) return emptyList()
        val db = readableDatabase
        val result = mutableListOf<RadioConversation>()
        db.rawQuery(
            "SELECT conversation_id,title,is_channel,unread FROM conversations WHERE radio_key=? ORDER BY is_channel DESC, conversation_id",
            arrayOf(radioKey)
        ).use { conversations ->
            while (conversations.moveToNext()) {
                val id = conversations.getString(0)
                val messages = mutableListOf<RadioMessage>()
                db.rawQuery(
                    "SELECT who,body,timestamp,mine,status,hops FROM messages WHERE radio_key=? AND conversation_id=? ORDER BY timestamp",
                    arrayOf(radioKey, id)
                ).use { rows ->
                    while (rows.moveToNext()) {
                        messages += RadioMessage(
                            who = rows.getString(0),
                            text = rows.getString(1),
                            timestamp = rows.getLong(2),
                            mine = rows.getInt(3) != 0,
                            status = rows.getInt(4),
                            hops = rows.getInt(5)
                        )
                    }
                }
                result += RadioConversation(
                    id = id,
                    title = conversations.getString(1),
                    isChannel = conversations.getInt(2) != 0,
                    unread = conversations.getInt(3),
                    messageCount = messages.size,
                    messages = messages
                )
            }
        }
        return result
    }

    fun closeStore() = close()
}
