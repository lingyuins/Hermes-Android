package com.xiaoxing.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.xiaoxing.app.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AppViewModel(application: Application) : AndroidViewModel(application) {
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
    fun save(note: Note) = update { list ->
        if (list.any { it.id == note.id }) list.map { if (it.id == note.id) note else it }
        else list + note
    }
    fun delete(id: String) = update { list -> list.filterNot { it.id == id } }
    private fun update(transform: (List<Note>) -> List<Note>) {
        if (!ready.value) return
        viewModelScope.launch {
            writes.withLock {
                val next = transform(_notes.value)
                try {
                    withContext(Dispatchers.IO) { repository.save(next) }
                    _notes.value = next
                } catch (e: Exception) { error.value = "保存失败：${e.localizedMessage}" }
            }
        }
    }
    fun setTheme(value: String) { theme.value = value; preferences.edit().putString("theme", value).apply() }
    fun setName(value: String) { name.value = value; preferences.edit().putString("name", value).apply() }
    fun hideHero() { hero.value = false; preferences.edit().putBoolean("hero", false).apply() }
}
