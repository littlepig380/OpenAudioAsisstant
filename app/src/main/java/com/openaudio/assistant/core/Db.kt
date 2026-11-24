package com.openaudio.assistant.core

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * 本地数据库：多人档案（profiles）+ 对话记录（messages）+ 长期记忆（memories）。
 * 全部数据仅存于本机，不上传。
 */
class Db private constructor(ctx: Context) : SQLiteOpenHelper(ctx, "openaudio.db", null, 1) {

    data class Profile(val id: Long, val name: String, val createdAt: Long)
    data class ChatMessage(val id: Long, val profileId: Long, val role: String, val content: String, val ts: Long)
    data class MemoryItem(val id: Long, val profileId: Long, val content: String, val source: String, val ts: Long)

    companion object {
        @Volatile private var inst: Db? = null

        fun get(ctx: Context): Db =
            inst ?: synchronized(this) {
                inst ?: Db(ctx.applicationContext).also { inst = it }
            }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE profiles (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                created_at INTEGER NOT NULL
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE messages (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                profile_id INTEGER NOT NULL,
                role TEXT NOT NULL,
                content TEXT NOT NULL,
                ts INTEGER NOT NULL
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE memories (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                profile_id INTEGER NOT NULL,
                content TEXT NOT NULL,
                source TEXT NOT NULL DEFAULT 'auto',
                ts INTEGER NOT NULL
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX idx_messages_profile ON messages(profile_id, ts)")
        db.execSQL("CREATE INDEX idx_memories_profile ON memories(profile_id, ts)")
        // 默认档案
        db.execSQL("INSERT INTO profiles(name, created_at) VALUES ('我', ${System.currentTimeMillis()})")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // v1 → 后续版本迁移
    }

    /** 触发建库（App 启动时调用） */
    fun warmUp() {
        readableDatabase
    }

    // ---------- 档案 ----------
    fun listProfiles(): List<Profile> {
        val list = ArrayList<Profile>()
        readableDatabase.query("profiles", null, null, null, null, null, "id ASC").use { c ->
            while (c.moveToNext()) {
                list.add(Profile(c.getLong(0), c.getString(1), c.getLong(2)))
            }
        }
        return list
    }

    fun addProfile(name: String): Long {
        val cv = ContentValues().apply {
            put("name", name)
            put("created_at", System.currentTimeMillis())
        }
        return writableDatabase.insert("profiles", null, cv)
    }

    fun renameProfile(id: Long, name: String) {
        writableDatabase.execSQL("UPDATE profiles SET name=? WHERE id=?", arrayOf(name, id))
    }

    fun deleteProfile(id: Long) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("DELETE FROM messages WHERE profile_id=?", arrayOf(id))
            db.execSQL("DELETE FROM memories WHERE profile_id=?", arrayOf(id))
            db.execSQL("DELETE FROM profiles WHERE id=?", arrayOf(id))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun getProfile(id: Long): Profile? {
        readableDatabase.query("profiles", null, "id=?", arrayOf(id.toString()), null, null, null).use { c ->
            if (c.moveToFirst()) return Profile(c.getLong(0), c.getString(1), c.getLong(2))
        }
        return null
    }

    // ---------- 对话 ----------
    fun addMessage(profileId: Long, role: String, content: String): Long {
        val cv = ContentValues().apply {
            put("profile_id", profileId)
            put("role", role)
            put("content", content)
            put("ts", System.currentTimeMillis())
        }
        return writableDatabase.insert("messages", null, cv)
    }

    /** 最近 N 条（时间正序返回） */
    fun recentMessages(profileId: Long, limit: Int): List<ChatMessage> {
        val list = ArrayList<ChatMessage>()
        readableDatabase.query(
            "messages", null, "profile_id=?", arrayOf(profileId.toString()),
            null, null, "ts DESC", limit.toString()
        ).use { c ->
            while (c.moveToNext()) {
                list.add(ChatMessage(c.getLong(0), c.getLong(1), c.getString(2), c.getString(3), c.getLong(4)))
            }
        }
        list.reverse()
        return list
    }

    fun clearMessages(profileId: Long) {
        writableDatabase.execSQL("DELETE FROM messages WHERE profile_id=?", arrayOf(profileId))
    }

    // ---------- 记忆 ----------
    fun addMemory(profileId: Long, content: String, source: String = "auto"): Long {
        val cv = ContentValues().apply {
            put("profile_id", profileId)
            put("content", content)
            put("source", source)
            put("ts", System.currentTimeMillis())
        }
        return writableDatabase.insert("memories", null, cv)
    }

    fun listMemories(profileId: Long): List<MemoryItem> {
        val list = ArrayList<MemoryItem>()
        readableDatabase.query(
            "memories", null, "profile_id=?", arrayOf(profileId.toString()),
            null, null, "ts DESC"
        ).use { c ->
            while (c.moveToNext()) {
                list.add(MemoryItem(c.getLong(0), c.getLong(1), c.getString(2), c.getString(3), c.getLong(4)))
            }
        }
        return list
    }

    fun deleteMemory(id: Long) {
        writableDatabase.execSQL("DELETE FROM memories WHERE id=?", arrayOf(id))
    }

    /** 编辑记忆条目（内容 + 类型），保留原时间戳 */
    fun updateMemory(id: Long, content: String, source: String) {
        writableDatabase.execSQL(
            "UPDATE memories SET content=?, source=? WHERE id=?",
            arrayOf(content, source, id)
        )
    }
}
