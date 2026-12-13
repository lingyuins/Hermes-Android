package com.xiaoxing.app

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.AndroidViewModel
import kotlinx.coroutines.CancellationException
import androidx.lifecycle.viewModelScope
import com.xiaoxing.app.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AppViewModel(application: Application, savedState: SavedStateHandle) : AndroidViewModel(application) {
    // Keep the same draft and completion target across Activity recreation.
    internal val editing = mutableStateOf<Note?>(null)
    internal val detail = mutableStateOf<Note?>(null)
    internal val localDraft = savedState.getMutableStateFlow("localDraft", "")
    internal val saving = mutableStateOf(false)
    private val writes = Mutex()
    private val repository: LocalNotebook = LocalNotebook(application)
    private val preferences = application.getSharedPreferences("settings", 0)
    private val _notes = MutableStateFlow<List<Note>>(emptyList())
    val notes = _notes.asStateFlow()
    val ready = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)
    val theme = MutableStateFlow(preferences.getString("theme", "system") ?: "system")
    val name = MutableStateFlow(preferences.getString("name", "澪雨") ?: "澪雨")
    val hero = MutableStateFlow(preferences.getBoolean("hero", true))
    val readFailed = MutableStateFlow(false)
    val hasBackup = MutableStateFlow(false)
    init { reload() }
    fun reload(recover: Boolean = false) {
        if (recover && !readFailed.value) return
        readFailed.value = false
        ready.value = false
        viewModelScope.launch {
            writes.withLock {
                try {
                    _notes.value = withContext(Dispatchers.IO) {
                        if (recover) repository.recover() else repository.load()
                    }
                    ready.value = true
                } catch (e: Exception) {
                    hasBackup.value = repository.hasBackup()
                    readFailed.value = true
                    if (recover) error.value = "备份恢复失败，已保留原始数据"
                }
            }
        }
    }
    fun saveLocalMessage() {
        val draft = localDraft.value
        if (draft.isBlank()) return
        save(Note(kind = NoteKind.MESSAGE, title = draft.trim())) {
            localDraft.compareAndSet(draft, "")
        }
    }
    fun saveEditor() {
        val original = editing.value ?: return
        if (original.title.isBlank()) return
        save(original.copy(title = original.title.trim(), body = original.body.trim(), updated = now())) {
            if (editing.value == original) editing.value = null
        }
    }
    fun save(note: Note, committed: (() -> Unit)? = null) = update(committed) { list ->
        if (list.any { it.id == note.id }) list.map { if (it.id == note.id) note else it }
        else list + note
    }
    fun delete(id: String) = update({ if (detail.value?.id == id) detail.value = null }) { list ->
        list.filterNot { it.id == id }
    }
    fun saveMessageAsMemory(text: String, source: String): Boolean {
        val note = memoryFromMessage(text, source) ?: return false
        if (!ready.value) {
            error.value = "笔记尚未就绪，内容未保存"
            return false
        }
        save(note)
        return true
    }
    private fun update(committed: (() -> Unit)?, transform: (List<Note>) -> List<Note>) {
        if (!ready.value) {
            error.value = "笔记尚未就绪，内容未保存"
            return
        }
        // Task toggles can queue. Editor, delete and composer submissions are single-flight.
        if (committed != null) {
            if (saving.value) return
            saving.value = true
        }
        viewModelScope.launch {
            try {
                writes.withLock {
                    check(ready.value) { "请先重新读取笔记" }
                    commitNotes(repository, transform(_notes.value)) {
                        _notes.value = it
                        committed?.invoke()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error.value = "保存失败：${e.localizedMessage}"
            } finally {
                if (committed != null) saving.value = false
            }
        }
    }
    fun setTheme(value: String) { theme.value = value; preferences.edit().putString("theme", value).apply() }
    fun setName(value: String) { name.value = value; preferences.edit().putString("name", value).apply() }
    fun hideHero() { hero.value = false; preferences.edit().putBoolean("hero", false).apply() }
}

internal suspend fun commitNotes(repository: NotebookRepository, next: List<Note>, committed: (List<Note>) -> Unit) {
    withContext(Dispatchers.IO) { repository.save(next) }
    committed(next)
}
