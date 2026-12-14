package com.xiaoxing.app.hermes

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DashboardSettingsTest {
    @Test fun mcpAddsOnlyAnHttpServerAndDropsCredentialsFromSummariesAndTestResults() {
        val summary = """{"name":"notes +","enabled":true,"transport":"http","url":"private-address",
            "plugin":null,"args":["private-argument"],"env":{"TOKEN":"private-value"},"tools":{"exclude":["write"]}}"""
        val row = DashboardSettings.rows("apps", JSONObject("""{"servers":[$summary]}""")).single()
        assertFalse(row.toString().contains("private-"))
        assertTrue(SettingAction.DISABLE in row.operations)
        assertEquals(McpToolFilter(McpToolMode.EXCLUDE, listOf("write")), row.toolFilter)
        MockWebServer().use { server ->
            DashboardClient(server.url("/root").toString(), profile = "work").use { client ->
                listOf("http://remote.example", "https://user@example.com", "https://example.com/?secret=x").forEach { url ->
                    assertThrows(IllegalStateException::class.java) {
                        DashboardMcp.create(client, "work", row.title, url, "")
                    }
                }
                assertEquals(0, server.requestCount)
                server.enqueue(MockResponse().setBody("""{"name":"notes +","enabled":true,"transport":"http","plugin":null,"auth":"header"}"""))
                DashboardMcp.create(client, "work", row.title, "https://example.com/mcp/", "example-token")
                val create = server.takeRequest()
                assertEquals("POST", create.method)
                assertEquals("/root/api/mcp/servers?profile=work", create.path)
                val body = JSONObject(create.body.readUtf8())
                assertEquals("work", body.getString("profile"))
                assertEquals("header", body.getString("auth"))
                assertEquals("example-token", body.getString("bearer_token"))
                assertEquals("https://example.com/mcp/", body.getString("url"))

                server.enqueue(MockResponse().setBody("""{"ok":true,"tools":[{"name":"list","description":"private-value"},"read"]}"""))
                val check = DashboardSettings.test(client, "apps", row)
                assertEquals(listOf("list", "read"), check.tools)
                assertFalse(check.toString().contains("private-"))
                assertEquals("/root/api/mcp/servers/notes%20%2B/test?refresh=true&profile=work", server.takeRequest().path)
                server.enqueue(MockResponse().setBody("""{"ok":false,"error":"private-value"}"""))
                val failed = DashboardSettings.test(client, "apps", row)
                assertTrue(failed.message.contains("未通过"))
                assertFalse(failed.toString().contains("private-"))
            }
        }
    }

    @Test fun pluginFiltersDistinguishNoToolsFromAllToolsAndDisallowRemoval() {
        val row = DashboardMcp.row(JSONObject("""{"name":"docs","source":"plugin","enabled":true,"tools":{"include":[]}}"""))
        assertEquals(McpToolMode.INCLUDE, row.toolFilter.mode)
        MockWebServer().use { server ->
            DashboardClient(server.url("/").toString(), profile = "work").use { client ->
                for (operation in listOf(SettingAction.DISABLE, SettingAction.ENABLE, SettingAction.REMOVE)) {
                    assertThrows(IllegalArgumentException::class.java) {
                        DashboardSettings.update(client, "work", "apps", row, emptyMap(), operation)
                    }
                }
                assertEquals(0, server.requestCount)
                for (filter in listOf(row.toolFilter, McpToolFilter(), McpToolFilter(McpToolMode.EXCLUDE, listOf("write")))) {
                    server.enqueue(MockResponse().setBody("""{"ok":true}"""))
                    DashboardSettings.update(client, "work", "apps", row, emptyMap(), SettingAction.FILTER, filter)
                    val request = server.takeRequest()
                    assertEquals("PUT", request.method)
                    assertEquals("/api/mcp/servers/docs/tools?profile=work", request.path)
                    val body = JSONObject(request.body.readUtf8())
                    assertEquals("work", body.getString("profile"))
                    when (filter.mode) {
                        McpToolMode.ALL -> assertEquals(setOf("profile"), body.keys().asSequence().toSet())
                        McpToolMode.INCLUDE -> assertEquals(0, body.getJSONArray("include").length())
                        McpToolMode.EXCLUDE -> assertEquals("write", body.getJSONArray("exclude").getString(0))
                    }
                }
            }
        }
    }

    @Test fun platformSavePreservesExistingFieldsAndDoesNotEnableImplicitly() {
        val (row, managed) = DashboardSettings.rows("tools", JSONObject("""{"platforms":[
            {"id":"demo","name":"Demo","enabled":false,"env_vars":[
              {"key":"BOT_TOKEN","is_set":true,"required":true,"is_password":false},
              {"key":"CHANNEL","is_set":false,"required":true,"is_password":false},
              {"key":"invalid field"}]},
            {"id":"managed","name":"Managed","relay_exclusive":true}]}"""))
        assertEquals(listOf("BOT_TOKEN", "CHANNEL"), row.fields.map { it.key })
        assertTrue(row.fields.first().secret)
        assertFalse(SettingAction.ENABLE in row.operations)
        assertEquals(listOf(SettingAction.TEST), managed.operations)
        MockWebServer().use { server ->
            DashboardClient(server.url("/").toString(), profile = "work").use { client ->
                assertThrows(IllegalArgumentException::class.java) {
                    DashboardSettings.update(client, "work", "tools", row, mapOf("BOT_TOKEN" to "changed"),
                        SettingAction.CONFIGURE_ENABLE)
                }
                assertEquals(0, server.requestCount)
                server.enqueue(MockResponse().setBody("""{"ok":true,"hot_served":false}"""))
                val result = DashboardSettings.update(client, "work", "tools", row,
                    mapOf("BOT_TOKEN" to " ", "CHANNEL" to "news"), SettingAction.CONFIGURE)
                assertTrue(result.contains("重启"))
                val saved = JSONObject(server.takeRequest().body.readUtf8())
                assertFalse(saved.has("enabled"))
                assertEquals(setOf("CHANNEL"), saved.getJSONObject("env").keys().asSequence().toSet())

                server.enqueue(MockResponse().setBody("""{"ok":true,"state":"connected","auth_posture":"pairing","message":"sensitive"}"""))
                val test = DashboardSettings.test(client, "tools", row)
                assertEquals("/api/messaging/platforms/demo/test?profile=work", server.takeRequest().path)
                assertTrue(test.message.contains("按用户授权"))
                assertFalse(test.message.contains("sensitive"))
            }
        }
    }

    @Test fun unidentifiableRequestsCannotBeApprovedAndRevocationTargetsTheUser() {
        val (legacy, approved) = DashboardSettings.rows("devices", JSONObject("""{
          "pending":[{"platform":"demo","request_id":null,"user_id":"100","age_minutes":4}],
          "approved":[{"platform":"demo","user_name":"User","user_id":"101","approved_at":1767000000.5}]}"""))
        assertTrue(legacy.operations.isEmpty())
        assertTrue(legacy.detail.contains("4 分钟"))
        assertTrue(approved.detail.contains("101"))
        assertTrue(approved.detail.contains("2025-12"))
        MockWebServer().use { server ->
            DashboardClient(server.url("/").toString(), profile = "work").use { client ->
                server.enqueue(MockResponse().setBody("""{"ok":true}"""))
                DashboardSettings.update(client, "work", "devices", approved, emptyMap(), SettingAction.REVOKE)
                val request = server.takeRequest()
                assertEquals("/api/pairing/revoke?profile=work", request.path)
                val body = JSONObject(request.body.readUtf8())
                assertFalse(body.has("request_id"))
                assertEquals("101", body.getString("user_id"))
                assertEquals("demo", body.getString("platform"))
            }
        }
    }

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
