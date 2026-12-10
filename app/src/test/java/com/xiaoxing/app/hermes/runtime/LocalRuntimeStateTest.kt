package com.xiaoxing.app.hermes.runtime

import org.junit.Assert.*
import org.junit.Test

class LocalRuntimeStateTest {
    @Test
    fun busyOnlyForTransientPhases() {
        assertTrue(LocalRuntimeStatus(LocalPhase.Downloading).busy)
        assertTrue(LocalRuntimeStatus(LocalPhase.Starting).busy)
        assertFalse(LocalRuntimeStatus(LocalPhase.Running).busy)
        assertFalse(LocalRuntimeStatus(LocalPhase.WaitingModel).busy)
        assertFalse(LocalRuntimeStatus(LocalPhase.Failed).busy)
    }

    @Test
    fun failRequiresReason() {
        assertThrows(IllegalArgumentException::class.java) { LocalRuntimeStatus().fail("") }
        assertEquals(LocalPhase.Failed, LocalRuntimeStatus().fail("x").phase)
    }

    @Test
    fun redactsSecretsInLog() {
        val s = LocalRuntimeStatus().appendLog("API_KEY=abcd1234 token=zzz999")
        val line = s.log.last()
        assertFalse(line.contains("abcd1234"))
        assertFalse(line.contains("zzz999"))
        assertTrue(line.contains("API_KEY=***"))
    }

    @Test
    fun logBounded() {
        var s = LocalRuntimeStatus()
        repeat(300) { s = s.appendLog("line$it") }
        assertEquals(LocalRuntimeStatus.MAX_LOG_LINES, s.log.size)
        assertEquals("line299", s.log.last())
    }
}
