package com.xiaoxing.app.hermes

import com.xiaoxing.app.data.searchPreview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

data class ChatScope(val environmentId: String, val profile: String = "default")
internal data class CachedMessageMatch(val sessionId: String, val messageId: String, val preview: String)
internal data class CachedSearch(
    val matches: List<CachedMessageMatch> = emptyList(),
    val incomplete: Boolean = false,
    val truncated: Boolean = false,
)

/**
 * 合并两段历史：保留 older 的顺序；同 id 时 newer 的内容覆盖 older 且不改变位置；
 * 只按 id 去重，不按 title/body 文本去重。
 */
fun mergeHistory(older: List<RemoteRow>, newer: List<RemoteRow>): List<RemoteRow> {
    val merged = LinkedHashMap<String, RemoteRow>(older.size + newer.size)
    for (row in older) merged[row.id] = row
    for (row in newer) merged[row.id] = row
    return merged.values.toList()
}

/**
 * 按环境与配置隔离的聊天历史。文件路径完全由 SHA-256 摘要组成，绝不拼接原始
 * session id；内容通过 [encode]/[decode] 做透明转换，写入使用同目录临时文件加原子替换。
 */
class ChatHistoryStore(
    private val root: File,
    private val encode: (String) -> String = { it },
    private val decode: (String) -> String = { it },
) {
    private data class Session(val id: String, val messages: List<RemoteRow>)

    internal suspend fun search(scope: ChatScope, query: String): CachedSearch {
        val term = query.trim()
        if (term.isEmpty()) return CachedSearch()
        val environment = File(root, sha256(scope.environmentId))
        if (!environment.exists()) return CachedSearch()
        val files = environment.listFiles { file -> file.isFile && file.extension == "json" }
            ?: return CachedSearch(incomplete = true)
        val matches = ArrayList<CachedMessageMatch>()
        var incomplete = false
        for (file in files.sortedByDescending { it.lastModified() }) {
            currentCoroutineContext().ensureActive()
            val session = try {
                readSession(file, scope) ?: continue
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                incomplete = true
                continue
            }
            for (row in session.messages.asReversed()) {
                val index = row.body.indexOf(term, ignoreCase = true)
                if (index < 0) continue
                if (matches.size == MAX_SEARCH_RESULTS) return CachedSearch(matches, incomplete, truncated = true)
                matches += CachedMessageMatch(session.id, row.id, searchPreview(row.body, index))
            }
        }
        return CachedSearch(matches, incomplete)
    }

    fun load(scope: ChatScope, sessionId: String): List<RemoteRow> {
        val file = fileFor(scope, sessionId)
        if (!file.exists()) return emptyList()
        return readSession(file, scope, sessionId)?.messages
            ?: error("聊天记录所属环境或配置不匹配：${file.absolutePath}")
    }

    private fun readSession(file: File, scope: ChatScope, expectedId: String? = null): Session? {
        if (!file.isFile) throw IllegalStateException("聊天记录不是普通文件：${file.absolutePath}")
        val text = decode(readText(file))
        try {
            val payload = JSONObject(text)
            if (payload.getInt("version") != FORMAT_VERSION) {
                throw IllegalStateException("聊天记录版本不兼容：${file.absolutePath}")
            }
            val storedScope = payload.getJSONObject("scope")
            if (storedScope.getString("environmentId") != scope.environmentId ||
                storedScope.getString("profile") != scope.profile) return null
            val id = payload.getString("sessionId")
            if ((expectedId != null && id != expectedId) || file != fileFor(scope, id)) {
                throw IllegalStateException("聊天记录所属会话不匹配：${file.absolutePath}")
            }
            val rows = payload.getJSONArray("messages")
            val messages = ArrayList<RemoteRow>(rows.length())
            for (index in 0 until rows.length()) {
                val row = rows.getJSONObject(index)
                messages += RemoteRow(
                    id = row.getString("id"),
                    title = row.getString("title"),
                    body = row.getString("body"),
                    enabled = row.getBoolean("enabled"),
                )
            }
            return Session(id, if (messages.size > MAX_MESSAGES) messages.takeLast(MAX_MESSAGES) else messages)
        } catch (error: JSONException) {
            throw IllegalStateException("聊天记录损坏或格式不兼容：${file.absolutePath}", error)
        }
    }

    fun save(scope: ChatScope, sessionId: String, messages: List<RemoteRow>) {
        val bounded = if (messages.size > MAX_MESSAGES) messages.takeLast(MAX_MESSAGES) else messages
        val rows = JSONArray()
        for (row in bounded) {
            rows.put(JSONObject()
                .put("id", row.id)
                .put("title", row.title)
                .put("body", row.body)
                .put("enabled", row.enabled))
        }
        val payload = JSONObject()
            .put("version", FORMAT_VERSION)
            .put("scope", JSONObject()
                .put("environmentId", scope.environmentId)
                .put("profile", scope.profile))
            .put("sessionId", sessionId)
            .put("messages", rows)
            .toString()
        val file = fileFor(scope, sessionId)
        val bytes = encode(payload).toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_FILE_BYTES) {
            throw IOException("聊天记录过大（${bytes.size} 字节，上限 $MAX_FILE_BYTES）：${file.absolutePath}")
        }
        writeAtomically(file, bytes)
    }

    fun removeEnvironment(environmentId: String) {
        val directory = File(root, sha256(environmentId))
        if (!directory.exists()) return
        deleteTree(directory.toPath())
    }

    private fun fileFor(scope: ChatScope, sessionId: String): File =
        File(File(root, sha256(scope.environmentId)), sha256(scope.profile + "\u0000" + sessionId) + ".json")

    private fun writeAtomically(target: File, bytes: ByteArray) {
        val directory = target.parentFile ?: throw IOException("聊天记录目录无效：${target.absolutePath}")
        Files.createDirectories(directory.toPath())
        val temporary = Files.createTempFile(directory.toPath(), ".chat-", ".tmp")
        try {
            Files.write(temporary, bytes)
            try {
                Files.move(temporary, target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary, target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    companion object {
        const val MAX_MESSAGES = 500
        const val MAX_FILE_BYTES = 8 * 1024 * 1024
        const val MAX_SEARCH_RESULTS = 100
        private const val FORMAT_VERSION = 1
    }
}

private fun readText(file: File): String {
    val length = file.length()
    if (length > ChatHistoryStore.MAX_FILE_BYTES) {
        throw IOException("聊天记录文件过大（$length 字节，上限 ${ChatHistoryStore.MAX_FILE_BYTES}）：${file.absolutePath}")
    }
    val output = ByteArrayOutputStream(minOf(length, 32L * 1024L).toInt())
    file.inputStream().use { input ->
        val buffer = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            if (total > ChatHistoryStore.MAX_FILE_BYTES) {
                throw IOException("聊天记录文件过大（超过 ${ChatHistoryStore.MAX_FILE_BYTES} 字节）：${file.absolutePath}")
            }
            output.write(buffer, 0, count)
        }
    }
    return output.toString(Charsets.UTF_8.name())
}

private fun deleteTree(root: Path) {
    Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
        override fun visitFile(file: Path, attributes: BasicFileAttributes): FileVisitResult {
            Files.delete(file)
            return FileVisitResult.CONTINUE
        }

        override fun postVisitDirectory(directory: Path, error: IOException?): FileVisitResult {
            if (error != null) throw error
            Files.delete(directory)
            return FileVisitResult.CONTINUE
        }
    })
}

private const val HEX_DIGITS = "0123456789abcdef"

private fun sha256(value: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
    val hex = StringBuilder(digest.size * 2)
    for (byte in digest) {
        val unsigned = byte.toInt() and 0xff
        hex.append(HEX_DIGITS[unsigned ushr 4]).append(HEX_DIGITS[unsigned and 0x0f])
    }
    return hex.toString()
}
