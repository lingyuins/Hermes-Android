package com.xiaoxing.app.hermes

import org.json.JSONObject

data class SettingRow(val title: String, val detail: String, val action: String = "",
    val target: String = "", val platform: String = "", val fields: List<String> = emptyList())

/** Only project public fields. Don't retain raw service settings or masked credentials in UI state. */
internal object DashboardSettings {
    val paths = mapOf("usage" to "api/analytics/usage?days=30", "apps" to "api/mcp/servers",
        "devices" to "api/pairing", "tools" to "api/messaging/platforms", "memoryService" to "api/memory")

    private fun JSONObject.entries(key: String): List<JSONObject> {
        val a = getJSONArray(key)
        return List(a.length()) { a.getJSONObject(it) }
    }

    fun rows(kind: String, json: JSONObject): List<SettingRow> = when (kind) {
        "usage" -> with(json.getJSONObject("totals")) {
            listOf(SettingRow("过去 ${json.optInt("period_days", 30)} 天", "会话 ${optLong("total_sessions")} · API 调用 ${optLong("total_api_calls")} 次"),
                SettingRow("Token 用量", "输入 ${optLong("total_input")} · 输出 ${optLong("total_output")}\n缓存读取 ${optLong("total_cache_read")} · 推理 ${optLong("total_reasoning")}"),
                SettingRow("预估费用", "${optString("total_estimated_cost", "—")} USD · 以提供商账单为准"))
        }
        "apps" -> json.entries("servers").map {
            SettingRow(it.getString("name"), "MCP · ${it.optString("transport")} · " + if (it.optBoolean("enabled")) "已启用" else "未启用")
        }
        "tools" -> json.entries("platforms").map {
            val id = it.getString("id")
            val fields = it.entries("env_vars").map { field -> field.getString("key") }
                .filter { key -> key.matches(Regex("[A-Z][A-Z0-9_]{0,79}")) }
            val status = when {
                it.optString("state") == "connected" -> "已连接"
                !it.optBoolean("configured") -> "未配置"
                !it.optBoolean("enabled") -> "已停用"
                else -> "已配置 · ${it.optString("state")}"
            }
            SettingRow(it.getString("name"), status, if (it.optBoolean("relay_exclusive")) "" else "配置并启用", id, fields = fields)
        }
        "devices" -> listOf("pending", "approved").flatMap { list ->
            json.entries(list).map {
                val approved = list == "approved"
                val platform = it.getString("platform")
                val user = it.getString("user_id")
                val target = if (approved) user else it.optString("request_id")
                SettingRow("$platform · ${it.optString("user_name")}", (if (approved) "已授权" else "待配对") + " · $user",
                    if (target.isBlank()) "" else if (approved) "撤销授权" else "批准配对", target, platform)
            }
        }
        "memoryService" -> {
            val current = json.optString("active")
            val files = json.getJSONObject("builtin_files")
            val heading = SettingRow("当前记忆 · ${current.ifBlank { "内置" }}",
                "MEMORY.md ${files.optLong("memory")} 字节 · USER.md ${files.optLong("user")} 字节",
                if (current.isEmpty()) "" else "使用内置记忆")
            listOf(heading) + json.entries("providers").map {
                val id = it.getString("name")
                val ready = it.optString("status") == "ready"
                SettingRow(id, if (ready) "可用" else "请先在 Dashboard 中配置",
                    if (ready && id != current) "切换记忆服务" else "", id)
            }
        }
        else -> error("未知设置")
    }

    fun update(client: DashboardClient, profile: String, kind: String, row: SettingRow, values: Map<String, String>) {
        val response = when (kind) {
            "devices" -> {
                val approve = row.action == "批准配对"
                require(approve || row.action == "撤销授权")
                client.request("POST", "api/pairing/" + if (approve) "approve" else "revoke",
                    JSONObject().put("platform", row.platform).put("profile", profile)
                        .put(if (approve) "request_id" else "user_id", row.target))
            }
            "memoryService" -> client.request("PUT", "api/memory/provider", JSONObject().put("provider", row.target))
            "tools" -> {
                require(values.keys.all { it in row.fields })
                client.request("PUT", "api/messaging/platforms/" + HermesApi.segment(row.target),
                    JSONObject().put("enabled", true).put("profile", profile).put("env", JSONObject(values.filterValues { it.isNotBlank() })))
            }
            else -> error("该页面仅支持查看")
        }
        check(response.optBoolean("ok")) { "请刷新并核实服务端结果" }
    }
}
