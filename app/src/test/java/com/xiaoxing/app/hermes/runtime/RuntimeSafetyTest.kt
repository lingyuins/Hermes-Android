package com.xiaoxing.app.hermes.runtime

import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RuntimeSafetyTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun resumesOnlyAtTheExactRequestedOffset() {
        val part = File(temp.root, "file.part")
        fun receive(text: String, code: Int, range: String?, expectedOffset: Long) {
            RuntimeDownload.transfer("https://example.invalid/file", part, 6, {}) { url, offset ->
                assertEquals(expectedOffset, offset)
                object : HttpURLConnection(URL(url)) {
                    override fun connect() {}
                    override fun disconnect() {}
                    override fun usingProxy() = false
                    override fun getResponseCode() = code
                    override fun getHeaderField(name: String) = range
                    override fun getInputStream() = text.byteInputStream()
                }
            }
        }
        assertThrows(IllegalStateException::class.java) { receive("abc", 200, null, 0) }
        assertEquals("abc", part.readText())
        receive("def", 206, "bytes 3-5/6", 3)
        assertEquals("abcdef", part.readText())
        part.writeText("abc")
        receive("abcdef", 200, null, 3)
        assertEquals("abcdef", part.readText())
        part.writeText("abc")
        assertThrows(IllegalStateException::class.java) { receive("xyz", 206, "bytes 1-3/6", 3) }
        assertFalse(part.exists())
    }

    @Test fun validationFailureRestoresAllTreesAndCredentials() {
        val layout = LocalRuntimeLayout(temp.root)
        layout.ensureDirs()
        val tx = RuntimeTransaction(layout)
        val config = temp.newFolder("config")
        val root = temp.newFolder("new-root")
        layout.rootfs.mkdirs()
        File(layout.rootfs, "old").writeText("old")
        File(layout.home, "config.yaml").writeText("old")
        File(config, "config.yaml").writeText("new")
        File(config, ".env").writeText("new")
        File(layout.home, "session").writeText("user")
        assertThrows(IllegalStateException::class.java) {
            tx.activate(root, config) {
                assertTrue(tx.interrupted)
                assertEquals("new", File(layout.home, ".env").readText())
                error("failed validation")
            }
        }
        assertFalse(tx.interrupted)
        assertEquals("old", File(layout.rootfs, "old").readText())
        assertEquals("old", File(layout.home, "config.yaml").readText())
        assertFalse(File(layout.home, ".env").exists())
        assertEquals("user", File(layout.home, "session").readText())
    }

    @Test fun interruptedActivationRollsBackWithoutFollowingGuestLinks() {
        val layout = LocalRuntimeLayout(temp.root)
        layout.ensureDirs()
        val old = File(layout.root, "activation.previous/0").apply { mkdirs() }
        File(old, "old").writeText("before")
        layout.rootfs.mkdirs()
        File(layout.home, "session").writeText("keep")
        Files.createSymbolicLink(File(layout.rootfs, "link").toPath(), layout.home.toPath())
        File(old.parentFile, "2").writeText("backup")
        File(layout.home, ".env").writeText("partial")
        File(layout.root, "activation.pending").writeText("replace\nkeep\nreplace\nnew")
        RuntimeTransaction(layout).recover()
        assertTrue(File(layout.rootfs, "old").exists())
        assertEquals("backup", File(layout.home, "config.yaml").readText())
        assertFalse(File(layout.home, ".env").exists())
        assertEquals("keep", File(layout.home, "session").readText())
    }

    @Test fun boundedLogsRotateAndRedactSecrets() {
        val log = File(temp.root, "gateway.log")
        RuntimeLog.drain(("x".repeat(8192) + "\nAPI_SERVER_KEY=secret\n").byteInputStream(), log, 1024)
        assertTrue(log.length() <= 1024)
        assertEquals(1024L, File(log.path + ".1").length())
        assertEquals(listOf("API_SERVER_KEY=***"), RuntimeLog.tail(log, 4))
    }

    @Test fun runtimeUpgradeWarningIsRedactedAndBounded() {
        val detail = RuntimeLog.redact("failed API_SERVER_KEY=secret123\nBearer private-token")
        assertFalse(detail.contains("secret123"))
        assertFalse(detail.contains("private-token"))
        assertEquals("failed API_SERVER_KEY=***\nBearer ***", detail)
    }
}
