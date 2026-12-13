package com.xiaoxing.app.hermes

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.Base64

class ChatHistoryStoreTest {
    private val roots = mutableListOf<File>()

    @After
    fun cleanup() {
        roots.forEach { it.deleteRecursively() }
    }

    private fun root(): File = Files.createTempDirectory("chat-history").toFile().also { roots += it }

    private fun row(id: String, body: String = "body-$id", title: String = "title-$id",
        enabled: Boolean = false) = RemoteRow(id, title, body, enabled)

    private fun files(root: File): List<File> = root.walkTopDown().filter { it.isFile }.toList()

    @Test
    fun savedHistorySurvivesStoreRecreation() {
        val root = root()
        val scope = ChatScope("env-1")
        val messages = listOf(row("m1"), row("m2", body = "hello", title = "assistant", enabled = true))
        ChatHistoryStore(root).save(scope, "session-1", messages)
        assertEquals(messages, ChatHistoryStore(root).load(scope, "session-1"))
    }

    @Test
    fun sameSessionIdIsIsolatedByEnvironmentAndProfile() {
        val root = root()
        val store = ChatHistoryStore(root)
        store.save(ChatScope("env-a"), "shared", listOf(row("from-a")))
        store.save(ChatScope("env-b"), "shared", listOf(row("from-b")))
        store.save(ChatScope("env-a", "work"), "shared", listOf(row("from-work")))
        store.save(ChatScope("env-a", "a/b"), "c", listOf(row("profile-boundary")))
        store.save(ChatScope("env-a", "a"), "b/c", listOf(row("session-boundary")))

        assertEquals(listOf(row("from-a")), store.load(ChatScope("env-a"), "shared"))
        assertEquals(listOf(row("from-b")), store.load(ChatScope("env-b"), "shared"))
        assertEquals(listOf(row("from-work")), store.load(ChatScope("env-a", "work"), "shared"))
        assertEquals(listOf(row("profile-boundary")), store.load(ChatScope("env-a", "a/b"), "c"))
        assertEquals(listOf(row("session-boundary")), store.load(ChatScope("env-a", "a"), "b/c"))
        assertEquals(emptyList<RemoteRow>(), store.load(ChatScope("env-a", "other"), "shared"))
    }

    @Test
    fun searchFindsOnlyCachedMessagesInTheRequestedEnvironmentAndProfile() = runBlocking {
        val root = root()
        val store = ChatHistoryStore(root)
        store.save(ChatScope("env-a", "work"), "session-1", listOf(
            row("first", body = "我喜欢安静的办公室"), row("second", body = "另一条消息"),
        ))
        store.save(ChatScope("env-a", "default"), "session-1", listOf(row("private", body = "安静的书房")))
        store.save(ChatScope("env-a", "default"), "session-2", listOf(row("third", body = "安静的庭院")))
        store.save(ChatScope("env-b", "work"), "session-3", listOf(row("fourth", body = "安静的会议室")))

        assertEquals(listOf(CachedMessageMatch("session-1", "first", "我喜欢安静的办公室")),
            store.search(ChatScope("env-a", "work"), " 安静 ").matches)
        assertEquals(CachedSearch(), store.search(ChatScope("env-a", "work"), "没有"))
        assertEquals(CachedSearch(), store.search(ChatScope("env-a", "work"), " "))
    }

    @Test
    fun searchReportsUnreadableFilesAndKeepsOtherMatches() = runBlocking {
        val root = root()
        val store = ChatHistoryStore(root)
        val scope = ChatScope("env")
        store.save(scope, "broken", listOf(row("m1")))
        files(root).single().writeText("{")
        store.save(scope, "healthy", listOf(row("m2")))

        val result = store.search(scope, "BODY")
        assertTrue(result.incomplete)
        assertEquals(listOf(CachedMessageMatch("healthy", "m2", "body-m2")), result.matches)
    }

    @Test
    fun searchShowsTheMatchedPartOfLongMessagesAndIgnoresRoleNames() = runBlocking {
        val store = ChatHistoryStore(root())
        val scope = ChatScope("env")
        val body = "前面的段落\n".repeat(200) + "交付日期" + "很长的后文".repeat(200)
        store.save(scope, "session", listOf(row("m1", body = body, title = "assistant")))

        val preview = store.search(scope, "交付日期").matches.single().preview
        assertTrue(preview.contains("交付日期"))
        assertFalse(preview.contains('\n'))
        assertTrue(preview.length < body.length)
        assertTrue(store.search(scope, "assistant").matches.isEmpty())
    }

    @Test
    fun searchLimitsResultsStartingWithTheNewestMessage() = runBlocking {
        val store = ChatHistoryStore(root())
        val scope = ChatScope("env")
        store.save(scope, "session", (1..101).map { row("m$it") })

        val result = store.search(scope, "body")
        assertTrue(result.truncated)
        assertEquals((101 downTo 2).map { "m$it" }, result.matches.map { it.messageId })
    }

    @Test
    fun encodedHistoryRoundTripsWithoutPlaintextOnDisk() {
        val root = root()
        val scope = ChatScope("env-secret")
        val encode: (String) -> String = { Base64.getEncoder().encodeToString(it.toByteArray(Charsets.UTF_8)) }
        val decode: (String) -> String = { String(Base64.getDecoder().decode(it), Charsets.UTF_8) }
        val secret = "绝密消息 secret-42"
        val messages = listOf(RemoteRow("m1", "user", secret, false))
        ChatHistoryStore(root, encode, decode).save(scope, "session-secret", messages)

        val raw = files(root).single().readText()
        assertFalse(raw.contains(secret))
        assertFalse(raw.contains("session-secret"))

        assertEquals(messages, ChatHistoryStore(root, encode, decode).load(scope, "session-secret"))
    }

    @Test
    fun maliciousSessionIdsCannotEscapeTheStoreRoot() {
        val root = root()
        val scope = ChatScope("../env/../../etc")
        val session = "../../../outside/evil"
        val store = ChatHistoryStore(root)
        store.save(scope, session, listOf(row("m")))

        assertEquals(listOf(row("m")), store.load(scope, session))
        val rootPath = root.canonicalFile.toPath()
        val saved = files(root)
        assertTrue(saved.isNotEmpty())
        saved.forEach {
            assertTrue("escaped: ${it.absolutePath}", it.canonicalFile.toPath().startsWith(rootPath))
            assertFalse(it.name.contains(".."))
        }
        assertFalse(File(root.parentFile, "outside").exists())
        assertFalse(File(root.parentFile, "evil").exists())
    }

    @Test
    fun duplicateIdsTakeNewerContentWithoutReordering() {
        val older = listOf(row("m1"), row("m2"), row("m3"))
        val newer = listOf(row("m2", body = "updated"), row("m4"))
        val merged = mergeHistory(older, newer)

        assertEquals(listOf("m1", "m2", "m3", "m4"), merged.map { it.id })
        assertEquals("updated", merged[1].body)
        assertEquals(4, merged.size)
        assertEquals(older, mergeHistory(older, emptyList()))
        assertEquals(newer, mergeHistory(emptyList(), newer))
    }

    @Test
    fun mergeHistoryDoesNotDeduplicateByText() {
        val older = listOf(RemoteRow("a", "same", "same", false))
        val newer = listOf(RemoteRow("b", "same", "same", false))
        assertEquals(listOf("a", "b"), mergeHistory(older, newer).map { it.id })
    }

    @Test
    fun saveKeepsOnlyLatestFiveHundredMessages() {
        val root = root()
        val scope = ChatScope("env")
        val store = ChatHistoryStore(root)
        store.save(scope, "long", (1..501).map { row("m$it", body = "body-$it") })

        val loaded = store.load(scope, "long")
        assertEquals(500, loaded.size)
        assertEquals("m2", loaded.first().id)
        assertEquals("m501", loaded.last().id)
    }

    @Test
    fun laterSaveAtomicallyReplacesEarlierHistory() {
        val root = root()
        val scope = ChatScope("env")
        val store = ChatHistoryStore(root)
        store.save(scope, "s", listOf(row("old")))
        store.save(scope, "s", listOf(row("new")))

        assertEquals(listOf(row("new")), store.load(scope, "s"))
        val saved = files(root)
        assertEquals(1, saved.size)
        assertFalse(saved.single().name.contains(".tmp"))
    }

    @Test
    fun removingOneEnvironmentLeavesOtherScopesUntouched() {
        val root = root()
        val store = ChatHistoryStore(root)
        store.save(ChatScope("env-a"), "s", listOf(row("a")))
        store.save(ChatScope("env-b"), "s", listOf(row("b")))
        store.save(ChatScope("env-b", "work"), "t", listOf(row("c")))

        store.removeEnvironment("env-a")
        assertEquals(emptyList<RemoteRow>(), store.load(ChatScope("env-a"), "s"))
        assertEquals(listOf(row("b")), store.load(ChatScope("env-b"), "s"))
        assertEquals(listOf(row("c")), store.load(ChatScope("env-b", "work"), "t"))

        store.removeEnvironment("env-b")
        assertEquals(emptyList<RemoteRow>(), store.load(ChatScope("env-b"), "s"))
        store.removeEnvironment("never-existed")
    }

    @Test
    fun truncatedOrCorruptHistoryIsReported() {
        val root = root()
        val scope = ChatScope("env")
        val store = ChatHistoryStore(root)
        store.save(scope, "s", listOf(row("m")))
        files(root).single().writeText("{\"version\":1,\"scope\":")

        val error = assertThrows(IllegalStateException::class.java) { store.load(scope, "s") }
        assertNotNull(error.message)
    }

    @Test
    fun historyCopiedFromAnotherEnvironmentIsRejected() {
        val root = root()
        val store = ChatHistoryStore(root)
        val environmentA = ChatScope("env-a")
        val environmentB = ChatScope("env-b")
        store.save(environmentA, "s", listOf(row("a")))
        val fileA = files(root).single()
        store.save(environmentB, "s", listOf(row("b")))
        val fileB = files(root).first { it != fileA }
        fileB.writeBytes(fileA.readBytes())

        assertThrows(IllegalStateException::class.java) { store.load(environmentB, "s") }
        assertEquals(listOf(row("a")), store.load(environmentA, "s"))
    }

    @Test
    fun oversizedHistoryFilesAreRejectedBeforeReading() {
        val root = root()
        val scope = ChatScope("env")
        val store = ChatHistoryStore(root)
        store.save(scope, "s", listOf(row("m")))
        val file = files(root).single()
        RandomAccessFile(file, "rw").use {
            it.setLength(ChatHistoryStore.MAX_FILE_BYTES.toLong() + 1)
        }

        assertThrows(IOException::class.java) { store.load(scope, "s") }
    }
}
