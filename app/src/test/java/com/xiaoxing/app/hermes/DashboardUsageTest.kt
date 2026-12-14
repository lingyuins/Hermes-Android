package com.xiaoxing.app.hermes

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DashboardUsageTest {
    @Test fun reportMapsDailyModelSkillAndCostDataWithoutKeepingRawResponses() {
        val raw = JSONObject("""
            {"period_days":7,"totals":{"total_input":721,"total_output":84,"total_cache_read":23,
              "total_reasoning":11,"total_sessions":4,"total_api_calls":9,"total_estimated_cost":0.42,"total_actual_cost":0.31},
             "daily":[{"day":"2026-12-14","input_tokens":700,"output_tokens":80,"cache_read_tokens":20,
               "reasoning_tokens":10,"sessions":3,"api_calls":7,"estimated_cost":0.4,"actual_cost":0.3},
              {"day":"2026-12-10","input_tokens":21,"output_tokens":4,"sessions":1,"api_calls":2}],
             "by_model":[{"model":"model-a","input_tokens":721,"output_tokens":84,"sessions":4,
               "api_calls":9,"estimated_cost":0.42}],
             "skills":{"top_skills":[{"skill":"daily","view_count":5,"manage_count":2}]},
             "by_task":[{"task":"compression","estimated_cost":0.12}],"tools":[]}""")
        val report = DashboardUsage.parse(raw, "env-1", "work", 7)
        assertEquals(721L, report.input)
        assertEquals(84L, report.output)
        assertEquals(23L, report.cached)
        assertEquals(11L, report.reasoning)
        assertEquals(4L, report.sessions)
        assertEquals(9L, report.apiCalls)
        assertEquals(0.42, report.estimatedUsd, 0.00001)
        assertEquals(0.31, report.actualUsd, 0.00001)
        assertEquals(listOf("2026-12-10", "2026-12-14"), report.daily.map { it.day })
        assertEquals("2026-12-14", report.latestDay)
        assertEquals("model-a", report.models.single().name)
        assertEquals(0.42, report.models.single().estimatedUsd, 0.00001)
        assertEquals(7L, report.skills.single().actions)
        assertEquals("env-1", report.environmentId)
        assertEquals("work", report.profile)
        assertFalse(report.toString().contains("by_task"))
    }

    @Test fun emptyAndPartialReportsRemainValidAndInvalidPeriodsAreRejectedBeforeRequests() {
        for (days in listOf(7, 30, 90)) {
            val report = DashboardUsage.parse(JSONObject(), "env", "default", days)
            assertEquals(0L, report.sessions)
            assertTrue(report.daily.isEmpty())
            assertTrue(report.models.isEmpty())
            assertTrue(report.skills.isEmpty())
        }
        assertThrows(IllegalArgumentException::class.java) {
            DashboardUsage.parse(JSONObject(), "env", "default", 8)
        }
        MockWebServer().use { server ->
            DashboardClient(server.url("/p/mobile").toString(), profile = "work").use { client ->
                assertThrows(IllegalArgumentException::class.java) {
                    DashboardUsage.load(client, "env", "work", 365)
                }
                assertEquals(0, server.requestCount)
                server.enqueue(MockResponse().setHeader("Content-Type", "application/json")
                    .setBody("""{"totals":{},"daily":[],"by_model":[],"skills":{"top_skills":[]}}"""))
                assertTrue(DashboardUsage.load(client, "env", "work", 30).daily.isEmpty())
                assertEquals("/p/mobile/api/analytics/usage?days=30&profile=work", server.takeRequest().path)
            }
        }
    }
}
