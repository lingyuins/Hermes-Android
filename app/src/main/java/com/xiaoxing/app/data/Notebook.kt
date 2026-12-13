package com.xiaoxing.app.data

import android.content.Context
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.UUID

// IDs, not display strings, are the storage and navigation identity.
enum class NoteKind { MEMORY, IDEA, TASK, MESSAGE }
data class Note(val id: String = UUID.randomUUID().toString(), val kind: NoteKind,
    val title: String, val body: String = "", val updated: String = now(), val done: Boolean = false,
    val dueDate: String = "", val dueTime: String = "")

internal fun memoryFromMessage(text: String, source: String): Note? {
    val content = text.trim()
    if (content.isBlank()) return null
    val title = content.lineSequence().firstOrNull { it.isNotBlank() }?.take(48).orEmpty()
        .ifBlank { "来自聊天的记忆" }
    return Note(kind = NoteKind.MEMORY, title = title, body = "来源 · $source\n\n$content")
}

fun tasksOn(notes: List<Note>, day: LocalDate, includeAll: Boolean = false): List<Note> =
    notes.filter { it.kind == NoteKind.TASK && (includeAll || it.dueDate == day.toString()) }
        .sortedWith(compareBy<Note>({ it.done }, { it.dueDate }, { it.dueTime }, { it.updated }))

internal fun Note.reminderTime(): LocalDateTime? {
    if (kind != NoteKind.TASK || done || dueDate.isBlank() || dueTime.isBlank()) return null
    return runCatching { LocalDateTime.of(LocalDate.parse(dueDate), LocalTime.parse(dueTime)) }.getOrNull()
}

internal fun overdueTasks(notes: List<Note>, current: LocalDateTime): List<Note> =
    notes.filter { note ->
        if (note.kind != NoteKind.TASK || note.done || note.dueDate.isBlank()) return@filter false
        val date = runCatching { LocalDate.parse(note.dueDate) }.getOrNull() ?: return@filter false
        date < current.toLocalDate() || (date == current.toLocalDate() &&
            note.dueTime.isNotBlank() && note.reminderTime()?.isBefore(current) == true)
    }.sortedWith(compareBy({ it.dueDate }, { it.dueTime }, { it.updated }))

internal fun Note.postponedDate(current: LocalDateTime): LocalDate {
    val today = current.toLocalDate()
    val date = runCatching { LocalDate.parse(dueDate) }.getOrDefault(today)
    val time = reminderTime()?.toLocalTime()
    return when {
        date >= today -> date.plusDays(1)
        time == null || time > current.toLocalTime() -> today
        else -> today.plusDays(1)
    }
}

fun now(): String = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))

interface NotebookRepository {
    fun load(): List<Note>
    fun save(notes: List<Note>)
}
class LocalNotebook(context: Context) : NotebookRepository {
    private val files = NotebookFiles(context.filesDir) {
        val prefs = context.getSharedPreferences("notebook", Context.MODE_PRIVATE)
        val legacy = File(context.applicationInfo.dataDir, "shared_prefs/notebook.xml")
        prefs.getString("notes", null) ?: run {
            check(!legacy.exists() && !File(legacy.path + ".bak").exists()) { "旧笔记无法读取" }
            null
        }
    }
    override fun load() = files.load()
    override fun save(notes: List<Note>) = files.save(notes)
    fun recover() = files.recover()
    fun hasBackup() = files.backup.isFile
}

/** Never use an empty list as the baseline after a failed read. Keep legacy preferences intact. */
internal class NotebookFiles(private val dir: File, private val legacy: () -> String?) : NotebookRepository {
    private val primary = File(dir, "notes.json")
    val backup = File(dir, "notes.previous.json")
    private var baseline: String? = null
    private companion object { val lock = Any() }

    private fun read(): String = when {
        primary.exists() -> primary.readText()
        backup.exists() -> error("找不到当前笔记，可恢复上一份备份")
        else -> legacy() ?: "[]"
    }

    override fun load(): List<Note> = synchronized(lock) {
        baseline = null
        val raw = read()
        val notes = decode(raw)
        if (!primary.exists() && raw != "[]") replace(primary, raw)
        if (primary.isFile && !backup.exists()) runCatching { replace(backup, raw) }
        baseline = raw
        notes
    }

    override fun save(notes: List<Note>) = synchronized(lock) {
        val previous = checkNotNull(baseline) { "请先成功读取笔记" }
        check(read() == previous) { "笔记内容已变化，请重新读取" }
        val array = JSONArray()
        notes.forEach { array.put(JSONObject().put("id", it.id).put("kind", it.kind.name)
            .put("title", it.title).put("body", it.body).put("updated", it.updated).put("done", it.done)
            .put("dueDate", it.dueDate).put("dueTime", it.dueTime)) }
        val raw = array.toString()
        check(decode(raw) == notes)
        if (primary.exists()) replace(backup, previous)
        replace(primary, raw)
        baseline = raw
        if (!backup.exists()) runCatching { replace(backup, raw) }
        Unit
    }

    fun recover(): List<Note> = synchronized(lock) {
        check(baseline == null)
        val raw = backup.readText()
        val notes = decode(raw)
        if (primary.exists()) {
            val current = primary.readText()
            check(runCatching { decode(current) }.isFailure) { "当前笔记可读取，请重试" }
            primary.copyTo(File(dir, "notes-damaged-${UUID.randomUUID()}.json"))
        }
        replace(primary, raw)
        baseline = raw
        notes
    }

    private fun replace(file: File, raw: String) {
        val tmp = File.createTempFile("notes-", ".tmp", dir)
        try {
            tmp.outputStream().use { it.write(raw.toByteArray()); it.fd.sync() }
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { tmp.delete() }
    }

    private fun decode(raw: String): List<Note> {
        val parser = org.json.JSONTokener(raw)
        val array = parser.nextValue() as JSONArray
        require(parser.nextClean() == '\u0000')
        val ids = mutableSetOf<String>()
        return List(array.length()) { index ->
            val row = array.getJSONObject(index)
            val id = row.get("id") as String
            require(id.isNotBlank() && ids.add(id))
            Note(id, NoteKind.valueOf(row.get("kind") as String), row.get("title") as String,
                row.get("body") as String, row.get("updated") as String, row.get("done") as Boolean,
                row.optString("dueDate", ""), row.optString("dueTime", ""))
        }
    }
}
fun searchNotes(notes: List<Note>, query: String): List<Note> {
    val term = query.trim()
    return if (term.isEmpty()) emptyList() else notes.filter {
        it.title.contains(term, ignoreCase = true) || it.body.contains(term, ignoreCase = true)
    }
}
