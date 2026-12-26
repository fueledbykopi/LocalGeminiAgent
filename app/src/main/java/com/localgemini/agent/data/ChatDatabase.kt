package com.localgemini.agent.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class ChatSession(
    val id: Long,
    val title: String,
    val updatedAt: Long
)

data class ChatMessage(
    val id: Long = 0L,
    val sessionId: Long,
    val role: String, // "user", "assistant", "system"
    val content: String,
    val reasoningText: String = "",
    val agentStepsJson: String = "",
    val imagePath: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

/**
 * Lightweight native SQLite storage (no Room/KSP overhead, minimal RAM).
 */
class ChatDatabase(context: Context) : SQLiteOpenHelper(context, "local_gemini.db", null, 2) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE sessions (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                title TEXT NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE messages (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                session_id INTEGER NOT NULL,
                role TEXT NOT NULL,
                content TEXT NOT NULL,
                reasoning_text TEXT NOT NULL DEFAULT '',
                agent_steps TEXT NOT NULL DEFAULT '',
                image_path TEXT NOT NULL DEFAULT '',
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_msg_session ON messages(session_id)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            try {
                db.execSQL("ALTER TABLE messages ADD COLUMN reasoning_text TEXT NOT NULL DEFAULT ''")
            } catch (_: Exception) {
                // Column already exists
            }
        }
    }

    fun createSession(title: String = "Chat Baru"): Long {
        val cv = ContentValues().apply {
            put("title", title)
            put("updated_at", System.currentTimeMillis())
        }
        return writableDatabase.insert("sessions", null, cv)
    }

    fun listSessions(): List<ChatSession> {
        val list = mutableListOf<ChatSession>()
        readableDatabase.rawQuery(
            "SELECT id, title, updated_at FROM sessions ORDER BY updated_at DESC LIMIT 50",
            null
        ).use { c ->
            while (c.moveToNext()) {
                list += ChatSession(c.getLong(0), c.getString(1), c.getLong(2))
            }
        }
        return list
    }

    fun updateSessionTitle(sessionId: Long, title: String) {
        val cv = ContentValues().apply {
            put("title", title.take(48))
            put("updated_at", System.currentTimeMillis())
        }
        writableDatabase.update("sessions", cv, "id = ?", arrayOf(sessionId.toString()))
    }

    fun deleteSession(sessionId: Long) {
        writableDatabase.delete("messages", "session_id = ?", arrayOf(sessionId.toString()))
        writableDatabase.delete("sessions", "id = ?", arrayOf(sessionId.toString()))
    }

    fun insertMessage(msg: ChatMessage): Long {
        val cv = ContentValues().apply {
            put("session_id", msg.sessionId)
            put("role", msg.role)
            put("content", msg.content)
            put("reasoning_text", msg.reasoningText)
            put("agent_steps", msg.agentStepsJson)
            put("image_path", msg.imagePath)
            put("created_at", msg.createdAt)
        }
        val id = writableDatabase.insert("messages", null, cv)
        writableDatabase.execSQL(
            "UPDATE sessions SET updated_at = ? WHERE id = ?",
            arrayOf(System.currentTimeMillis(), msg.sessionId)
        )
        return id
    }

    fun updateMessage(
        id: Long,
        content: String,
        reasoningText: String,
        agentStepsJson: String,
        imagePath: String
    ) {
        val cv = ContentValues().apply {
            put("content", content)
            put("reasoning_text", reasoningText)
            put("agent_steps", agentStepsJson)
            put("image_path", imagePath)
        }
        writableDatabase.update("messages", cv, "id = ?", arrayOf(id.toString()))
    }

    fun getMessages(sessionId: Long): List<ChatMessage> {
        val list = mutableListOf<ChatMessage>()
        readableDatabase.rawQuery(
            "SELECT id, session_id, role, content, reasoning_text, agent_steps, image_path, created_at FROM messages WHERE session_id = ? ORDER BY id ASC",
            arrayOf(sessionId.toString())
        ).use { c ->
            while (c.moveToNext()) {
                list += ChatMessage(
                    id = c.getLong(0),
                    sessionId = c.getLong(1),
                    role = c.getString(2),
                    content = c.getString(3),
                    reasoningText = c.getString(4),
                    agentStepsJson = c.getString(5),
                    imagePath = c.getString(6),
                    createdAt = c.getLong(7)
                )
            }
        }
        return list
    }
}
