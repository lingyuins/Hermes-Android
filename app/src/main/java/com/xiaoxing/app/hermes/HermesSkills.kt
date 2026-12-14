package com.xiaoxing.app.hermes

import org.json.JSONArray
import org.json.JSONObject

enum class SkillTab(val label: String) {
    INSTALLED("已安装"), OFFICIAL("官方目录"), SEARCH("搜索 Hub"), UPDATES("检查更新")
}

enum class SkillCommand(val label: String) {
    ENABLE("启用"), DISABLE("停用"), INSTALL("安装"), UNINSTALL("卸载"), UPDATE("更新全部 Hub 技能")
}

data class SkillEntry(
    val name: String, val description: String, val category: String, val source: String,
    val enabled: Boolean? = null, val locked: Boolean = false, val usage: Long? = null,
    val identifier: String = "", val installed: Boolean = false, val trust: String = "", val installedName: String = "",
) {
    fun matches(query: String) = name.contains(query, true) || category.contains(query, true) ||
        description.contains(query, true) || identifier.contains(query, true)
}

data class SkillPreview(
    val skill: SkillEntry, val content: String, val policy: String = "allow", val policyReason: String = "",
    val verdict: String = "", val trust: String = "", val findings: List<SkillFinding> = emptyList(),
)
data class SkillFinding(val severity: String, val category: String, val file: String, val line: Int, val description: String)
data class SkillTask(val name: String, val pid: Int, val label: String)
data class SkillState(
    val tab: SkillTab = SkillTab.INSTALLED, val entries: List<SkillEntry>? = null,
    val query: String = "", val preview: SkillPreview? = null, val notice: String = "",
    val task: SkillTask? = null, val polling: Boolean = false, val taskUncertain: String? = null,
)

internal object HermesSkills {
    private const val HUB = "api/skills/hub"

    private fun JSONObject.text(key: String) = (opt(key) as? String).orEmpty().trim()

    fun load(client: RemoteConnection, tab: SkillTab = SkillTab.INSTALLED, query: String = ""): SkillState =
        load(tab, query, client.dashboard != null) { path -> client.request("GET", path) }

    fun load(client: DashboardClient, tab: SkillTab = SkillTab.INSTALLED, query: String = ""): SkillState =
        load(tab, query, true) { path -> client.request("GET", path) }

    fun load(client: HermesApi, tab: SkillTab = SkillTab.INSTALLED, query: String = ""): SkillState =
        load(tab, query, false) { path -> client.request("GET", "/" + path.trimStart('/')) }

    private fun load(tab: SkillTab, query: String, dashboard: Boolean, request: (String) -> JSONObject): SkillState {
        require(dashboard || tab == SkillTab.INSTALLED) { "请先连接 Dashboard" }
        val term = query.trim()
        val path = when (tab) {
            SkillTab.INSTALLED -> if (dashboard) "api/skills" else "v1/skills"
            SkillTab.OFFICIAL -> "$HUB/official"
            SkillTab.SEARCH -> {
                require(term.isNotEmpty()) { "请填写搜索关键词" }
                "$HUB/search?q=${HermesApi.segment(term)}&limit=20"
            }
            SkillTab.UPDATES -> "$HUB/updates"
        }
        val result = request(path)
        val rows = when (tab) {
            SkillTab.INSTALLED -> result.optJSONArray("items") ?: result.optJSONArray("data") ?: result.optJSONArray("skills")
            SkillTab.OFFICIAL -> result.optJSONArray("skills")
            SkillTab.SEARCH -> result.optJSONArray("results")
            SkillTab.UPDATES -> result.optJSONArray("updates")
        } ?: if (tab == SkillTab.INSTALLED && !dashboard) JSONArray() else error("服务端没有返回技能列表")
        val installed = result.optJSONObject("installed")
        val entries = List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            val name = row.text("name")
            check(name.isNotEmpty()) { "技能名称缺失，请检查服务端版本" }
            val description = row.text("description")
            val category = row.text("category")
            if (tab == SkillTab.INSTALLED) {
                SkillEntry(name, description, category, row.text("provenance"),
                    enabled = row.opt("enabled") as? Boolean, locked = row.optBoolean("locked"),
                    usage = (row.opt("usage") as? Number)?.toLong(), installed = true,
                    installedName = name.takeIf { row.optString("provenance") == "hub" }.orEmpty())
            } else {
                val source = row.text("source")
                val raw = row.text("identifier")
                // ClawHub search returns bare slugs, while its install and lock keys use the source prefix.
                val clawhubSlug = raw.removePrefix("clawhub/").substringAfterLast('/')
                val id = if (source == "clawhub" && raw.isNotEmpty()) "clawhub/${clawhubSlug.removePrefix("@").substringAfterLast('/')}" else raw
                val installedEntry = installed?.optJSONObject(raw) ?: installed?.optJSONObject(id)
                SkillEntry(name, description, category, source, identifier = id, trust = row.text("trust_level"),
                    installed = row.optBoolean("installed") || installedEntry != null,
                    installedName = installedEntry?.optString("name").orEmpty())
            }
        }
        val partial = (result.optJSONArray("timed_out")?.length() ?: 0) > 0
        return SkillState(tab, entries, term, notice = if (partial) "部分来源查询超时，当前仅展示已返回的结果。" else "")
    }

    fun preview(client: DashboardClient, skill: SkillEntry): SkillPreview {
        val content = if (skill.identifier.isEmpty()) {
            val result = client.request("GET", "api/skills/content?name=${HermesApi.segment(skill.name)}")
            check(result.text("name") == skill.name) { "返回的技能名称不一致，请刷新列表" }
            result.text("content")
        } else {
            val result = client.request("GET", "$HUB/preview?identifier=${HermesApi.segment(skill.identifier)}")
            val id = result.text("identifier")
            check(id == skill.identifier || skill.source == "clawhub" && "clawhub/$id" == skill.identifier) {
                "技能标识已变化，请重新搜索"
            }
            result.text("skill_md")
        }
        check(content.isNotEmpty()) { "服务端未提供技能内容" }
        return SkillPreview(skill, content)
    }

    fun scan(client: DashboardClient, skill: SkillEntry): SkillPreview {
        require(skill.identifier.isNotBlank()) { "技能标识缺失，请重新搜索" }
        val encoded = skill.identifier.split('/').joinToString("/") { HermesApi.segment(it) }
        val result = client.request("GET", "$HUB/scan?identifier=$encoded")
        check(result.text("identifier").let { it == skill.identifier ||
            skill.source == "clawhub" && it == skill.identifier.removePrefix("clawhub/") }) {
            "安全检查结果与所选技能不一致"
        }
        val findings = result.optJSONArray("findings")?.let { rows ->
            List(rows.length()) { rows.getJSONObject(it) }.map { row ->
                SkillFinding(row.text("severity"), row.text("category"), row.text("file"), row.optInt("line"), row.text("description"))
            }
        }.orEmpty()
        return SkillPreview(skill, result.text("summary").ifBlank { result.text("verdict") },
            result.text("policy"), result.text("policy_reason"), result.text("verdict"), result.text("trust_level"), findings)
    }

    /** Toggle is synchronous. Hub writes only acknowledge a background process. */
    fun submit(client: DashboardClient, profile: String, state: SkillState, command: SkillCommand, skill: SkillEntry?,
               onSubmitting: () -> Unit = {}): SkillTask? {
        require(state.task == null && state.taskUncertain == null && state.entries != null) { "请先核实上一项任务并刷新列表" }
        require(skill == null || skill in state.entries) { "技能已变化，请刷新列表" }
        val body = JSONObject().put("profile", profile)
        val verb = when (command) {
            SkillCommand.ENABLE, SkillCommand.DISABLE -> error("技能启停需调用 submitToggle")
            SkillCommand.INSTALL -> {
                require(state.tab == SkillTab.OFFICIAL || state.tab == SkillTab.SEARCH)
                require(skill != null && !skill.installed && skill.identifier.isNotBlank() && state.preview?.skill == skill) {
                    "请先预览並检查要安装的技能"
                }
                require(state.preview.policy == "allow") { "服务端安全策略要求额外确认或禁止安装。" }
                body.put("identifier", skill.identifier)
                "install"
            }
            SkillCommand.UNINSTALL -> {
                require(state.tab == SkillTab.INSTALLED && skill != null && skill.source == "hub" && skill.installedName.isNotBlank()) {
                    "仅支持卸载 Hub 安装的技能"
                }
                body.put("name", skill.installedName)
                "uninstall"
            }
            SkillCommand.UPDATE -> {
                require(skill == null && state.tab == SkillTab.UPDATES && state.entries.isNotEmpty())
                "update"
            }
        }
        onSubmitting()
        val result = client.request("POST", "$HUB/$verb", body)
        val name = result.text("name")
        val pid = (result.opt("pid") as? Number)?.toInt()
        val valid = if (verb == "update") name == "skills-update" else name.matches(Regex("skills-$verb-[a-z0-9-]+"))
        check(result.optBoolean("ok") && valid && pid != null && pid > 0) { "任务回执异常，请在 Dashboard 核实结果" }
        return SkillTask(name, pid, command.label + skill?.let { " ${it.name}" }.orEmpty())
    }

    /** A later process can reuse an action name. Only a matching, stopped process has an exit code. */
    fun exitCode(client: DashboardClient, task: SkillTask): Int? {
        val result = client.request("GET", "api/actions/${HermesApi.segment(task.name)}/status?lines=1")
        check(result.text("name") == task.name && (result.opt("pid") as? Number)?.toInt() == task.pid) { "任务身份已变化" }
        val running = result.opt("running") as? Boolean ?: error("未返回任务状态")
        if (running) return null
        return (result.opt("exit_code") as? Number)?.toInt() ?: error("未返回任务退出码")
    }

    fun submitToggle(client: DashboardClient, skill: SkillEntry, profile: String, command: SkillCommand) {
        require(command == SkillCommand.ENABLE || command == SkillCommand.DISABLE)
        require(skill.installed && skill.enabled == (command == SkillCommand.DISABLE)) { "技能状态已变化，请刷新列表" }
        val enabled = command == SkillCommand.ENABLE
        val body = JSONObject().put("profile", profile).put("name", skill.name).put("enabled", enabled)
        val result = client.request("PUT", "api/skills/toggle", body)
        check(result.optBoolean("ok") && result.text("name") == skill.name && result.opt("enabled") == enabled) {
            "无法确认启停结果，请刷新技能列表"
        }
    }
}
