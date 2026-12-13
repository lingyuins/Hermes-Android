package com.xiaoxing.app.hermes.runtime

import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import kotlin.concurrent.thread

internal object RuntimeLog {
    private const val LIMIT = 1024 * 1024
    fun pump(process: Process, log: File): Thread = thread(isDaemon = true, name = "hermes-log") {
        runCatching { process.inputStream.use { drain(it, log) } }
    }

    // Keep consuming stdout when storage is full so the child cannot block on its pipe.
    fun drain(input: InputStream, log: File, limit: Int = LIMIT) {
        val buffer = ByteArray(minOf(8192, limit))
        val previous = File(log.path + ".1")
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            runCatching {
                if (log.length() + n > limit) {
                    previous.delete()
                    if (!log.renameTo(previous)) check(log.delete())
                }
                log.outputStreamAppend(buffer, n)
            }
        }
    }

    private fun File.outputStreamAppend(buf: ByteArray, size: Int) =
        java.io.FileOutputStream(this, true).use { it.write(buf, 0, size) }

    fun tail(file: File, lines: Int): List<String> {
        if (!file.isFile) return emptyList()
        return RandomAccessFile(file, "r").use { reader ->
            val length = reader.length()
            val size = minOf(length, 65536L).toInt()
            val bytes = ByteArray(size)
            reader.seek(length - size)
            reader.readFully(bytes)
            String(bytes, Charsets.UTF_8).lines().drop(if (length > size) 1 else 0)
                .filter { it.isNotBlank() }.takeLast(lines).map { redact(it).take(1200) }
        }
    }

    fun redact(text: String): String = text.lineSequence().joinToString("\n", transform = LocalRuntimeStatus::redact)
}
