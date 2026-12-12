package com.xiaoxing.app.hermes.runtime

import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI

/** Keep interrupted bytes separate. The installer checks the pinned digest before promotion. */
internal object RuntimeDownload {
    fun transfer(url: String, partial: File, expected: Long, progress: (Int) -> Unit,
                 open: (String, Long) -> HttpURLConnection = { location, offset -> connect(location, offset) }) {
        val start = partial.length()
        if (expected > 0 && start == expected) return
        if (expected > 0 && start > expected) check(partial.delete())
        val offset = partial.length()
        val connection = open(url, offset)
        try {
            val append = when (val code = connection.responseCode) {
                200 -> false
                206 -> {
                    val range = Regex("bytes (\\d+)-(\\d+)/(\\d+)").matchEntire(connection.getHeaderField("Content-Range").orEmpty())
                    if (range == null || range.groupValues[1].toLongOrNull() != offset ||
                        range.groupValues[2].toLongOrNull() != expected - 1 ||
                        range.groupValues[3].toLongOrNull() != expected) {
                        partial.delete()
                        error("服务器返回的续传位置错误，请重试")
                    }
                    true
                }
                416 -> {
                    partial.delete()
                    error("服务器不接受续传位置，请重试")
                }
                else -> error("下载失败 HTTP $code")
            }
            val limit = if (expected > 0) expected else 64L * 1024 * 1024
            var total = if (append) offset else 0L
            connection.inputStream.use { input ->
                FileOutputStream(partial, append).use { out ->
                    val buf = ByteArray(65536)
                    while (true) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedException()
                        val n = input.read(buf)
                        if (n < 0) break
                        check(total + n <= limit) { "下载超过预期长度" }
                        out.write(buf, 0, n)
                        total += n
                        if (expected > 0) progress((total * 100 / expected).toInt())
                    }
                }
            }
            check(expected <= 0 || total == expected) { "下载中断，重试可继续下载" }
        } finally { connection.disconnect() }
    }

    private fun connect(url: String, offset: Long, hops: Int = 0): HttpURLConnection {
        val uri = URI(url)
        require(hops < 5 && uri.scheme == "https") { "无效的下载地址或重定向" }
        val conn = uri.toURL().openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = false
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.setRequestProperty("Accept-Encoding", "identity")
        if (offset > 0) conn.setRequestProperty("Range", "bytes=$offset-")
        val next = try {
            if (conn.responseCode !in 300..399) return conn
            uri.resolve(checkNotNull(conn.getHeaderField("Location"))).toASCIIString()
        } catch (error: Exception) {
            conn.disconnect()
            throw error
        }
        conn.disconnect()
        return connect(next, offset, hops + 1)
    }
}
