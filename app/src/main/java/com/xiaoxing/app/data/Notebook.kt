package com.xiaoxing.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

// IDs, not display strings, are the storage and navigation identity.
enum class NoteKind { MEMORY, IDEA, TASK, MESSAGE }
data class Note(val id: String = UUID.randomUUID().toString(), val kind: NoteKind,
    val title: String, val body: String = "", val updated: String = now(), val done: Boolean = false)
fun now(): String = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))

interface NotebookRepository {
    fun load(): List<Note>
    fun save(notes: List<Note>)
}
class LocalNotebook(context: Context) : NotebookRepository {
    private val prefs = context.getSharedPreferences("notebook", Context.MODE_PRIVATE)
    override fun load(): List<Note> {
        val raw = prefs.getString("notes", null) ?: return emptyList()
        val array = JSONArray(raw)
        return List(array.length()) { index -> array.getJSONObject(index).let {
            Note(it.getString("id"), NoteKind.valueOf(it.getString("kind")), it.getString("title"),
                it.getString("body"), it.getString("updated"), it.getBoolean("done"))
        } }
    }
    override fun save(notes: List<Note>) {
        val array = JSONArray()
        notes.forEach { array.put(JSONObject().put("id", it.id).put("kind", it.kind.name)
            .put("title", it.title).put("body", it.body).put("updated", it.updated).put("done", it.done)) }
        check(prefs.edit().putString("notes", array.toString()).commit()) { "本地保存失败，请检查存储空间" }
    }
}
fun searchNotes(notes: List<Note>, query: String): List<Note> {
    val term = query.trim()
    return if (term.isEmpty()) emptyList() else notes.filter {
        it.title.contains(term, ignoreCase = true) || it.body.contains(term, ignoreCase = true)
    }
}
