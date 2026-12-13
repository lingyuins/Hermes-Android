package com.xiaoxing.app.hermes

import com.xiaoxing.app.hermes.runtime.LocalModels
import com.xiaoxing.app.hermes.runtime.ModelEndpoint
import org.json.JSONObject

/** Only edit entries in the mobile namespace. Other providers stay available in model/options. */
internal object DashboardModels {
    const val PATH = "api/providers/custom-endpoints"

    fun parse(data: JSONObject): LocalModels {
        val list = data.getJSONArray("endpoints")
        val current = data.getJSONObject("current")
        var provider = current.optString("provider")
        val endpoints = buildList {
            for (i in 0 until list.length()) {
                val entry = list.getJSONObject(i)
                val id = entry.getString("id")
                if (!id.matches(Regex("xiaoxing-[a-z0-9][a-z0-9-]{0,39}"))) continue
                val url = runCatching { LocalModels.base(entry.getString("base_url")) }.getOrNull() ?: continue
                val row = ModelEndpoint(id.removePrefix("xiaoxing-"), entry.optString("model"), url,
                    entry.optString("api_mode").ifBlank { "chat_completions" })
                if (entry.optBoolean("is_current") || provider == id) provider = row.slug
                add(row)
            }
        }
        return LocalModels(provider, current.optString("model"), endpoints)
    }

    fun save(client: DashboardClient, row: ModelEndpoint, key: String, delete: Boolean): LocalModels {
        require(row.name.matches(Regex("[a-z0-9][a-z0-9-]{0,39}")) && row.mode in LocalModels.modes)
        val url = LocalModels.base(row.url)
        val before = parse(client.request("GET", PATH))
        val old = before.endpoints.singleOrNull { it.id == row.id }
        val id = HermesApi.segment(row.id)
        val result = when {
            delete -> {
                require(old == row && before.provider != row.slug) { "配置已变化或仍是默认模型，请刷新" }
                client.request("DELETE", "$PATH/$id")
            }
            old == row && key.isEmpty() -> client.request("POST", "$PATH/$id/activate", JSONObject())
            else -> {
                require(row.model.isNotBlank() && (key.isNotBlank() || old?.url == url)) {
                    "请填写模型 ID。新增接口或修改地址需重新输入 API Key。"
                }
                val body = JSONObject().put("id", row.id).put("name", row.id).put("base_url", url)
                    .put("api_mode", row.mode).put("model", row.model).put("make_default", true)
                if (key.isNotEmpty()) body.put("api_key", key)
                client.request("POST", PATH, body)
            }
        }
        check(result.optBoolean("ok")) { "Dashboard 未确认更改，请先刷新" }
        return if (result.has("endpoints")) parse(result) else parse(client.request("GET", PATH))
    }
}
