package com.xiaoxing.app.hermes.runtime

import com.xiaoxing.app.hermes.HermesApi
import com.xiaoxing.app.hermes.runtime.HermesInstaller.Dotenv
import com.xiaoxing.app.hermes.runtime.HermesInstaller.Yaml
import java.io.File
import org.json.JSONObject

/** A model definition never carries a credential, even in a transient UI snapshot. */
data class ModelEndpoint(
    val name: String, val model: String, val url: String = "", val mode: String = "chat_completions",
) {
    val id get() = "xiaoxing-$name"
    val slug get() = "custom:$id"
    val variable get() = "XIAOXING_${name.uppercase().replace('-', '_')}_API_KEY"
}

data class LocalModels(
    val provider: String = "", val model: String = "", val endpoints: List<ModelEndpoint> = emptyList(),
) {
    companion object {
        private val namePattern = Regex("[a-z0-9][a-z0-9-]{0,39}")
        private val modelPattern = Regex("[A-Za-z0-9][A-Za-z0-9._:/@+~-]{0,255}")
        val modes = mapOf("chat_completions" to "OpenAI Chat Completions",
            "codex_responses" to "OpenAI Responses", "anthropic_messages" to "Anthropic Messages")

        fun base(raw: String): String {
            val url = runCatching { HermesApi.normalizedBase(raw) }
                .getOrElse { error("请填写 HTTPS 服务地址，HTTP 仅支持本机回环地址。地址中不能包含密钥或查询参数。") }
            require('$' !in url && !Regex("/(chat/completions|responses|messages|models)$").containsMatchIn(url)) {
                "请输入 Base URL，例如 https://example.com/v1，不要包含具体接口名"
            }
            return url
        }

        /** User-initiated inventory probe. No gateway token, no redirects or billable inference. */
        fun probe(url: String, key: String): List<String> {
            require(key.isNotBlank()) { "请填写本次测试使用的 API Key" }
            HermesInstaller.validateSecret("API Key", key)
            val data = HermesApi(base(url), key).use { it.request("GET", "/models") }.optJSONArray("data")
                ?: error("服务未返回模型列表，请手动输入模型 ID")
            return (0 until data.length()).mapNotNull { data.optJSONObject(it)?.optString("id") }
                .filter { modelPattern.matches(it) }.distinct().sorted()
        }

        /** Send a short, explicit test prompt to verify model inference without following redirects. */
        fun testInference(endpoint: ModelEndpoint, key: String): ModelTestResult {
            require(modelPattern.matches(endpoint.model)) { "请输入有效的模型 ID" }
            require(endpoint.mode in modes) { "不支持的接口类型" }
            require(key.isNotBlank()) { "请填写本次测试使用的 API Key" }
            HermesInstaller.validateSecret("API Key", key)
            val base = base(endpoint.url)
            val api = HermesApi(base, if (endpoint.mode == "anthropic_messages") "" else key)
            val started = System.nanoTime()
            val reply = try {
                val response = when (endpoint.mode) {
                    "anthropic_messages" -> api.requestWithHeaders("POST", "/messages", JSONObject()
                        .put("model", endpoint.model)
                        .put("max_tokens", 16)
                        .put("messages", org.json.JSONArray().put(JSONObject()
                            .put("role", "user")
                            .put("content", "Reply with OK."))),
                        mapOf("x-api-key" to key, "anthropic-version" to "2023-06-01"))
                    "codex_responses" -> api.request("POST", "/responses", JSONObject()
                        .put("model", endpoint.model)
                        .put("input", "Reply with OK.")
                        .put("max_output_tokens", 16)
                        .put("stream", false))
                    else -> api.request("POST", "/chat/completions", JSONObject()
                        .put("model", endpoint.model)
                        .put("messages", org.json.JSONArray().put(JSONObject()
                            .put("role", "user")
                            .put("content", "Reply with OK.")))
                        .put("max_tokens", 16)
                        .put("stream", false))
                }
                when (endpoint.mode) {
                    "anthropic_messages" -> {
                        val blocks = response.optJSONArray("content") ?: error("No response content")
                        (0 until blocks.length()).joinToString("\n") { index ->
                            blocks.optJSONObject(index)?.optString("text").orEmpty()
                        }.trim()
                    }
                    "codex_responses" -> response.optString("output_text").ifBlank {
                        val output = response.optJSONArray("output") ?: org.json.JSONArray()
                        (0 until output.length()).flatMap { index ->
                            val content = output.optJSONObject(index)?.optJSONArray("content") ?: org.json.JSONArray()
                            (0 until content.length()).mapNotNull { content.optJSONObject(it)?.optString("text") }
                        }.joinToString("\n").trim()
                    }
                    else -> response.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
                        ?.optString("content").orEmpty().trim()
                }
            } finally {
                api.close()
            }
            val elapsedMs = ((System.nanoTime() - started) / 1_000_000).coerceAtLeast(1)
            check(reply.isNotBlank()) { "服务已响应，但没有返回文本内容" }
            return ModelTestResult(endpoint.model, reply.take(240), elapsedMs)
        }

        fun read(home: File): LocalModels {
            val text = File(home, "config.yaml").takeIf { it.isFile }?.readText().orEmpty()
            val endpoints = Yaml.children(text, "providers").mapNotNull { id ->
                if (!id.startsWith("xiaoxing-")) return@mapNotNull null
                val name = id.removePrefix("xiaoxing-")
                fun field(key: String) = Yaml.scalar(text, listOf("providers", id, key)).orEmpty()
                val row = ModelEndpoint(name, field("default_model"), field("base_url"),
                    field("transport").ifBlank { field("api_mode") })
                row.takeIf { namePattern.matches(name) && field("key_env") == row.variable }
            }
            return LocalModels(Yaml.scalar(text, listOf("model", "provider")).orEmpty(),
                Yaml.scalar(text, listOf("model", "default")).orEmpty(), endpoints)
        }

        // Operate only on RuntimeTransaction's staging copy. The named provider owns the
        // credential. Hermes resolves custom:<key> through providers.<key>.key_env.
        fun update(home: File, row: ModelEndpoint, key: String, delete: Boolean = false) {
            require(namePattern.matches(row.name)) { "标识只允许 1–40 位小写字母、数字与短横线，首位不能为短横线" }
            val config = File(home, "config.yaml")
            val env = File(home, ".env")
            var text = config.readText()
            var secrets = env.readText()
            val snapshot = read(home)
            val old = snapshot.endpoints.singleOrNull { it.id == row.id }
            require(old != null || row.id !in Yaml.children(text, "providers")) { "该标识已被其他配置使用" }
            if (delete) {
                require(row == old && snapshot.provider !in setOf(row.slug, row.id)) { "请先切换默认模型或刷新配置" }
                text = Yaml.remove(text, "providers", row.id)
                text = Yaml.removeEmptySection(text, "providers")
                secrets = Dotenv.remove(secrets, row.variable)
            } else {
                require(modelPattern.matches(row.model) && row.mode in modes) { "请检查模型 ID 与接口类型" }
                val url = base(row.url)
                HermesInstaller.validateSecret("API Key", key)
                require(key.isNotEmpty() || old?.url == url && Dotenv.has(secrets, row.variable)) {
                    "首次添加或更换地址时需要重新填写 API Key"
                }
                if (key.isNotEmpty()) secrets = Dotenv.set(secrets, row.variable, key)
                text = Yaml.clearRoute(text)
                text = Yaml.remove(text, "providers", row.id)
                for ((k, v) in mapOf("base_url" to url, "key_env" to row.variable,
                        "default_model" to row.model, "transport" to row.mode)) {
                    text = Yaml.set(text, listOf("providers", row.id, k), HermesInstaller.yamlString(v))
                }
                for ((k, v) in mapOf("provider" to row.slug, "default" to row.model, "api_mode" to row.mode)) {
                    text = Yaml.set(text, listOf("model", k), HermesInstaller.yamlString(v))
                }
            }
            HermesInstaller.writeAtomic(config, text)
            HermesInstaller.writeAtomic(env, secrets)
            val saved = read(home)
            check(if (delete) saved.endpoints.none { it.id == row.id } else
                saved.provider == row.slug && saved.model == row.model && row.copy(url = base(row.url)) in saved.endpoints)
        }
    }
}

data class ModelTestResult(val model: String, val reply: String, val elapsedMs: Long)
