package com.xiaoxing.app

import com.xiaoxing.app.data.*
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class NotebookCommitTest {
    @Test fun failedWriteKeepsDraftAndRetryCommitsOnce() {
        var fail = true
        val storage = object : NotebookRepository {
            private var disk = emptyList<Note>()
            override fun load() = disk
            override fun save(notes: List<Note>) {
                if (fail) throw IOException("disk full")
                disk = notes
            }
        }
        for (kind in listOf(NoteKind.MESSAGE, NoteKind.MEMORY, NoteKind.TASK, NoteKind.IDEA)) {
            val note = Note(kind = kind, title = "未保存的内容")
            var draft: Note? = note
            val before = storage.load()
            fun submit() = runBlocking {
                commitNotes(storage, before + note) {
                    assertEquals(it, storage.load())
                    draft = null
                }
            }
            fail = true
            assertThrows(IOException::class.java) { submit() }
            assertEquals(note, draft)
            assertEquals(before, storage.load())
            fail = false
            submit()
            assertNull(draft)
            assertEquals(before + note, storage.load())
        }
    }
}
