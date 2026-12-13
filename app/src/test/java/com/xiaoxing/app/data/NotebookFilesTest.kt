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
        val note = requireNotNull(noteFromMessage(content, "小星回复", NoteKind.MEMORY))
        repository.save(listOf(note))

        val saved = NotebookFiles(temp.root) { null }.load().single()

        assertEquals(NoteKind.MEMORY, saved.kind)
        assertEquals("选择偏好", saved.title)
        assertEquals("来源 · 小星回复\n\n$content", saved.body)
        assertNull(noteFromMessage("  \n", "我说", NoteKind.MEMORY))
    }

    @Test fun chatTaskAndIdeaKeepTheFullMessageWithoutAddingSourceTextToThePrompt() {
        val content = "请写一份周报\n本周完成的内容\n下周计划"
        val task = requireNotNull(noteFromMessage(content, "我说", NoteKind.TASK))
        val idea = requireNotNull(noteFromMessage(content, "我说", NoteKind.IDEA))
        assertEquals("请写一份周报", task.title)
        assertEquals(content, task.body)
        assertEquals(content, idea.body)
        assertNull(task.reminderTime())
        assertNotEquals(task.id, idea.id)
    }

    @Test fun aTemplateSubstitutesRepeatedFieldsOnlyOnceAndPreservesLiteralInput() {
        val template = "关于 {{ 主题 }} 的{{格式}}，再次提到 {{主题}}。保留 {{ }}。"
        val values = mapOf("主题" to "价格 $5 和 {{格式}}", "格式" to "表格")
        assertEquals(listOf("主题", "格式"), promptFields(template))
        assertEquals("关于 价格 $5 和 {{格式}} 的表格，再次提到 价格 $5 和 {{格式}}。保留 {{ }}。",
            fillPrompt(template, values))
    }

    @Test fun legacyNotesDefaultToUnpinnedAndTagsPersistAndMatchSearch() {
        val legacy = NotebookFiles(temp.root) {
            """[{"id":"old","kind":"MEMORY","title":"旧记忆","body":"正文","updated":"today","done":false}]"""
        }
        val restoredLegacy = legacy.load().single()
        assertTrue(restoredLegacy.tags.isEmpty())
        assertFalse(restoredLegacy.pinned)

        val tagged = restoredLegacy.copy(tags = parseTags("工作，偏好, 工作"), pinned = true)
        legacy.save(listOf(tagged))
        val restored = NotebookFiles(temp.root) { null }.load().single()

        assertEquals(listOf("工作", "偏好"), restored.tags)
        assertTrue(restored.pinned)
        assertEquals(listOf(restored), searchNotes(listOf(restored), "偏好"))
        assertEquals(listOf(restored), searchNotes(listOf(restored), "工作"))
        assertEquals(listOf("工作", "偏好"), parseTags("工作, 工作，偏好"))
    }

    @Test fun ideasKeepPinsFirstAndRecoverWhenTheSelectedTagDisappears() {
        val pinned = Note(kind = NoteKind.IDEA, title = "模板", updated = "2026-12-10", tags = listOf("AI"), pinned = true)
        val later = Note(kind = NoteKind.IDEA, title = "新想法", updated = "2026-12-11", tags = listOf("ai"))
        val other = Note(kind = NoteKind.IDEA, title = "其他", updated = "2026-12-12", tags = listOf("工作"))
        val notes = listOf(pinned, later, other, note.copy(tags = listOf("私人")))
        val selected = TaggedNotes(notes, NoteKind.IDEA, "ai")
        assertEquals(listOf("AI", "工作"), selected.tags)
        assertEquals(listOf(pinned, later), selected.entries)
        assertEquals(listOf(pinned, other, later), TaggedNotes(notes, NoteKind.IDEA, "已删除").entries)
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
