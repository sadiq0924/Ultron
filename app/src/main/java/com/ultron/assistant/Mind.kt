package com.ultron.assistant

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Saves and reloads the recent conversation of one user, so Ultron remembers it after a restart. */
interface TurnStore {
    fun turns(userId: String): List<Pair<String, String>>
    fun addTurn(userId: String, user: String, reply: String)
    fun clearTurns(userId: String)
}

/**
 * Ultron's long-term memory. Every user has a separate "mind" file (filesDir/minds/<id>.json) holding
 * the facts Ultron learned about them and their last few conversation turns.
 */
class Mind(private val dir: File) : TurnStore {

    companion object {
        const val DEFAULT_ID = "main"
        private const val MAX_FACTS = 80
        private const val MAX_TURNS = 16 // messages (8 back-and-forths)

        /** Stable id for a spoken/typed name: "Rahul Sharma" / "राहुल शर्मा" → "rahul_sharma". */
        fun idFor(name: String): String {
            val n = TextNorm.norm(name).replace(Regex("[^a-z0-9]+"), "_").trim('_')
            return n.ifEmpty { DEFAULT_ID }.take(40)
        }
    }

    private val lock = Any()
    private val cache = HashMap<String, JSONObject>()

    init { dir.mkdirs() }

    private fun file(id: String) = File(dir, "$id.json")

    private fun data(id: String): JSONObject = cache.getOrPut(id) {
        val f = file(id)
        val o = try { if (f.exists()) JSONObject(f.readText()) else null } catch (_: Exception) { null }
        (o ?: JSONObject()).apply {
            if (!has("facts")) put("facts", JSONArray())
            if (!has("turns")) put("turns", JSONArray())
        }
    }

    private fun save(id: String) {
        val f = file(id)
        val tmp = File(dir, "$id.json.tmp")
        tmp.writeText(data(id).toString())
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }

    /** Make sure a mind exists for this user and remember their display name. */
    fun ensure(id: String, name: String) = synchronized(lock) {
        val d = data(id)
        if (name.isNotBlank()) d.put("name", name.trim())
        if (!d.has("created")) d.put("created", System.currentTimeMillis())
        save(id)
    }

    fun nameOf(id: String): String = synchronized(lock) { data(id).optString("name", "") }

    /** All users that have a mind: (id, name). */
    fun users(): List<Pair<String, String>> = synchronized(lock) {
        val ids = (dir.listFiles { f -> f.name.endsWith(".json") }?.map { it.name.removeSuffix(".json") } ?: emptyList())
        ids.map { it to data(it).optString("name", "").ifBlank { if (it == DEFAULT_ID) "Main user" else it } }
            .sortedBy { it.second.lowercase() }
    }

    fun facts(id: String): List<String> = synchronized(lock) {
        val a = data(id).getJSONArray("facts")
        (0 until a.length()).map { a.getJSONObject(it).optString("text") }.filter { it.isNotBlank() }
    }

    /** Adds a fact. Returns false if it was already known. */
    fun remember(id: String, fact: String): Boolean = synchronized(lock) {
        val text = fact.trim().removeSuffix(".").trim()
        if (text.isEmpty()) return false
        val a = data(id).getJSONArray("facts")
        val key = TextNorm.norm(text)
        for (i in 0 until a.length()) if (TextNorm.norm(a.getJSONObject(i).optString("text")) == key) return false
        a.put(JSONObject().put("text", text).put("at", SimpleDateFormat("d MMM yyyy", Locale.ENGLISH).format(Date())))
        while (a.length() > MAX_FACTS) a.remove(0)
        save(id)
        true
    }

    /** Removes every fact that mentions [about]. Returns how many were removed. */
    fun forget(id: String, about: String): Int = synchronized(lock) {
        val q = TextNorm.norm(about)
        if (q.isEmpty()) return 0
        val a = data(id).getJSONArray("facts")
        val keep = JSONArray()
        var removed = 0
        for (i in 0 until a.length()) {
            val f = a.getJSONObject(i)
            if (TextNorm.norm(f.optString("text")).contains(q)) removed++ else keep.put(f)
        }
        if (removed > 0) { data(id).put("facts", keep); save(id) }
        removed
    }

    fun forgetAll(id: String) = synchronized(lock) {
        data(id).put("facts", JSONArray()).put("turns", JSONArray())
        save(id)
    }

    override fun turns(userId: String): List<Pair<String, String>> = synchronized(lock) {
        val a = data(userId).getJSONArray("turns")
        (0 until a.length()).map { a.getJSONObject(it).let { o -> o.optString("role") to o.optString("text") } }
    }

    override fun addTurn(userId: String, user: String, reply: String) = synchronized(lock) {
        val a = data(userId).getJSONArray("turns")
        a.put(JSONObject().put("role", "user").put("text", user.take(600)))
        a.put(JSONObject().put("role", "assistant").put("text", reply.take(600)))
        while (a.length() > MAX_TURNS) a.remove(0)
        save(userId)
    }

    override fun clearTurns(userId: String) = synchronized(lock) {
        data(userId).put("turns", JSONArray())
        save(userId)
    }
}
