package com.vaani.agent.core

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

data class Fact(val id: Long, val text: String, val kind: String, val updated: Long)
data class Note(val id: Long, val text: String, val ts: Long)
data class Msg(val id: Long, val role: String, val text: String, val ts: Long)
data class PlanItem(val id: Long, val day: String, val time: String, val kind: String, val en: String, val te: String, val done: Boolean)

/**
 * Offline text embeddings: hashed word + character n-gram features (works for Telugu, English and Tenglish
 * without any model download). Vectors are L2-normalised, so cosine similarity = dot product.
 */
object Embedder {
    const val DIM = 512

    fun embed(text: String): FloatArray {
        val v = FloatArray(DIM)
        val clean = text.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{M}\\p{N} ]"), " ")
        val words = clean.split(' ').filter { it.isNotBlank() }
        for (w in words) {
            add(v, "w:$w", 1.0f)
            val p = "<$w>"
            for (n in 3..4) for (i in 0..p.length - n) add(v, "c:" + p.substring(i, i + n), 0.35f)
        }
        for (i in 0 until words.size - 1) add(v, "b:${words[i]} ${words[i + 1]}", 0.6f)
        var norm = 0f
        for (x in v) norm += x * x
        norm = sqrt(norm)
        if (norm > 0) for (i in v.indices) v[i] /= norm
        return v
    }

    private fun add(v: FloatArray, feature: String, w: Float) {
        val h = feature.hashCode()
        val idx = abs(h % DIM)
        val sign = if ((h ushr 31) == 0) 1f else -1f
        v[idx] += sign * w
    }

    fun cos(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in a.indices) s += a[i] * b[i]
        return s
    }

    fun toBlob(v: FloatArray): ByteArray {
        val bb = ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (x in v) bb.putFloat(x)
        return bb.array()
    }

    fun fromBlob(b: ByteArray): FloatArray {
        val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(b.size / 4) { bb.getFloat() }
    }
}

/** Everything Vaani remembers, in a local SQLite database with vector search. Nothing leaves the phone. */
class MemoryStore(context: Context) : SQLiteOpenHelper(context, "vaani.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE facts(id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT, kind TEXT, vec BLOB, created INTEGER, updated INTEGER)")
        db.execSQL("CREATE TABLE messages(id INTEGER PRIMARY KEY AUTOINCREMENT, role TEXT, text TEXT, vec BLOB, ts INTEGER)")
        db.execSQL("CREATE TABLE notes(id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT, ts INTEGER)")
        db.execSQL("CREATE TABLE plan(id INTEGER PRIMARY KEY AUTOINCREMENT, day TEXT, time TEXT, kind TEXT, en TEXT, te TEXT, done INTEGER DEFAULT 0)")
        db.execSQL("CREATE TABLE kv(k TEXT PRIMARY KEY, v TEXT)")
        db.execSQL("CREATE INDEX idx_msg_ts ON messages(ts)")
        db.execSQL("CREATE INDEX idx_plan_day ON plan(day)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    // ------------------------------------------------------------ key/value settings
    fun get(k: String, def: String = ""): String =
        readableDatabase.rawQuery("SELECT v FROM kv WHERE k=?", arrayOf(k)).use { if (it.moveToFirst()) it.getString(0) else def }

    fun put(k: String, v: String) {
        writableDatabase.insertWithOnConflict("kv", null, ContentValues().apply { put("k", k); put("v", v) }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getBool(k: String, def: Boolean) = get(k, if (def) "1" else "0") == "1"
    fun putBool(k: String, v: Boolean) = put(k, if (v) "1" else "0")

    // ------------------------------------------------------------ facts (preferences, habits, people, goals)
    /** Adds a fact; if a very similar one exists, it is replaced (keeps memory clean). Returns true if new. */
    @Synchronized
    fun addFact(text: String, kind: String = "fact"): Boolean {
        val t = text.trim().trimEnd('.').replace("\n", " ")
        if (t.length < 3) return false
        val vec = Embedder.embed(t)
        val now = System.currentTimeMillis()
        val db = writableDatabase
        var bestId = -1L
        var best = 0f
        db.rawQuery("SELECT id, vec FROM facts", null).use { c ->
            while (c.moveToNext()) {
                val s = Embedder.cos(vec, Embedder.fromBlob(c.getBlob(1)))
                if (s > best) { best = s; bestId = c.getLong(0) }
            }
        }
        val cv = ContentValues().apply { put("text", t); put("kind", kind); put("vec", Embedder.toBlob(vec)); put("updated", now) }
        return if (best > 0.82f && bestId >= 0) {
            db.update("facts", cv, "id=?", arrayOf(bestId.toString()))
            false
        } else {
            cv.put("created", now)
            db.insert("facts", null, cv)
            true
        }
    }

    fun facts(): List<Fact> = readableDatabase.rawQuery("SELECT id, text, kind, updated FROM facts ORDER BY updated DESC", null).use { c ->
        buildList { while (c.moveToNext()) add(Fact(c.getLong(0), c.getString(1), c.getString(2), c.getLong(3))) }
    }

    fun deleteFact(id: Long) { writableDatabase.delete("facts", "id=?", arrayOf(id.toString())) }
    fun clearFacts() { writableDatabase.delete("facts", null, null) }

    /** Most relevant facts for this message, plus the newest ones, so she always knows the basics. */
    fun relevantFacts(query: String, k: Int = 6): List<String> {
        val q = Embedder.embed(query)
        val scored = mutableListOf<Pair<Float, String>>()
        readableDatabase.rawQuery("SELECT text, vec FROM facts", null).use { c ->
            while (c.moveToNext()) scored += Embedder.cos(q, Embedder.fromBlob(c.getBlob(1))) to c.getString(0)
        }
        val top = scored.sortedByDescending { it.first }.filter { it.first > 0.08f }.take(k).map { it.second }
        val recent = facts().take(4).map { it.text }
        return (top + recent).distinct().take(k + 2)
    }

    // ------------------------------------------------------------ conversation log
    fun addMessage(role: String, text: String): Long {
        val cv = ContentValues().apply {
            put("role", role); put("text", text); put("ts", System.currentTimeMillis())
            put("vec", Embedder.toBlob(Embedder.embed(text)))
        }
        val id = writableDatabase.insert("messages", null, cv)
        if (role == "user") put("last_user_ts", System.currentTimeMillis().toString())
        return id
    }

    fun recentMessages(n: Int): List<Msg> =
        readableDatabase.rawQuery("SELECT id, role, text, ts FROM messages ORDER BY id DESC LIMIT ?", arrayOf(n.toString())).use { c ->
            buildList { while (c.moveToNext()) add(Msg(c.getLong(0), c.getString(1), c.getString(2), c.getLong(3))) }.reversed()
        }

    /** Older moments from past conversations that relate to what he just said. */
    fun recallMoments(query: String, skipNewest: Int = 10, k: Int = 3): List<String> {
        val q = Embedder.embed(query)
        val scored = mutableListOf<Pair<Float, Msg>>()
        val newestId = readableDatabase.rawQuery("SELECT MAX(id) FROM messages", null).use { if (it.moveToFirst()) it.getLong(0) else 0L }
        readableDatabase.rawQuery("SELECT id, role, text, ts, vec FROM messages WHERE role='user' AND id <= ? ORDER BY id DESC LIMIT 3000",
            arrayOf((newestId - skipNewest).toString())).use { c ->
            while (c.moveToNext()) {
                val s = Embedder.cos(q, Embedder.fromBlob(c.getBlob(4)))
                if (s > 0.35f) scored += s to Msg(c.getLong(0), c.getString(1), c.getString(2), c.getLong(3))
            }
        }
        val fmt = SimpleDateFormat("d MMM", Locale.ENGLISH)
        return scored.sortedByDescending { it.first }.take(k).map { "On ${fmt.format(Date(it.second.ts))} he said: \"${it.second.text}\"" }
    }

    fun lastUserTime(): Long = get("last_user_ts", "0").toLongOrNull() ?: 0L
    fun clearMessages() { writableDatabase.delete("messages", null, null) }

    // ------------------------------------------------------------ notes
    fun addNote(text: String) {
        writableDatabase.insert("notes", null, ContentValues().apply { put("text", text.trim()); put("ts", System.currentTimeMillis()) })
    }

    fun notes(): List<Note> = readableDatabase.rawQuery("SELECT id, text, ts FROM notes ORDER BY id DESC", null).use { c ->
        buildList { while (c.moveToNext()) add(Note(c.getLong(0), c.getString(1), c.getLong(2))) }
    }

    fun deleteNote(id: Long) { writableDatabase.delete("notes", "id=?", arrayOf(id.toString())) }
    fun clearNotes() { writableDatabase.delete("notes", null, null) }

    // ------------------------------------------------------------ daily plan
    fun replacePlan(day: String, items: List<PlanItem>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("plan", "day=?", arrayOf(day))
            for (p in items) db.insert("plan", null, ContentValues().apply {
                put("day", day); put("time", p.time); put("kind", p.kind); put("en", p.en); put("te", p.te); put("done", 0)
            })
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun plan(day: String): List<PlanItem> =
        readableDatabase.rawQuery("SELECT id, day, time, kind, en, te, done FROM plan WHERE day=? ORDER BY time", arrayOf(day)).use { c ->
            buildList { while (c.moveToNext()) add(PlanItem(c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4), c.getString(5), c.getInt(6) == 1)) }
        }

    fun markDone(id: Long, done: Boolean) {
        writableDatabase.update("plan", ContentValues().apply { put("done", if (done) 1 else 0) }, "id=?", arrayOf(id.toString()))
    }

    companion object {
        fun today(): String = SimpleDateFormat("yyyy-MM-dd", Locale.ENGLISH).format(Date())
    }
}
