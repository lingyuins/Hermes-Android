package com.xiaoxing.app.hermes.runtime

import java.io.InputStream

/** Read a stream completely while retaining only its final diagnostic window. */
internal object DiagnosticLog {
    fun readTail(input: InputStream, maxBytes: Int = 64 * 1024): String {
        require(maxBytes > 0)
        val window = ByteArray(maxBytes)
        val buffer = ByteArray(8 * 1024)
        var total = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            for (index in 0 until count) {
                window[((total + index) % maxBytes).toInt()] = buffer[index]
            }
            total += count
        }
        val size = minOf(total, maxBytes.toLong()).toInt()
        val start = ((total - size) % maxBytes).toInt()
        val tail = ByteArray(size) { window[(start + it) % maxBytes] }
        return tail.toString(Charsets.UTF_8)
    }
}
