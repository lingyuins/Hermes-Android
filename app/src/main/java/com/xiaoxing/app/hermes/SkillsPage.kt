package com.xiaoxing.app.hermes

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TextButton
import kotlinx.coroutines.flow.first

@Composable
internal fun SkillsPage(vm: HermesViewModel, connect: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val env = state.active
    val dashboard = env?.protocol == ConnectionProtocol.DASHBOARD
    if (env == null || dashboard && !state.connected) {
        Column(Modifier.padding(16.dp)) {
            RemotePanel {
                Text("请先连接 Hermes 服务。")
                TextButton(text = "运行环境", onClick = connect)
            }
        }
        return
    }
    val scope = ChatScope(env.id, env.profile)
    val skills = state.skills
    val header = if (dashboard) "${env.baseUrl} · ${env.profile}" else "${env.name} · API Server"
    LaunchedEffect(env) {
        val ready = vm.state.first { !it.busy }
        if (ready.active == env && ready.skills.task != null && !ready.skills.polling) vm.checkSkillTask()
        else if (ready.active == env && ready.skills == SkillState()) vm.discover("skills")
    }
    var query by remember(scope, skills.tab) { mutableStateOf(skills.query) }
    var confirmation by remember(scope, skills.tab, skills.preview) { mutableStateOf<Pair<SkillCommand, SkillEntry?>?>(null) }
    val task = skills.task
    val uncertainTask = skills.taskUncertain
    if (task != null || uncertainTask != null) {
        Column(Modifier.padding(16.dp)) { RemotePanel {
            Text(header, fontSize = 14.sp)
            Text("${task?.label ?: uncertainTask.orEmpty()} · ${if (skills.polling) "正在查询进度…" else "等待核实"}")
            if (uncertainTask != null) Text("服务端可能已接收请求。为避免重复操作，请先在 Dashboard 核实结果。")
            if (skills.notice.isNotEmpty()) Text(skills.notice)
            if (!skills.polling) {
                if (task != null) TextButton(text = "继续查询", enabled = !state.busy, onClick = vm::checkSkillTask)
                TextButton(text = if (uncertainTask != null) "已在 Dashboard 核实，刷新列表" else "结束任务跟踪并刷新",
                    enabled = !state.busy, onClick = if (uncertainTask != null) vm::clearVerifiedSkillTask else vm::refreshVerifiedSkills)
            }
            state.error?.let { Text(it) }
        } }
        return
    }
    val pending = confirmation
    if (pending != null) {
        val (command, skill) = pending
        BackHandler { confirmation = null }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) { RemotePanel {
            Text(header, fontSize = 14.sp)
            Text(command.label + skill?.let { " ${it.name}" }.orEmpty(), fontSize = 19.sp)
            if (command == SkillCommand.UPDATE) Text("将检查并更新当前 Profile 中全部通过 Hub 安装的技能。")
            if (command == SkillCommand.INSTALL && skill != null) Text("来源 · ${skill.source}\n${skill.identifier}")
            if (command == SkillCommand.INSTALL) {
                val policy = skills.preview?.policy.orEmpty()
                Text(if (policy == "ask") "服务端扫描结果要求额外确认。确认后服务器仍会执行自身安装安全检查。"
                    else "将按服务端扫描结果安装此技能。")
            }
            if (command == SkillCommand.UNINSTALL) Text("将从当前 Profile 移除此技能。")
            FlowRow {
                TextButton(text = "确认${command.label}", enabled = !state.busy, onClick = {
                    confirmation = null
                    vm.submitSkill(scope, command, skill)
                })
                TextButton(text = "取消", onClick = { confirmation = null })
            }
        } }
        return
    }
    val preview = skills.preview
    if (preview != null) {
        BackHandler { vm.closeSkillPreview() }
        val entry = preview.skill
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) { RemotePanel {
            TextButton(text = "返回技能列表", enabled = !state.busy, onClick = vm::closeSkillPreview)
            SkillSummary(entry)
            if (preview.content.isNotEmpty()) Text(preview.content, fontSize = 15.sp)
            if (entry.identifier.isNotEmpty()) {
                Text("${preview.verdict} · ${preview.trust} · 安全策略 ${preview.policy.ifBlank { "未报告" }}", fontSize = 14.sp)
                if (preview.policyReason.isNotEmpty()) Text(preview.policyReason, fontSize = 14.sp)
                if (preview.policy == "ask") Text("服务端要求额外确认，当前安装接口不支持此操作。", fontSize = 14.sp)
                preview.findings.forEach { finding ->
                    Text("${finding.severity} · ${finding.category} · ${finding.file}:${finding.line}")
                    Text(finding.description, fontSize = 14.sp)
                }
            }
            state.error?.let { Text(it) }
            if (dashboard && !entry.installed && preview.policy == "allow") TextButton(text = "安装技能", enabled = !state.busy,
                onClick = { confirmation = SkillCommand.INSTALL to entry })
        } }
        return
    }

    val entries = skills.entries
    val visible = remember(entries, query, skills.tab) {
        if (skills.tab == SkillTab.SEARCH) entries else entries?.filter { it.matches(query.trim()) }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { RemotePanel {
            Text(header, fontSize = 14.sp)
            if (dashboard) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(SkillTab.INSTALLED, SkillTab.OFFICIAL, SkillTab.UPDATES).forEach { tab ->
                        FilterChip(skills.tab == tab, { vm.browseSkills(tab) }, enabled = !state.busy, label = { Text(tab.label) })
                    }
                }
            } else Text("当前服务提供可用技能列表，安装和启停管理需要连接 Dashboard。", fontSize = 14.sp)
            RemoteField(query, { query = it }, if (skills.tab == SkillTab.SEARCH) "Hub 关键词" else "搜索技能、描述或分类")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(text = if (state.busy) "处理中…" else "刷新列表", enabled = !state.busy, onClick = {
                    if (skills.tab == SkillTab.INSTALLED) vm.discover("skills") else vm.browseSkills(skills.tab, skills.query)
                })
                if (dashboard) TextButton(text = SkillTab.SEARCH.label, enabled = !state.busy && query.isNotBlank(),
                    onClick = { vm.browseSkills(SkillTab.SEARCH, query) })
            }
            if (skills.tab == SkillTab.SEARCH) Text("Hub 搜索结果 · ${skills.query}")
            if (skills.notice.isNotBlank()) Text(skills.notice)
            state.error?.let { Text(it) }
            if (skills.tab == SkillTab.UPDATES && !entries.isNullOrEmpty()) {
                TextButton(text = SkillCommand.UPDATE.label, enabled = !state.busy,
                    onClick = { confirmation = SkillCommand.UPDATE to null })
            }
        } }
        if (visible == null) return@LazyColumn
        if (visible.isEmpty()) item { RemotePanel {
            Text(if (skills.tab == SkillTab.UPDATES && entries.isNullOrEmpty()) "暂时没有可用更新" else "没有符合条件的技能")
        } }
        items(visible) { skill -> RemotePanel {
            SkillSummary(skill)
            if (skills.tab != SkillTab.UPDATES) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val local = skills.tab == SkillTab.INSTALLED
                TextButton(text = if (local) "查看详情" else "预览技能",
                    enabled = !state.busy && (local || skill.identifier.isNotEmpty()), onClick = { vm.previewSkill(skill) })
                if (dashboard && local && skill.enabled != null) {
                    val command = if (skill.enabled) SkillCommand.DISABLE else SkillCommand.ENABLE
                    TextButton(text = command.label, enabled = !state.busy, onClick = { confirmation = command to skill })
                }
                if (dashboard && local && skill.source == "hub")
                    TextButton(text = "卸载", enabled = !state.busy, onClick = { confirmation = SkillCommand.UNINSTALL to skill })
            }
        } }
    }
}

@Composable
private fun SkillSummary(skill: SkillEntry) {
    Text(skill.name, fontSize = 19.sp)
    val info = buildList {
        if (skill.category.isNotEmpty()) add(skill.category)
        if (skill.source.isNotEmpty()) add(when (skill.source) {
            "bundled" -> "内置"
            "external" -> "外部目录"
            "agent" -> "本地创建"
            "hub" -> "Hub"
            else -> skill.source
        })
        if (skill.enabled != null) add(if (skill.enabled) "已启用" else "已停用")
        if (skill.identifier.isNotEmpty() && skill.installed) add("已安装")
        if (skill.locked) add("已锁定自动编辑")
        skill.usage?.let { add("使用 $it 次") }
        if (skill.trust.isNotEmpty()) add("信任级别 ${skill.trust}")
    }
    if (info.isNotEmpty()) Text(info.joinToString(" · "), fontSize = 14.sp)
    if (skill.identifier.isNotEmpty()) Text(skill.identifier, fontSize = 14.sp)
    if (skill.description.isNotEmpty()) Text(skill.description)
}
