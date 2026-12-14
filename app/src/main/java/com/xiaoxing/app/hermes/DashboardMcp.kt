package com.xiaoxing.app.hermes

import org.json.JSONArray
import org.json.JSONObject

enum class McpToolMode(val label: String) { ALL("全部工具"), INCLUDE("仅允许"), EXCLUDE("排除") }

data class McpToolFilter(val mode: McpToolMode = McpToolMode.ALL, val names: List<String> = emptyList())

internal object DashboardMcp {
    private const val PATH = "api/mcp/servers"

    fun row(server: JSONObject): SettingRow {
        val name = server.getString("name")
        val plugin = server.optString("source") == "plugin" || server.has("plugin") && !server.isNull("plugin")
        val filter = server.optJSONObject("tools")
        val include = filter?.optJSONArray("include") ?: server.optJSONArray("tools")
        val exclude = filter?.optJSONArray("exclude")
        val tools = when {
            include != null -> McpToolFilter(McpToolMode.INCLUDE, List(include.length()) { include.getString(it) })
            exclude != null -> McpToolFilter(McpToolMode.EXCLUDE, List(exclude.length()) { exclude.getString(it) })
            else -> McpToolFilter()
        }
        val enabled = server.opt("enabled") as? Boolean
        val detail = buildList {
            add(when (server.optString("transport")) {
                "http" -> "HTTP / SSE"
                "stdio" -> "标准输入输出"
                else -> "MCP"
            })
            if (enabled != null) add(if (enabled) "已启用" else "已停用")
            if (plugin) add("插件提供")
            if (server.optString("auth") == "oauth") add("OAuth")
            add(if (tools.mode == McpToolMode.ALL) tools.mode.label else "${tools.mode.label} ${tools.names.size} 个工具")
        }
        val operations = buildList {
            add(SettingAction.TEST)
            if (enabled != null) add(SettingAction.FILTER)
            if (!plugin) {
                if (enabled != null) add(if (enabled) SettingAction.DISABLE else SettingAction.ENABLE)
                add(SettingAction.REMOVE)
            }
        }
        return SettingRow(name, detail.joinToString(" · "), operations, name, toolFilter = tools)
    }

    fun create(client: DashboardClient, profile: String, name: String, url: String, token: String) {
        val id = name.trim()
        require(id.isNotEmpty() && id != "." && id != ".." && id.none { it in "/\\" || it.isISOControl() }) {
            "请输入有效的 MCP 服务名称"
        }
        val address = url.trim()
        try {
            HermesApi.normalizedBase(address)
        } catch (_: IllegalArgumentException) {
            error("请填写 HTTPS 或回环 HTTP 地址，移除网址中的凭据、参数和片段。")
        }
        val body = JSONObject().put("name", id).put("profile", profile).put("url", address)
        if (token.isNotBlank()) body.put("auth", "header").put("bearer_token", token.trim())
        val result = client.request("POST", PATH, body)
        // Creation returns the new summary, unlike the other management writes.
        check(result.optString("name") == id) { "请刷新并核实 MCP 服务是否已添加" }
    }

    fun check(target: String, response: JSONObject): ConnectionCheck {
        if (!response.getBoolean("ok")) return ConnectionCheck(target, "测试未通过，请在 Dashboard 检查地址、授权与服务状态。")
        val tools = response.getJSONArray("tools")
        val names = List(tools.length()) { i ->
            tools.optJSONObject(i)?.optString("name")?.takeIf(String::isNotBlank) ?: tools.getString(i)
        }
        return ConnectionCheck(target, "连接成功 · ${names.size} 个工具", names)
    }

    fun update(client: DashboardClient, profile: String, name: String, operation: SettingAction,
               filter: McpToolFilter?): JSONObject {
        val path = "$PATH/${HermesApi.segment(name)}"
        val body = JSONObject().put("profile", profile)
        return when (operation) {
            SettingAction.REMOVE -> client.request("DELETE", path)
            SettingAction.ENABLE, SettingAction.DISABLE ->
                client.request("PUT", "$path/enabled", body.put("enabled", operation == SettingAction.ENABLE))
            SettingAction.FILTER -> {
                requireNotNull(filter)
                when (filter.mode) {
                    McpToolMode.INCLUDE -> body.put("include", JSONArray(filter.names))
                    McpToolMode.EXCLUDE -> body.put("exclude", JSONArray(filter.names))
                    McpToolMode.ALL -> Unit
                }
                client.request("PUT", "$path/tools", body)
            }
            else -> error("不支持此 MCP 操作")
        }
    }
}
