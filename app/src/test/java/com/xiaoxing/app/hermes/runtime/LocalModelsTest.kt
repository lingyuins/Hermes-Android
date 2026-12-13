package com.xiaoxing.app.hermes.runtime

import java.io.File
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalModelsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val row = ModelEndpoint("alpha-a", "team/chat:free", "https://api.example.com/p/v1")
    private fun prepare(): File {
        val home = tmp.newFolder()
        File(home, "config.yaml").writeText("""
            # personal
            providers:
              external:
                base_url: https://external.invalid
            model:
              key_env: PREVIOUS_KEY
              base_url: https://old.invalid
              api_key: old-key
              context_length: 8192
        """.trimIndent())
        File(home, ".env").writeText("API_SERVER_KEY=old\nexport API_SERVER_KEY = duplicate\n")
        HermesInstaller.install(tmp.root, home, "test-gateway-token", "", "", "") {}
        return home
    }

    @Test fun namedProvidersPersistSwitchAndDeleteIndependently() {
        val home = prepare()
        val other = ModelEndpoint("beta", "beta2", "https://second.example", "anthropic_messages")
        LocalModels.update(home, row, "secret-alpha")
        LocalModels.update(home, other, "secret-beta")
        val saved = row.copy(model = "team/gpt-5", mode = "codex_responses")
        LocalModels.update(home, saved, "")
        val config = File(home, "config.yaml").readText()
        assertTrue(config.contains("context_length: 8192"))
        assertTrue(config.contains("https://external.invalid"))
        assertFalse(config.contains("PREVIOUS_KEY"))
        assertFalse(config.contains("old-key"))
        assertFalse(config.contains("secret-alpha"))
        assertEquals("custom:xiaoxing-alpha-a", LocalModels.read(home).provider)
        assertEquals("team/gpt-5", LocalModels.read(home).model)
        assertEquals(setOf(saved, other), LocalModels.read(home).endpoints.toSet())
        assertThrows(IllegalArgumentException::class.java) { LocalModels.update(home, saved, "", true) }
        LocalModels.update(home, other, "", true)
        val env = File(home, ".env").readLines()
        assertEquals(1, env.count { it.contains("API_SERVER_KEY") })
        assertTrue("API_SERVER_KEY=test-gateway-token" in env)
        assertTrue("XIAOXING_ALPHA_A_API_KEY=secret-alpha" in env)
        assertFalse(env.any { "secret-beta" in it })
        assertEquals(listOf(saved), LocalModels.read(home).endpoints)
        HermesInstaller.install(tmp.root, home, "changed-gateway-token", "", "", "") {}
        assertEquals(saved, LocalModels.read(home).endpoints.single())
        HermesInstaller.install(tmp.root, home, "changed-gateway-token", "deepseek", "deepseek-chat", "demo") {}
        assertEquals("deepseek", LocalModels.read(home).provider)
        assertEquals(saved, LocalModels.read(home).endpoints.single())
    }

    @Test fun incompatibleProviderIndentationLeavesOriginalFilesIntact() {
        val home = prepare()
        val config = File(home, "config.yaml")
        val text = "providers:\n    external:\n        base_url: https://external.invalid\n"
        config.writeText(text)
        val env = File(home, ".env").readText()
        assertThrows(IllegalArgumentException::class.java) { LocalModels.update(home, row, "test") }
        assertEquals(text, config.readText())
        assertEquals(env, File(home, ".env").readText())
    }

    @Test fun invalidInputsCannotRetargetAStoredKey() {
        val home = prepare()
        LocalModels.update(home, row, "secret-alpha")
        val config = File(home, "config.yaml").readText()
        for (bad in listOf(row.copy(url = "https://different.invalid"), row.copy(name = "a\nmodel:"),
            row.copy(url = "http://remote.example/v1"), row.copy(url = "https://example.com/v1/chat/completions"),
            row.copy(url = "https://user@example.com"), row.copy(url = "https://example.com/?key=abc"),
            row.copy(mode = "unknown"), row.copy(model = "oops\napi_key: value"))) {
            assertThrows(Exception::class.java) { LocalModels.update(home, bad, "") }
        }
        assertThrows(IllegalArgumentException::class.java) { LocalModels.update(home, row, "a\nAPI_SERVER_KEY=b") }
        assertEquals(config, File(home, "config.yaml").readText())
    }

    @Test fun modelsProbePreservesPrefixAndNeverFollowsRedirects() {
        MockWebServer().use { server ->
            server.start()
            val url = server.url("/prefix/v1/").toString()
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json")
                .setBody("""{"data":[{"id":"qwen/chat"},{"id":"alpha"},{"id":"alpha"}]}"""))
            assertEquals(listOf("alpha", "qwen/chat"), LocalModels.probe(url, "demo-key"))
            val request = server.takeRequest()
            assertEquals("/prefix/v1/models", request.path)
            assertEquals("Bearer demo-key", request.getHeader("Authorization"))
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", server.url("/wrong")))
            server.enqueue(MockResponse().setResponseCode(401))
            assertThrows(Exception::class.java) { LocalModels.probe(url, "demo-key") }
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun inferenceTestUsesEachProtocolAndNeverReturnsSecret() {
        for ((mode, path, body) in listOf(
            Triple("chat_completions", "/prefix/v1/chat/completions", """{"choices":[{"message":{"content":"OK"}}]}"""),
            Triple("codex_responses", "/prefix/v1/responses", """{"output_text":"OK"}"""),
            Triple("anthropic_messages", "/prefix/v1/messages", """{"content":[{"type":"text","text":"OK"}]}"""),
        )) {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(body))
                val endpoint = ModelEndpoint("demo", "demo-model", server.url("/prefix/v1").toString(), mode)
                val result = LocalModels.testInference(endpoint, "test-secret")
                assertEquals("demo-model", result.model)
                assertEquals("OK", result.reply)
                assertTrue(result.elapsedMs > 0)
                val request = server.takeRequest()
                assertEquals(path, request.path)
                val requestBody = org.json.JSONObject(request.body.clone().readUtf8())
                assertFalse(requestBody.toString().contains("test-secret"))
                assertEquals("Reply with OK.", if (mode == "codex_responses") requestBody.getString("input")
                    else requestBody.getJSONArray("messages").getJSONObject(0).getString("content"))
                if (mode == "anthropic_messages") {
                    assertEquals("test-secret", request.getHeader("x-api-key"))
                    assertNull(request.getHeader("Authorization"))
                    assertEquals("2023-06-01", request.getHeader("anthropic-version"))
                } else assertEquals("Bearer test-secret", request.getHeader("Authorization"))
                if (mode == "chat_completions" || mode == "anthropic_messages") {
                    assertEquals(16, requestBody.getInt("max_tokens"))
                } else assertEquals(16, requestBody.getInt("max_output_tokens"))
                assertEquals(false, requestBody.optBoolean("stream", false))
            }
        }
    }
}
