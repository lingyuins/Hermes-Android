package com.xiaoxing.app.hermes

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DashboardSettingsTest {
    @Test fun platformSettingsKeepSecretsOutOfStateAndLimitUpdatesToAdvertisedFields() {
        val row = DashboardSettings.rows("tools", JSONObject("""{"platforms":[{
            "name":"Example","id":"demo","configured":false,
            "env_vars":[{"key":"EXAMPLE_KEY","value":"hidden","redacted_value":"masked"}]
        }]}""")).single()
        assertFalse(row.toString().contains("hidden"))
        assertFalse(row.toString().contains("masked"))
        MockWebServer().use { server ->
            val client = DashboardClient(server.url("/").toString(), profile = "test")
            assertThrows(IllegalArgumentException::class.java) {
                DashboardSettings.update(client, "test", "tools", row, mapOf("UNKNOWN" to "x"))
            }
            assertEquals(0, server.requestCount)
            server.enqueue(MockResponse().setBody("""{"ok":true}"""))
            DashboardSettings.update(client, "test", "tools", row, mapOf("EXAMPLE_KEY" to "new"))
            val sent = server.takeRequest()
            assertEquals("/api/messaging/platforms/demo?profile=test", sent.path)
            val body = JSONObject(sent.body.readUtf8())
            assertEquals("test", body.getString("profile"))
            assertEquals("new", body.getJSONObject("env").getString("EXAMPLE_KEY"))
            client.close()
        }
    }

    @Test fun memoryAndUsageOnlyShowServerData() {
        val records = DashboardSettings.rows("memoryService", JSONObject("""{"active":"a",
            "providers":[{"name":"a","status":"ready"},{"name":"b","status":"missing"},{"name":"c","status":"ready"}],
            "builtin_files":{"user":42,"memory":15}}"""))
        assertEquals("c", records.single { it.action == "切换记忆服务" }.target)
        assertTrue(records.first().detail.contains("42"))
        val usage = DashboardSettings.rows("usage", JSONObject("""{"totals":{"total_input":721,"total_output":15}}"""))
        assertTrue(usage[1].detail.contains("721"))
    }

    @Test fun pairingIsScopedToSelectedProfileAndRequestId() {
        val rows = DashboardSettings.rows("devices", JSONObject("""{"pending":[{"platform":"demo","request_id":"rid","user_id":"123"}],"approved":[]}"""))
        MockWebServer().use { server ->
            val client = DashboardClient(server.url("/").toString(), profile = "work")
            server.enqueue(MockResponse().setBody("""{"ok":true}"""))
            DashboardSettings.update(client, "work", "devices", rows.single(), emptyMap())
            val request = server.takeRequest()
            assertEquals("/api/pairing/approve?profile=work", request.path)
            val body = JSONObject(request.body.readUtf8())
            assertEquals("work", body.getString("profile"))
            assertEquals("rid", body.getString("request_id"))
            client.close()
        }
    }
}
