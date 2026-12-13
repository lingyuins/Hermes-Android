package com.xiaoxing.app.data

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NotebookFilesTest {
    @get:Rule val temp = TemporaryFolder()
    private val note = Note(kind = NoteKind.MEMORY, title = "原笔记")

    @Test fun chatReplyCanBeSavedAsMemoryWithItsSource() {
        val repository = NotebookFiles(temp.root) { null }
        repository.load()
        val content = "选择偏好\n\n我喜欢安静的工作空间。"
        val note = requireNotNull(memoryFromMessage(content, "小星回复"))
        repository.save(listOf(note))

        val saved = NotebookFiles(temp.root) { null }.load().single()

        assertEquals(NoteKind.MEMORY, saved.kind)
        assertEquals("选择偏好", saved.title)
        assertEquals("来源 · 小星回复\n\n$content", saved.body)
        assertNull(memoryFromMessage("  \n", "我说"))
    }

    @Test fun datedTasksSurviveRestartAndUndatedTasksRemainAccessible() {
        val repo = NotebookFiles(temp.root) {
            """[{"id":"1","kind":"TASK","title":"旧待办","body":"","updated":"yesterday","done":false}]"""
        }
        val original = repo.load()
        val day = java.time.LocalDate.of(2026, 12, 31)
        val task = Note(kind = NoteKind.TASK, title = "跨年", dueDate = day.toString())
        repo.save(original + task + note)
        val restored = NotebookFiles(temp.root) { null }.load()
        assertEquals(listOf(task), tasksOn(restored, day))
        assertTrue(tasksOn(restored, day.plusDays(1)).isEmpty())
        assertEquals(original + task, tasksOn(restored, day, includeAll = true))
    }

    @Test fun taskReminderTimeSurvivesRestartAndOverdueTasksExcludeCompletedItems() {
        val repo = NotebookFiles(temp.root) { null }
        repo.load()
        val today = java.time.LocalDate.of(2026, 12, 13)
        val overdue = Note(kind = NoteKind.TASK, title = "逾期", dueDate = today.minusDays(1).toString(), dueTime = "09:30")
        val completed = Note(kind = NoteKind.TASK, title = "已完成", dueDate = today.minusDays(2).toString(), done = true)
        repo.save(listOf(overdue, completed))

        val restored = NotebookFiles(temp.root) { null }.load()

        assertEquals("09:30", restored.first { it.id == overdue.id }.dueTime)
        assertEquals(listOf(overdue), overdueTasks(restored, today.atStartOfDay()))
        assertTrue(overdueTasks(restored, today.minusDays(3).atStartOfDay()).isEmpty())
    }

    @Test fun overdueIncludesElapsedTimesTodayAndPostponementKeepsTheNextFutureTime() {
        val current = java.time.LocalDateTime.parse("2026-12-31T10:00:00")
        val early = Note(kind = NoteKind.TASK, title = "早于现在", dueDate = "2026-12-31", dueTime = "09:30")
        val late = early.copy(id = "late", title = "晚于现在", dueTime = "10:30")
        val noTime = early.copy(id = "no-time", title = "今天未设时刻", dueTime = "")
        val yesterday = late.copy(id = "yesterday", dueDate = "2026-12-30")
        val completed = early.copy(id = "completed", done = true)
        val undated = early.copy(id = "legacy", dueDate = "")
        val notes = listOf(early, late, completed, noTime, yesterday, undated)
        assertEquals(listOf(yesterday, early), overdueTasks(notes, current))
        assertEquals("2026-12-31", yesterday.postponedDate(current).toString())
        assertEquals("2027-01-01", early.postponedDate(current).toString())
        assertEquals("2027-01-01", yesterday.copy(dueTime = "09:30").postponedDate(current).toString())
        assertNull(completed.reminderTime())
        assertNull(undated.reminderTime())
        assertNull(noTime.reminderTime())
    }

    @Test fun unreadableLegacyDataNeverPermitsWrite() {
        val repo = NotebookFiles(temp.root) { "[broken" }
        assertThrows(Exception::class.java) { repo.load() }
        assertThrows(IllegalStateException::class.java) { repo.save(listOf(note)) }
        assertFalse(File(temp.root, "notes.json").exists())
    }

    @Test fun migrationCanRecoverBeforeFirstEdit() {
        val raw = """[{"id":"1","kind":"IDEA","title":"旧笔记","body":"","updated":"yesterday","done":false}]"""
        val repo = NotebookFiles(temp.root) { raw }
        val notes = repo.load()
        assertEquals("旧笔记", notes.single().title)
        assertTrue(File(temp.root, "notes.json").delete())
        assertThrows(IllegalStateException::class.java) { repo.load() }
        assertEquals(notes, repo.recover())
    }

    @Test fun backupRecoveryPreservesOriginalAndBlocksStaleSaves() {
        val repo = NotebookFiles(temp.root) { null }
        repo.load()
        repo.save(listOf(note))
        val second = NotebookFiles(temp.root) { null }
        second.load()
        repo.save(emptyList())
        assertThrows(IllegalStateException::class.java) { second.save(listOf(note)) }
        val current = File(temp.root, "notes.json")
        current.writeText("[] trailing")
        assertThrows(Exception::class.java) { repo.load() }
        assertThrows(IllegalStateException::class.java) { repo.save(emptyList()) }
        assertEquals(listOf(note), repo.recover())
        assertEquals(listOf(note), repo.load())
        assertEquals("[] trailing", temp.root.listFiles()!!.single { it.name.startsWith("notes-damaged-") }.readText())
    }
}
