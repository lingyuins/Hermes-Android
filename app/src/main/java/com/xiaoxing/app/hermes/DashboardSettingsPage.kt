package com.xiaoxing.app.hermes

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.material3.FilterChip
import androidx.compose.material3.TextField
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TextButton
import kotlinx.coroutines.flow.first

@Composable
internal fun DashboardSettingsPage(kind: String, vm: HermesViewModel, connect: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val env = state.active
    if (env == null || env.protocol != ConnectionProtocol.DASHBOARD || !state.connected) {
        Column(Modifier.padding(16.dp)) {
            RemotePanel {
                Text("请先连接支持此功能的 Hermes Dashboard。")
                TextButton(text = "运行环境", onClick = connect)
            }
        }
        return
    }
    val scope = ChatScope(env.id, env.profile)
    var query by remember(kind, scope) { mutableStateOf("") }
    var approved by remember(kind, scope) { mutableStateOf<Boolean?>(null) }
    var editing by remember(kind, scope, state.settingsRevision) { mutableStateOf<Pair<SettingRow, SettingAction>?>(null) }
    var adding by remember(kind, scope, state.settingsRevision) { mutableStateOf(false) }
    LaunchedEffect(kind, env, state.connected) {
        if (!state.connected) return@LaunchedEffect
        val ready = vm.state.first { !it.busy }
        if (ready.active == env && ready.connected) vm.dashboardSettings(kind)
    }

    val loaded = state.settingsKind == kind
    val selection = editing
    if (loaded && (selection != null || kind == "apps" && adding)) {
        val cancel = { adding = false; editing = null; vm.clearError() }
        BackHandler(enabled = !state.busy, onBack = cancel)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
            RemotePanel {
                Text("${env.baseUrl} · ${env.profile}", fontSize = 14.sp)
                if (selection == null && kind == "apps") McpCreateForm(scope, state, vm, cancel)
                else if (selection == null) Text("选择一项操作以继续。")
                else SettingEditor(scope, kind, selection.first, selection.second, state, vm, cancel)
            }
        }
        return
    }
    val rows = remember(state.settingsRows, query, approved) {
        val term = query.trim()
        state.settingsRows.filter {
            (approved == null || it.approved == approved) &&
                (it.title.contains(term, true) || it.detail.contains(term, true))
        }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { RemotePanel {
            Text("${env.baseUrl} · ${env.profile}", fontSize = 14.sp)
            if (kind == "memoryService") Text("切换服务不会上传本机笔记，也不会清空原有记忆。")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(text = if (state.busy) "处理中…" else "从 Dashboard 刷新",
                    enabled = !state.busy, onClick = { vm.dashboardSettings(kind) })
                if (loaded && kind == "apps") TextButton(text = "添加 MCP 服务", enabled = !state.busy,
                    onClick = { vm.clearError(); adding = true })
            }
            if (loaded && kind in setOf("apps", "tools", "devices")) {
                RemoteField(query, { query = it }, if (kind == "devices") "搜索平台、用户或 ID" else "搜索名称或状态")
                if (kind == "devices") FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(approved == null, { approved = null }, label = { Text("全部") })
                    FilterChip(approved == false, { approved = false }, label = { Text("待审批") })
                    FilterChip(approved == true, { approved = true }, label = { Text("已授权") })
                }
            }
            if (loaded && state.settingsNotice.isNotBlank()) Text(state.settingsNotice)
            if (loaded) state.error?.let { Text(it) }
        } }
        if (!loaded) return@LazyColumn
        if (rows.isEmpty()) item { RemotePanel {
            Text(if (state.settingsRows.isEmpty()) "暂无记录" else "没有符合条件的记录")
        } }
        items(rows, key = { "${it.platform}:${it.approved}:${it.target}:${it.title}" }) { row -> RemotePanel {
            Text(row.title, fontSize = 18.sp)
            Text(row.detail, fontSize = 14.sp)
            state.connectionCheck?.takeIf { it.target == row.target }?.let { result ->
                Text(result.message)
                if (result.tools.isNotEmpty()) Text(result.tools.joinToString("、"), fontSize = 14.sp)
            }
            if (row.operations.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.operations.forEach { operation ->
                    TextButton(text = operation.label, enabled = !state.busy, onClick = {
                        if (operation == SettingAction.TEST) vm.testConnection(kind, row)
                        else {
                            vm.clearError()
                            editing = row to operation
                        }
                    })
                }
            }
        } }
    }
}

@Composable
private fun McpCreateForm(scope: ChatScope, state: HermesState, vm: HermesViewModel, cancel: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    val token = remember { TextFieldState() }
    Text("添加 HTTP / SSE 服务", fontSize = 19.sp)
    RemoteField(name, { name = it }, "服务名称")
    RemoteField(url, { url = it }, "HTTPS 或回环 HTTP 地址")
    CredentialField(token, "Bearer Token（可选）")
    Text("由当前 Dashboard 所在主机连接此地址。", fontSize = 14.sp)
    state.error?.let { Text(it) }
    FlowRow {
        TextButton(text = "确认添加", enabled = !state.busy && name.isNotBlank() && url.isNotBlank(),
            onClick = { vm.addMcpServer(scope, name, url, token.text.toString()) })
        TextButton(text = "取消", enabled = !state.busy, onClick = cancel)
    }
}

@Composable
private fun SettingEditor(scope: ChatScope, kind: String, row: SettingRow, operation: SettingAction,
                          state: HermesState, vm: HermesViewModel, cancel: () -> Unit) {
    val configuring = operation == SettingAction.CONFIGURE || operation == SettingAction.CONFIGURE_ENABLE
    val inputs = remember(row, scope) { row.fields.associate { it.key to TextFieldState() } }
    var filter by remember(row) { mutableStateOf(row.toolFilter) }
    Text(row.title, fontSize = 19.sp)
    Text(row.detail)
    if (configuring) {
        Text("只填写要修改的字段，留空保留原值。", fontSize = 14.sp)
        row.fields.forEach { field ->
            val value = inputs.getValue(field.key)
            val label = buildList {
                add(field.key)
                if (field.required) add("必填")
                add(if (field.configured) "已配置" else "未配置")
            }.joinToString(" · ")
            if (field.secret) CredentialField(value, label)
            else PlainCredential(value, label)
        }
    }
    if (operation == SettingAction.FILTER) {
        val tools = state.connectionCheck?.takeIf { it.target == row.target }?.tools.orEmpty()
        ToolFilterEditor(filter, tools) { filter = it }
    }
    if (operation == SettingAction.REMOVE) Text("删除后需要重新配置才能使用该服务。")
    if (operation == SettingAction.REVOKE) Text("将撤销 ${row.platform} 平台用户 ${row.target} 的授权。", fontSize = 14.sp)
    if (operation == SettingAction.APPROVE) Text("将把此请求添加到 ${row.platform} 的批准名单。", fontSize = 14.sp)
    if (operation == SettingAction.MEMORY) Text("将当前 Profile 的记忆服务切换为 ${row.target}。")
    if (operation == SettingAction.BUILTIN) Text("将当前 Profile 的记忆服务切回 Hermes 内置存储。")
    state.error?.let { Text(it) }
    FlowRow {
        TextButton(text = "确认${operation.label}", enabled = !state.busy, onClick = {
            val changes = if (configuring) inputs.mapValues { it.value.text.toString() } else emptyMap()
            vm.updateSetting(scope, kind, row, operation, changes, filter)
        })
        TextButton(text = "取消", enabled = !state.busy, onClick = cancel)
    }
}

@Composable
private fun PlainCredential(field: TextFieldState, label: String) {
    Text(label, fontSize = 13.sp)
    TextField(state = field, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text))
}

@Composable
private fun ToolFilterEditor(filter: McpToolFilter, tools: List<String>, change: (McpToolFilter) -> Unit) {
    var text by remember { mutableStateOf(filter.names.joinToString(", ")) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        McpToolMode.entries.forEach { mode ->
            FilterChip(filter.mode == mode, { change(filter.copy(mode = mode)) }, label = { Text(mode.label) })
        }
    }
    if (filter.mode == McpToolMode.ALL) return
    RemoteField(text, { input ->
        text = input
        val names = input.split(',', '，', '\n').map(String::trim).filter(String::isNotEmpty).distinct()
        change(filter.copy(names = names))
    }, "工具名，用逗号分隔")
    if (filter.mode == McpToolMode.INCLUDE && filter.names.isEmpty()) Text("保存空的允许列表将禁用所有工具。")
    if (tools.isEmpty()) Text("测试连接后可从工具列表选择。", fontSize = 14.sp)
    else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        tools.forEach { name ->
            val selected = name in filter.names
            FilterChip(selected, {
                val names = if (selected) filter.names - name else filter.names + name
                text = names.joinToString(", ")
                change(filter.copy(names = names))
            }, label = { Text(name) })
        }
    }
}
