package com.xiaoxing.app.hermes.runtime

import org.junit.Assert.assertEquals
import org.junit.Test

class DiagnosticLogTest {
    @Test fun retainsTheLastBytesWithoutTruncatingTheProcessStream() {
        val input = ("x".repeat(10_000) + "TAIL").byteInputStream()
        assertEquals("IL", DiagnosticLog.readTail(input, maxBytes = 2))
        assertEquals("TAIL", DiagnosticLog.readTail("TAIL".byteInputStream(), maxBytes = 8))
    }
}
