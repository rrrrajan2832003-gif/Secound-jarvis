package com.example.memory

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

private const val MEMORY_PREFS = "jarvis_local_memory_prefs"
private const val KEY_SAVED_MEMORIES = "saved_memories_json"
private const val KEY_RECENT_TURNS = "recent_turns_json"
private const val MAX_PERSISTED_TURNS = 10

data class SavedMemory(
    val id: String,
    val fact: String,
    val createdAtMillis: Long
)

data class PersistedTurn(
    val speaker: String,
    val text: String,
    val timestampMillis: Long
)

/**
 * Lightweight offline local memory and recent-context store backed by SharedPreferences.
 * Persists user facts, preferences, notes, and the last 10 conversation turns across restarts.
 */
class JarvisMemoryStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(MEMORY_PREFS, Context.MODE_PRIVATE)
    private val lock = Any()

    fun getAllMemories(): List<SavedMemory> = synchronized(lock) {
        val raw = prefs.getString(KEY_SAVED_MEMORIES, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id").ifBlank { UUID.randomUUID().toString() }
                    val fact = obj.optString("fact").trim()
                    val created = obj.optLong("createdAtMillis", System.currentTimeMillis())
                    if (fact.isNotBlank()) {
                        add(SavedMemory(id = id, fact = fact, createdAtMillis = created))
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    fun saveMemory(fact: String): SavedMemory? = synchronized(lock) {
        val clean = fact.trim()
        if (clean.isBlank()) return null

        val current = getAllMemories().toMutableList()
        val existingIdx = current.indexOfFirst { it.fact.equals(clean, ignoreCase = true) }
        val entry = SavedMemory(
            id = if (existingIdx >= 0) current[existingIdx].id else UUID.randomUUID().toString(),
            fact = clean,
            createdAtMillis = System.currentTimeMillis()
        )
        if (existingIdx >= 0) {
            current.removeAt(existingIdx)
        }
        current.add(0, entry)
        persistMemories(current)
        return entry
    }

    fun deleteMemoryByKeyword(keyword: String): List<SavedMemory> = synchronized(lock) {
        val needle = keyword.trim().lowercase()
        if (needle.isBlank()) return emptyList()

        val current = getAllMemories()
        val removed = current.filter { it.fact.lowercase().contains(needle) }
        if (removed.isNotEmpty()) {
            persistMemories(current.filterNot { it.fact.lowercase().contains(needle) })
        }
        return removed
    }

    fun deleteMemoryById(id: String): Boolean = synchronized(lock) {
        val current = getAllMemories()
        val filtered = current.filterNot { it.id == id }
        if (filtered.size == current.size) return false
        persistMemories(filtered)
        return true
    }

    fun clearAllMemories() = synchronized(lock) {
        prefs.edit().remove(KEY_SAVED_MEMORIES).apply()
    }

    fun getRecentTurns(limit: Int = MAX_PERSISTED_TURNS): List<PersistedTurn> = synchronized(lock) {
        val raw = prefs.getString(KEY_RECENT_TURNS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val all = buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val speaker = obj.optString("speaker").trim()
                    val text = obj.optString("text").trim()
                    val ts = obj.optLong("timestampMillis", 0L)
                    if (speaker.isNotBlank() && text.isNotBlank()) {
                        add(PersistedTurn(speaker = speaker, text = text, timestampMillis = ts))
                    }
                }
            }
            all.takeLast(limit.coerceAtLeast(1))
        }.getOrDefault(emptyList())
    }

    fun appendTurn(speaker: String, text: String) = synchronized(lock) {
        val cleanText = text.trim()
        if (cleanText.isBlank()) return
        val current = getRecentTurns(MAX_PERSISTED_TURNS).toMutableList()
        val last = current.lastOrNull()
        if (last != null && last.speaker == speaker && last.text == cleanText) {
            return
        }
        current.add(
            PersistedTurn(
                speaker = speaker,
                text = cleanText,
                timestampMillis = System.currentTimeMillis()
            )
        )
        val trimmed = current.takeLast(MAX_PERSISTED_TURNS)
        val arr = JSONArray()
        trimmed.forEach { turn ->
            arr.put(
                JSONObject().apply {
                    put("speaker", turn.speaker)
                    put("text", turn.text)
                    put("timestampMillis", turn.timestampMillis)
                }
            )
        }
        prefs.edit().putString(KEY_RECENT_TURNS, arr.toString()).apply()
    }

    private fun persistMemories(memories: List<SavedMemory>) {
        val arr = JSONArray()
        memories.forEach { item ->
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("fact", item.fact)
                    put("createdAtMillis", item.createdAtMillis)
                }
            )
        }
        prefs.edit().putString(KEY_SAVED_MEMORIES, arr.toString()).apply()
    }
}
