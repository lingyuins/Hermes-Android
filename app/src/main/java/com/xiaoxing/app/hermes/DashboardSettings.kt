package com.xiaoxing.app.hermes

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

enum class SettingAction(val label: String) {
    TEST("测试连接"), ENABLE("启用"), DISABLE("停用"), REMOVE("删除服务"), FILTER("编辑工具范围"),
    CONFIGURE("保存配置"), CONFIGURE_ENABLE("配置并启用"), APPROVE("批准申请"), REVOKE("撤销授权"),
    MEMORY("切换记忆服务"), BUILTIN("使用内置记忆")
}

data class PlatformField(val key: String, val required: Boolean, val configured: Boolean, val secret: Boolean)

data class SettingRow(
    val title: String, val detail: String, val operations: List<SettingAction> = emptyList(),
    val target: String = "", val platform: String = "", val fields: List<PlatformField> = emptyList(),
    val toolFilter: McpToolFilter = McpToolFilter(), val approved: Boolean? = null,
) {
    val action: String get() = operations.firstOrNull()?.label.orEmpty()
}

data class ConnectionCheck(val target: String, val message: String, val tools: List<String> = emptyList())

private fun platformStatus(state: String): String = when (state) {
    "connected" -> "已连接"
    "connecting" -> "连接中"
    "disabled" -> "已停用"
    "not_configured" -> "配置不完整"
    "pending_restart" -> "等待重启网关"
    "gateway_stopped" -> "网关未运行"
    "startup_failed" -> "网关启动失败"
    "retrying", "reconnecting" -> "正在重连"
    "failed", "error", "disconnected" -> "连接异常"
    "shared" -> "共享连接"
    else -> "等待网关报告状态"
}

private fun JSONObject.platformRow(): SettingRow {
    val id = getString("id")
    val fields = optJSONArray("env_vars") ?: JSONArray()
    val inputs = List(fields.length()) { fields.getJSONObject(it) }.mapNotNull { field ->
        val key = field.optString("key")
        if (!key.matches(Regex("[A-Z][A-Z0-9_]{0,79}"))) return@mapNotNull null
        PlatformField(key, field.optBoolean("required"), field.optBoolean("is_set"),
            field.optBoolean("is_password", false) || key.endsWith("_TOKEN") || key.endsWith("_SECRET") ||
                key.endsWith("_PASSWORD") || key.endsWith("_KEY"))
    }.distinctBy { it.key }
    val enabled = optBoolean("enabled")
    val configured = optBoolean("configured")
    val managed = optBoolean("relay_exclusive")
    val status = when {
        managed -> "由团队网关管理"
        !enabled -> "已停用"
        !configured -> "配置不完整"
        opt("gateway_running") == false && optString("state") != "startup_failed" -> "网关未运行"
        else -> platformStatus(optString("state"))
    }
    val setup = if (configured) "已配置" else "未配置"
    val operations = buildList {
        if (!managed) {
            if (inputs.isNotEmpty()) {
                add(SettingAction.CONFIGURE_ENABLE)
                add(SettingAction.CONFIGURE)
            }
            if (enabled) add(SettingAction.DISABLE)
            else if (configured || inputs.none { it.required && !it.configured }) add(SettingAction.ENABLE)
        }
        add(SettingAction.TEST)
    }
    return SettingRow(getString("name"), "$setup · $status", operations, id, fields = inputs)
}

private fun JSONObject.pairingRow(approved: Boolean): SettingRow {
    val platform = getString("platform")
    val user = getString("user_id")
    val name = (opt("user_name") as? String).orEmpty().ifBlank { user }
    val target = if (approved) user else (opt("request_id") as? String).orEmpty()
    val details = buildList {
        add(if (approved) "已授权" else "待审批")
        add("用户 ID · $user")
        if (approved) {
            val time = (opt("approved_at") as? Number)?.toDouble()?.toLong() ?: optLong("approved_at")
            if (time in 1..253402300799L) {
                val date = Instant.ofEpochSecond(time).atZone(ZoneId.systemDefault())
                add(date.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")))
            }
        } else {
            val age = optLong("age_minutes", -1)
            if (age >= 0) add(if (age == 0L) "刚刚申请" else "$age 分钟前申请")
            if (target.isBlank()) add("缺少申请编号，请对方重新申请")
        }
    }
    val operations = when {
        target.isBlank() || platform.isBlank() || user.isBlank() -> emptyList()
        approved -> listOf(SettingAction.REVOKE)
        else -> listOf(SettingAction.APPROVE)
    }
    return SettingRow("$platform · $name", details.joinToString(" · "), operations, target, platform, approved = approved)
}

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
        "apps" -> json.entries("servers").map(DashboardMcp::row)
        "tools" -> json.entries("platforms").map { it.platformRow() }
        "devices" -> listOf("pending", "approved").flatMap { list ->
            json.entries(list).map { it.pairingRow(list == "approved") }
        }
        "memoryService" -> {
            val current = json.optString("active")
            val files = json.getJSONObject("builtin_files")
            val heading = SettingRow("当前记忆 · ${current.ifBlank { "内置" }}",
                "MEMORY.md ${files.optLong("memory")} 字节 · USER.md ${files.optLong("user")} 字节",
                if (current.isEmpty()) emptyList() else listOf(SettingAction.BUILTIN))
            listOf(heading) + json.entries("providers").map {
                val id = it.getString("name")
                val ready = it.optString("status") == "ready"
                SettingRow(id, if (ready) "可用" else "请先在 Dashboard 中配置",
                    if (ready && id != current) listOf(SettingAction.MEMORY) else emptyList(), id)
            }
        }
        else -> error("未知设置")
    }

    fun test(client: DashboardClient, kind: String, row: SettingRow): ConnectionCheck {
        require(SettingAction.TEST in row.operations && kind in setOf("apps", "tools"))
        val path = "${paths.getValue(kind)}/${HermesApi.segment(row.target)}/test"
        if (kind == "apps") return DashboardMcp.check(row.target, client.request("POST", "$path?refresh=true"))
        val response = client.request("POST", path)
        val status = platformStatus(response.optString("state"))
        val message = if (!response.getBoolean("ok")) "测试未通过 · $status" else when (response.optString("auth_posture")) {
            "deny_all" -> "已连接 · 暂无可用授权，请检查平台用户授权"
            "open" -> "已连接 · 对所有用户开放"
            "allowlist" -> "已连接 · 按允许名单访问"
            "pairing" -> "已连接 · 按用户授权访问"
            else -> "测试通过 · $status"
        }
        return ConnectionCheck(row.target, message)
    }

    fun update(client: DashboardClient, profile: String, kind: String, row: SettingRow, values: Map<String, String>,
               operation: SettingAction = row.operations.first(), filter: McpToolFilter? = null): String {
        require(operation in row.operations) { "此项目不支持该操作" }
        val response = when (kind) {
            "apps" -> DashboardMcp.update(client, profile, row.target, operation, filter)
            "devices" -> {
                val approve = operation == SettingAction.APPROVE
                require(approve || operation == SettingAction.REVOKE)
                client.request("POST", "api/pairing/" + if (approve) "approve" else "revoke",
                    JSONObject().put("platform", row.platform).put("profile", profile)
                        .put(if (approve) "request_id" else "user_id", row.target))
            }
            "memoryService" -> client.request("PUT", "api/memory/provider", JSONObject().put("provider", row.target))
            "tools" -> {
                require(values.keys.all { key -> row.fields.any { it.key == key } }) { "平台未声明此配置项" }
                val body = JSONObject().put("profile", profile)
                when (operation) {
                    SettingAction.CONFIGURE, SettingAction.CONFIGURE_ENABLE -> {
                        val changes = values.filterValues { it.isNotBlank() }
                        require(changes.isNotEmpty()) { "请至少填写一个需要修改的字段" }
                        if (operation == SettingAction.CONFIGURE_ENABLE) {
                            require(row.fields.none { it.required && !it.configured && it.key !in changes }) {
                                "请先填写未配置的必填项"
                            }
                        }
                        body.put("env", JSONObject(changes))
                        if (operation == SettingAction.CONFIGURE_ENABLE) body.put("enabled", true)
                    }
                    SettingAction.ENABLE, SettingAction.DISABLE -> body.put("enabled", operation == SettingAction.ENABLE)
                    else -> error("不支持此平台操作")
                }
                client.request("PUT", "api/messaging/platforms/" + HermesApi.segment(row.target), body)
            }
            else -> error("该页面仅支持查看")
        }
        val successful = if (kind == "memoryService" && operation == SettingAction.BUILTIN) response.has("active")
            else response.optBoolean("ok")
        check(successful) { "请刷新并核实服务端结果" }
        return when {
            kind == "tools" && response.opt("hot_served") == false -> "配置已保存，请重启对应网关使修改生效。"
            kind == "apps" && operation != SettingAction.REMOVE -> "设置已保存，新会话或网关重启后生效。"
            else -> "${row.title} · ${operation.label}已完成"
        }
    }
}
