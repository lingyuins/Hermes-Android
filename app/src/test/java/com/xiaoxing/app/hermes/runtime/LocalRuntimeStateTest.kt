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
    fun redactsQuotedJsonYamlAndUrlCredentialFields() {
        val report = LocalRuntimeStatus.redact(
            """{"api_key":"value-one", "XIAOXING_OPENAI_API_KEY": "value-two", XIAOXING_OPENAI_API_KEY: "value-three", 'api-token': 'value-four', bearer: Bearer value-five, "authorization": "Bearer value-six", url: https://example.test/?api_key=value-seven}""",
        )
        for (value in listOf("value-one", "value-two", "value-three", "value-four", "value-five", "value-six", "value-seven")) {
            assertFalse("credential leaked: $value", report.contains(value))
        }
        assertTrue(report.contains("\"api_key\":\"***\""))
        assertTrue(report.contains("\"XIAOXING_OPENAI_API_KEY\": \"***\""))
        assertTrue(report.contains("XIAOXING_OPENAI_API_KEY: \"***\""))
        assertTrue(report.contains("'api-token': '***'"))
        assertTrue(report.contains("\"authorization\": \"***\""))
    }

    @Test
    fun logBounded() {
        var s = LocalRuntimeStatus()
        repeat(300) { s = s.appendLog("line$it") }
        assertEquals(LocalRuntimeStatus.MAX_LOG_LINES, s.log.size)
        assertEquals("line299", s.log.last())
    }
}
